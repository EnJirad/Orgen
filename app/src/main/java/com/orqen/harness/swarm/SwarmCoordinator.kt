package com.orqen.harness.swarm

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the coordinator needs from the agent runtime.
 *
 * Planning, per-task execution and the final merge all go through this interface, so the
 * orchestration logic can be tested without a device and the real runtime can be swapped in.
 */
interface SwarmAgentExecutor {
    /**
     * Set when the last [plan] call did not come from the lead model.
     *
     * The coordinator publishes it on [SwarmRunState.plannerNotice] so the activity card can say
     * plainly that a local fallback planned the run instead of hiding the failure.
     */
    val planNotice: String?
        get() = null

    /** Lead analyses the request and splits it into a dependency-aware task graph. */
    suspend fun plan(request: String, config: SwarmConfig): SwarmTaskGraph

    /** Runs one task on the given member's own session, context and tool state. */
    suspend fun runTask(
        member: SwarmMember,
        task: SwarmTask,
        priorOutputs: Map<String, String>,
        config: SwarmConfig? = null,
    ): SwarmTaskOutcome

    /** Lead merges the worker results into one answer. */
    suspend fun merge(request: String, config: SwarmConfig, outcomes: List<SwarmTaskOutcome>): String
}

/** Raised when a configuration cannot be run honestly. */
class SwarmNotRunnableException(message: String) : IllegalStateException(message)

/**
 * Orchestrates one swarm run.
 *
 * Only this class decides that the task is finished: workers report their own status, and nothing
 * in the UI turns a finished worker into a completed task or a notification.
 */
class SwarmCoordinator(
    private val config: SwarmConfig,
    private val executor: SwarmAgentExecutor,
    private val scheduler: SwarmTaskScheduler = SwarmTaskScheduler(config.budget),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(
        SwarmRunState(
            chatId = config.chatId,
            status = SwarmRunStatus.IDLE,
            startedAtMillis = clock(),
        ),
    )
    val state: StateFlow<SwarmRunState> = _state.asStateFlow()

    private val cancelled = AtomicBoolean(false)

    /** Requests cancellation; in-flight sessions are cancelled through the caller's coroutine scope. */
    fun cancel() {
        cancelled.set(true)
        if (!_state.value.isTerminal) {
            val now = clock()
            _state.update { current ->
                if (current.isTerminal) {
                    current
                } else {
                    current.copy(
                        status = SwarmRunStatus.CANCELLED,
                        phaseLabel = "cancelled",
                        finishedAtMillis = now,
                        workers = settleUnfinishedWorkers(current.workers, now),
                        taskProgress = settleUnfinishedTasks(current.taskProgress),
                    )
                }
            }
        }
    }

    suspend fun run(request: String): SwarmRunState {
        if (!config.isRunnable) {
            throw SwarmNotRunnableException("swarm needs a lead and at least one worker")
        }
        config.lead ?: throw SwarmNotRunnableException("swarm has no lead")
        _state.value = _state.value.copy(
            status = SwarmRunStatus.PLANNING,
            phaseLabel = "planning",
            startedAtMillis = clock(),
        )

        // 1. Lead builds the task graph.
        val graph = try {
            executor.plan(request, config)
        } catch (error: kotlinx.coroutines.CancellationException) {
            return finishCancelled()
        } catch (error: Throwable) {
            return finishFailed("planning failed: ${error.message.orEmpty()}")
        }
        if (cancelled.get()) return finishCancelled()

        val planIssue = validateGraph(graph)
        if (planIssue != null) return finishFailed(planIssue)

        // 2. Assign every task to a concrete member; unassigned tasks go to the workers in order.
        //    The graph is then coordinated so two tasks that edit the same file never run at the
        //    same time: parallel work stays real, but it can no longer overwrite itself.
        val assigned = SwarmTeamPlan.serializeSharedFiles(assignTasks(graph, config))
        val now = clock()
        _state.value = _state.value.copy(
            taskGraph = assigned,
            status = SwarmRunStatus.RUNNING,
            phaseLabel = "running",
            plannerNotice = executor.planNotice,
            workers = config.members.associate { member ->
                member.id to SwarmWorkerResult(
                    memberId = member.id,
                    status = SwarmWorkerStatus.PENDING,
                )
            },
            // The whole plan is queued up front, so the inspector can show planned work that has
            // not started yet instead of an empty list that looks broken.
            taskProgress = assigned.tasks.associate { it.id to SwarmTaskProgress.QUEUED },
            startedAtMillis = _state.value.startedAtMillis.takeIf { it > 0L } ?: now,
        )

        // 3. Run the graph; the scheduler admits ready tasks concurrently.
        // Tasks genuinely run in parallel, so the shared output map and the published state must be
        // updated atomically instead of through read-modify-write on a plain collection.
        val outputs = ConcurrentHashMap<String, String>()
        val schedule = try {
            scheduler.run(assigned) { task -> executeTask(task, outputs) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            return finishCancelled()
        }

        if (cancelled.get()) return finishCancelled()

        // 4. Work the team did not finish is named, but it only ends the run when the team
        //    produced nothing at all: throwing away finished work because one worker failed is
        //    exactly the "the task never completes" behaviour this swarm exists to avoid.
        val gaps = SwarmTeamPlan.gaps(
            outcomes = schedule.outcomes,
            titles = assigned.tasks.associate { it.id to it.title },
        )
        if (schedule.succeeded.isEmpty()) {
            val reason = when {
                schedule.budgetExhausted -> "budget exhausted (${schedule.budgetStopReason})"
                schedule.failed.isNotEmpty() -> "worker failed: ${schedule.failed.first().error.orEmpty()}"
                else -> "some tasks could not run"
            }
            return finishFailed(reason, schedule)
        }

        // 5. Lead merges the results.
        _state.value = _state.value.copy(
            status = SwarmRunStatus.MERGING,
            phaseLabel = "merging",
            gaps = gaps,
        )
        val merged = try {
            executor.merge(request, config, schedule.outcomes)
        } catch (error: kotlinx.coroutines.CancellationException) {
            return finishCancelled()
        } catch (error: Throwable) {
            // The workers already produced real results; report them as they are.
            return finishCompleted(SwarmTeamPlan.withGaps(localFallbackSummary(schedule), gaps), gaps)
        }

        // 6. Only now is the run complete.
        return finishCompleted(SwarmTeamPlan.withGaps(merged, gaps), gaps)
    }

    /** Deterministic answer used when the lead cannot merge its own team's results. */
    private fun localFallbackSummary(schedule: SwarmScheduleResult): String = buildString {
        appendLine("## Team results")
        appendLine()
        schedule.succeeded.forEach { outcome ->
            appendLine("### ${outcome.taskId}")
            appendLine(outcome.output.trim())
            appendLine()
        }
    }.trim()

    private fun finishCompleted(summary: String, gaps: List<String>): SwarmRunState {
        val completed = _state.value.copy(
            status = SwarmRunStatus.COMPLETED,
            phaseLabel = if (gaps.isEmpty()) "completed" else "completed-with-gaps",
            leadSummary = summary,
            gaps = gaps,
            finishedAtMillis = clock(),
            // A skipped task is not queued any more once the run is over; saying so keeps the
            // inspector's per-task rows honest about work that was never done.
            taskProgress = settleUnfinishedTasks(_state.value.taskProgress),
        )
        _state.value = completed
        return completed
    }

    /**
     * Runs one task on its assigned member.
     *
     * Kept as a real function (rather than a lambda with labelled returns) because several workers
     * call this at the same time from different coroutines.
     */
    private suspend fun executeTask(task: SwarmTask, outputs: ConcurrentHashMap<String, String>): SwarmTaskOutcome {
        if (cancelled.get()) {
            return SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.CANCELLED)
        }
        val member = config.members.firstOrNull { it.id == task.assignedMemberId }
            ?: return SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.FAILED,
                error = "task has no member",
            )
        markWorker(member.id, SwarmWorkerStatus.RUNNING, task = task)
        markTask(task.id, SwarmTaskProgress.RUNNING)
        val outcome = try {
            var attempt = executor.runTask(member, task, outputs.toMap(), config)
            // A worker that failed for a recoverable reason gets one repair attempt with its own
            // error fed back. Without it a single dropped socket or one malformed reply leaves a
            // permanent hole in the team's work.
            if (!attempt.succeeded && canRepair(attempt)) {
                val repair = task.copy(
                    title = "Repair: ${task.title}",
                    detail = buildString {
                        if (task.detail.isNotBlank()) {
                            appendLine(task.detail)
                            appendLine()
                        }
                        appendLine("Your previous attempt at this task failed with:")
                        appendLine(attempt.error.orEmpty().take(1_500))
                        append("Do the whole task again and return the complete result.")
                    },
                )
                val repaired = executor.runTask(member, repair, outputs.toMap(), config)
                // The repair is still the same unit of work, so it keeps the original task id.
                attempt = repaired.copy(taskId = task.id)
            }
            attempt
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (error: Throwable) {
            SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.FAILED,
                error = error.message,
            )
        }
        if (cancelled.get()) {
            return SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.CANCELLED)
        }
        if (outcome.succeeded) {
            outputs[task.id] = outcome.output
        }
        markTask(
            taskId = task.id,
            progress = if (outcome.succeeded) SwarmTaskProgress.DONE else SwarmTaskProgress.FAILED,
        )
        markWorker(
            memberId = member.id,
            status = if (outcome.succeeded) SwarmWorkerStatus.COMPLETED else SwarmWorkerStatus.FAILED,
            outcome = outcome,
            task = task,
        )
        return outcome
    }

    /**
     * True when a failed task is worth one more attempt.
     *
     * Repeating a request that was rejected for its credentials or for a missing model just burns
     * the budget twice, so only transport/format/unknown failures are repaired.
     */
    private fun canRepair(outcome: SwarmTaskOutcome): Boolean {
        if (outcome.status != SwarmTaskStatus.FAILED) return false
        val reason = outcome.error.orEmpty()
        if (reason.isBlank()) return true
        return when (com.orqen.harness.runtime.RunFailureClassifier.classify(reason)) {
            com.orqen.harness.runtime.RunFailureKind.TRANSIENT,
            com.orqen.harness.runtime.RunFailureKind.UNKNOWN,
            -> true
            else -> false
        }
    }

    private fun validateGraph(graph: SwarmTaskGraph): String? = when {
        graph.tasks.isEmpty() -> "the lead produced no tasks"
        graph.hasDanglingDependency() -> "the task graph references tasks that do not exist"
        graph.cycles().isNotEmpty() -> "the task graph has a dependency cycle"
        else -> null
    }

    /**
     * Binds each task to a member. Tasks the lead assigned to a known member keep it; the rest are
     * distributed round-robin across the workers so every worker gets its own session.
     */
    private fun assignTasks(graph: SwarmTaskGraph, config: SwarmConfig): SwarmTaskGraph {
        val workers = config.workers.ifEmpty { listOfNotNull(config.lead) }
        return graph.copy(
            tasks = graph.tasks.mapIndexed { index, task ->
                val requested = task.assignedMemberId?.takeIf { id -> config.members.any { it.id == id } }
                task.copy(
                    assignedMemberId = requested
                        ?: workers[index % workers.size].id,
                )
            },
        )
    }

    /**
     * Publishes a worker's state.
     *
     * [task] is what the worker is running (or just ran), so the inspector can answer "this agent is
     * doing X right now" straight from the coordinator instead of inventing a status in the UI.
     */
    private fun markWorker(
        memberId: String,
        status: SwarmWorkerStatus,
        outcome: SwarmWorkerResult? = null,
        task: SwarmTask? = null,
    ) {
        _state.update { current ->
            if (current.isTerminal) return@update current
            val previous = current.workers[memberId] ?: SwarmWorkerResult(memberId = memberId, status = status)
            val now = clock()
            val merged = if (outcome != null) {
                outcome.copy(
                    memberId = memberId,
                    status = status,
                    // The task that just finished stays on the row, so a completed worker still says
                    // what it did rather than going blank.
                    currentTaskTitle = task?.title ?: previous.currentTaskTitle,
                    currentTaskDetail = task?.detail ?: previous.currentTaskDetail,
                    tasksCompleted = previous.tasksCompleted +
                        if (status == SwarmWorkerStatus.COMPLETED) 1 else 0,
                    // Keep the first start time this worker ever had; the outcome of a later task
                    // must not reset the clock the inspector is showing.
                    startedAtMillis = previous.startedAtMillis.takeIf { it > 0L }
                        ?: outcome.startedAtMillis.takeIf { it > 0L }
                        ?: now,
                    finishedAtMillis = outcome.finishedAtMillis.takeIf { it > 0L } ?: now,
                    inputTokens = previous.inputTokens + outcome.inputTokens,
                    outputTokens = previous.outputTokens + outcome.outputTokens,
                    updatedAtMillis = now,
                )
            } else {
                previous.copy(
                    memberId = memberId,
                    status = status,
                    currentTaskTitle = task?.title ?: previous.currentTaskTitle,
                    currentTaskDetail = task?.detail ?: previous.currentTaskDetail,
                    startedAtMillis = previous.startedAtMillis.takeIf { it > 0L }
                        ?: if (status == SwarmWorkerStatus.RUNNING) now else 0L,
                    updatedAtMillis = now,
                )
            }
            current.copy(workers = current.workers + (memberId to merged))
        }
    }

    /**
     * Publishes a finished task's outcome on its worker.
     *
     * The task outcome is the coordinator's own currency; converting it here keeps the single
     * state-writing path above and lets a repair attempt keep the original task id.
     */
    private fun markWorker(
        memberId: String,
        status: SwarmWorkerStatus,
        outcome: SwarmTaskOutcome,
        task: SwarmTask? = null,
    ) {
        markWorker(
            memberId = memberId,
            status = status,
            outcome = SwarmWorkerResult(
                memberId = memberId,
                status = status,
                output = outcome.output,
                error = outcome.error,
                startedAtMillis = outcome.startedAtMillis,
                finishedAtMillis = outcome.finishedAtMillis,
                inputTokens = outcome.inputTokens,
                outputTokens = outcome.outputTokens,
            ),
            task = task,
        )
    }

    /** Publishes where one task of the plan stands, so the inspector's queue stays truthful. */
    private fun markTask(taskId: String, progress: SwarmTaskProgress) {
        _state.update { current ->
            if (current.isTerminal) return@update current
            current.copy(taskProgress = current.taskProgress + (taskId to progress))
        }
    }

    /**
     * Marks still-pending work as failed once the run is over.
     *
     * [SwarmTaskProgress] has no "cancelled" value, and a task the team never got to is not still
     * queued: reporting it as failed is the honest reading for a finished or stopped run.
     */
    private fun settleUnfinishedTasks(progress: Map<String, SwarmTaskProgress>): Map<String, SwarmTaskProgress> =
        progress.mapValues { (_, state) ->
            if (state == SwarmTaskProgress.QUEUED || state == SwarmTaskProgress.RUNNING) {
                SwarmTaskProgress.FAILED
            } else {
                state
            }
        }

    /**
     * Marks still-pending or running workers as cancelled once the run has failed or stopped, so
     * the inspector never leaves rows spinning after the run is already over.
     */
    private fun settleUnfinishedWorkers(
        workers: Map<String, SwarmWorkerResult>,
        now: Long,
    ): Map<String, SwarmWorkerResult> = workers.mapValues { (_, result) ->
        if (result.status == SwarmWorkerStatus.PENDING || result.status == SwarmWorkerStatus.RUNNING) {
            result.copy(
                status = SwarmWorkerStatus.CANCELLED,
                finishedAtMillis = result.finishedAtMillis.takeIf { it > 0L } ?: now,
                updatedAtMillis = now,
            )
        } else {
            result
        }
    }

    private fun finishFailed(reason: String, schedule: SwarmScheduleResult? = null): SwarmRunState {
        val now = clock()
        val cleared = settleUnfinishedWorkers(_state.value.workers, now)
        val failed = _state.value.copy(
            status = SwarmRunStatus.FAILED,
            phaseLabel = "failed",
            blockerReason = reason,
            finishedAtMillis = now,
            workers = cleared,
            // Work that never ran is settled too, so the inspector does not leave rows spinning on
            // a run that is already over.
            taskProgress = settleUnfinishedTasks(_state.value.taskProgress),
        )
        _state.value = failed
        return failed
    }

    private fun finishCancelled(): SwarmRunState {
        val now = clock()
        val cancelledState = _state.value.copy(
            status = SwarmRunStatus.CANCELLED,
            phaseLabel = "cancelled",
            finishedAtMillis = now,
            workers = settleUnfinishedWorkers(_state.value.workers, now),
            taskProgress = settleUnfinishedTasks(_state.value.taskProgress),
        )
        _state.value = cancelledState
        return cancelledState
    }
}
