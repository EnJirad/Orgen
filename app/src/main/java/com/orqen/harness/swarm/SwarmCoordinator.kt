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
    suspend fun runTask(member: SwarmMember, task: SwarmTask, priorOutputs: Map<String, String>): SwarmTaskOutcome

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
        val assigned = assignTasks(graph, config)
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

        // 4. A failed or blocked task means the team could not do the job.
        if (!schedule.allSucceeded) {
            val reason = when {
                schedule.budgetExhausted -> "budget exhausted (${schedule.budgetStopReason})"
                schedule.failed.isNotEmpty() -> "worker failed: ${schedule.failed.first().error.orEmpty()}"
                else -> "some tasks could not run"
            }
            return finishFailed(reason, schedule)
        }

        // 5. Lead merges the results.
        _state.value = _state.value.copy(status = SwarmRunStatus.MERGING, phaseLabel = "merging")
        val merged = try {
            executor.merge(request, config, schedule.outcomes)
        } catch (error: kotlinx.coroutines.CancellationException) {
            return finishCancelled()
        } catch (error: Throwable) {
            return finishFailed("merge failed: ${error.message.orEmpty()}", schedule)
        }

        // 6. Only now is the run complete.
        val completed = _state.value.copy(
            status = SwarmRunStatus.COMPLETED,
            phaseLabel = "completed",
            leadSummary = merged,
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
            executor.runTask(member, task, outputs.toMap())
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
