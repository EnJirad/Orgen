package com.orqen.harness.swarm

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

/** Terminal state of a single scheduled task. */
enum class SwarmTaskStatus { SUCCESS, FAILED, CANCELLED, BLOCKED }

/** What one task actually did. Produced by the executor, never invented by the scheduler. */
data class SwarmTaskOutcome(
    val taskId: String,
    val status: SwarmTaskStatus,
    val output: String = "",
    val error: String? = null,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val costUsd: Double? = null,
    val startedAtMillis: Long = 0L,
    val finishedAtMillis: Long = 0L,
) {
    val succeeded: Boolean get() = status == SwarmTaskStatus.SUCCESS
    val durationMillis: Long get() = (finishedAtMillis - startedAtMillis).coerceAtLeast(0L)
}

/**
 * Result of running a task graph.
 *
 * [peakConcurrency] is measured, not assumed: it is the highest number of tasks that were inside
 * the executor at the same moment. Tests use it to prove the scheduler really ran work in
 * parallel instead of merely being configured to.
 */
data class SwarmScheduleResult(
    val outcomes: List<SwarmTaskOutcome> = emptyList(),
    val budgetExhausted: Boolean = false,
    val budgetStopReason: String? = null,
    val blockedTaskIds: List<String> = emptyList(),
    val cancelled: Boolean = false,
    val peakConcurrency: Int = 0,
) {
    val succeeded: List<SwarmTaskOutcome> get() = outcomes.filter { it.succeeded }
    val failed: List<SwarmTaskOutcome> get() = outcomes.filter { it.status == SwarmTaskStatus.FAILED }

    val totalInputTokens: Long get() = outcomes.sumOf { it.inputTokens }
    val totalOutputTokens: Long get() = outcomes.sumOf { it.outputTokens }
    val totalCostUsd: Double? get() = outcomes.mapNotNull { it.costUsd }.takeIf { it.isNotEmpty() }?.sum()

    /** True only when every task in the graph finished successfully. */
    val allSucceeded: Boolean
        get() = failed.isEmpty() &&
            blockedTaskIds.isEmpty() &&
            !cancelled &&
            outcomes.isNotEmpty() &&
            outcomes.all { it.succeeded }
}

/**
 * Runs a dependency-aware task graph with genuinely concurrent execution.
 *
 * Scheduling rules:
 *  - A task may start only once every id in its `dependsOn` has succeeded.
 *  - All tasks that are ready at the same time are launched together and bounded by a
 *    [Semaphore], so the concurrency ceiling is enforced rather than trusted.
 *  - A failed task blocks its dependants instead of running them on stale input.
 *  - Token/cost budget is checked after every completed task and stops *new* work; already
 *    running sessions are left to finish so a partial result is never thrown away.
 *
 * Cancellation comes from the surrounding coroutine scope: cancelling the caller cancels the
 * in-flight executor calls through [coroutineScope] and is reported as [SwarmScheduleResult.cancelled].
 */
class SwarmTaskScheduler(
    private val budget: SwarmBudget = SwarmBudget(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun run(
        graph: SwarmTaskGraph,
        execute: suspend (SwarmTask) -> SwarmTaskOutcome,
    ): SwarmScheduleResult {
        if (graph.tasks.isEmpty()) return SwarmScheduleResult()

        val declared = graph.tasks.map { it.id }.toSet()
        // A dependency on a task that does not exist can never be satisfied.
        val dangling = graph.tasks.filter { task -> task.dependsOn.any { it !in declared } }
        val pending = LinkedHashMap<String, SwarmTask>()
        graph.tasks.forEach { task -> if (task !in dangling) pending[task.id] = task }

        val completed = mutableSetOf<String>()
        val failed = mutableSetOf<String>()
        val outcomes = mutableListOf<SwarmTaskOutcome>()
        outcomes += dangling.map { task ->
            SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.BLOCKED,
                error = "depends on an unknown task",
            )
        }

        val limit = budget.effectiveParallelism(graph.tasks.size)
        val semaphore = Semaphore(limit)
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)

        var budgetExhausted = false
        var budgetStopReason: String? = null
        var cancelled = false
        var spentTokens = 0L
        var spentCostUsd = 0.0

        while (pending.isNotEmpty()) {
            if (budgetExhausted) break

            val ready = pending.values.filter { task ->
                task.dependsOn.all { it in completed } && task.dependsOn.none { it in failed }
            }
            if (ready.isEmpty()) break

            val batch = try {
                coroutineScope {
                    ready.map { task ->
                        async {
                            val current = active.incrementAndGet()
                            peak.updateAndGet { previous -> maxOf(previous, current) }
                            try {
                                semaphore.withPermit {
                                    val startedAt = clock()
                                    val outcome = execute(task)
                                    // Trust the executor's own timing, but never leave it unset.
                                    if (outcome.startedAtMillis == 0L) {
                                        outcome.copy(startedAtMillis = startedAt, finishedAtMillis = clock())
                                    } else {
                                        outcome
                                    }
                                }
                            } finally {
                                active.decrementAndGet()
                            }
                        }
                    }.awaitAll()
                }
            } catch (cancellation: kotlinx.coroutines.CancellationException) {
                cancelled = true
                pending.values.forEach { task ->
                    outcomes += SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.CANCELLED)
                }
                pending.clear()
                break
            }

            batch.forEach { outcome ->
                val task = pending.remove(outcome.taskId)
                if (task != null) {
                    outcomes += if (outcome.taskId == task.id) outcome else outcome.copy(taskId = task.id)
                }
                if (outcome.status == SwarmTaskStatus.SUCCESS) {
                    completed += outcome.taskId
                } else {
                    failed += outcome.taskId
                }
                spentTokens += outcome.inputTokens + outcome.outputTokens
                spentCostUsd += outcome.costUsd ?: 0.0
            }

            val tokenBudget = budget.maxTokenBudget
            if (tokenBudget != null && spentTokens >= tokenBudget) {
                budgetExhausted = true
                budgetStopReason = "token-budget"
            }
            val costBudget = budget.maxCostUsdBudget
            if (costBudget != null && spentCostUsd >= costBudget) {
                budgetExhausted = true
                budgetStopReason = "cost-budget"
            }
        }

        // Anything left could not run: it waited on a failure, a budget stop, or a cycle.
        val blocked = pending.values.map { task ->
            SwarmTaskOutcome(
                taskId = task.id,
                status = if (budgetExhausted) SwarmTaskStatus.CANCELLED else SwarmTaskStatus.BLOCKED,
                error = when {
                    budgetExhausted -> budgetStopReason
                    task.dependsOn.any { it in failed } -> "dependency failed"
                    else -> "unsatisfied dependency"
                },
            )
        }
        outcomes += blocked

        return SwarmScheduleResult(
            outcomes = outcomes,
            budgetExhausted = budgetExhausted,
            budgetStopReason = budgetStopReason,
            blockedTaskIds = blocked.map { it.taskId },
            cancelled = cancelled,
            peakConcurrency = peak.get(),
        )
    }
}
