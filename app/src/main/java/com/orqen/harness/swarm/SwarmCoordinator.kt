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
            _state.value = _state.value.copy(
                status = SwarmRunStatus.CANCELLED,
                phaseLabel = "cancelled",
                finishedAtMillis = clock(),
            )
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
        markWorker(member.id, SwarmWorkerStatus.RUNNING)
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
        if (outcome.succeeded) {
            outputs[task.id] = outcome.output
        }
        markWorker(
            memberId = member.id,
            status = if (outcome.succeeded) SwarmWorkerStatus.COMPLETED else SwarmWorkerStatus.FAILED,
            outcome = outcome,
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

    private fun markWorker(memberId: String, status: SwarmWorkerStatus, outcome: SwarmWorkerResult? = null) {
        _state.update { current ->
            val previous = current.workers[memberId] ?: SwarmWorkerResult(memberId = memberId, status = status)
            val merged = outcome ?: previous.copy(status = status)
            current.copy(workers = current.workers + (memberId to merged.copy(memberId = memberId, status = status)))
        }
    }

    private fun markWorker(memberId: String, status: SwarmWorkerStatus, outcome: SwarmTaskOutcome) {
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
        )
    }

    private fun finishFailed(reason: String, schedule: SwarmScheduleResult? = null): SwarmRunState {
        val cleared = _state.value.workers.mapValues { (_, result) ->
            if (result.status == SwarmWorkerStatus.PENDING || result.status == SwarmWorkerStatus.RUNNING) {
                result.copy(status = SwarmWorkerStatus.CANCELLED)
            } else {
                result
            }
        }
        val failed = _state.value.copy(
            status = SwarmRunStatus.FAILED,
            phaseLabel = "failed",
            blockerReason = reason,
            finishedAtMillis = clock(),
            workers = cleared,
        )
        _state.value = failed
        return failed
    }

    private fun finishCancelled(): SwarmRunState {
        val cancelledState = _state.value.copy(
            status = SwarmRunStatus.CANCELLED,
            phaseLabel = "cancelled",
            finishedAtMillis = clock(),
        )
        _state.value = cancelledState
        return cancelledState
    }
}
