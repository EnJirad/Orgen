package com.orqen.harness.swarm

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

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
 * [peakConcurrency] is measured, not assumed: it is the highest number of tasks that were
 * *executing* at the same moment. Tasks queued for a permit are not counted, which is what makes
 * the number a truthful measure of real parallelism.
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
 * This scheduler replaced a wave-based one that had three defects:
 *
 *  1. **It measured the wrong concurrency.** The active counter was incremented *before* the
 *     semaphore permit was taken, so queued tasks counted as running and `peakConcurrency`
 *     reported the batch size rather than the number of workers actually executing.
 *  2. **It ran in waves.** Every ready task was launched as one batch and the batch was awaited
 *     in full before the next one was computed, so a task whose dependency finished early still
 *     waited for the slowest task in its wave. Now each task owns a coroutine that awaits only
 *     its own dependencies, so it starts the moment they are done.
 *  3. **It only checked the budget between waves**, and only against work already spent — never
 *     against work in flight, so a run could overshoot its ceiling by everything already admitted.
 *
 * Scheduling rules:
 *  - a task starts as soon as every id in `dependsOn` has succeeded;
 *  - concurrency is bounded by a [Semaphore] and used slots are counted inside the permit;
 *  - a failed task blocks only its own dependants, transitively; unrelated branches continue;
 *  - tokens and cost are reserved *before* a task is admitted and settled when it finishes;
 *  - tasks caught in a dependency cycle are reported instead of deadlocking the run.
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
        val outcomes = ConcurrentHashMap<String, SwarmTaskOutcome>()
        val gates = graph.tasks.associate { it.id to CompletableDeferred<SwarmTaskOutcome>() }

        // A dependency on a task that does not exist can never be satisfied.
        val dangling = graph.tasks.filter { task -> task.dependsOn.any { it !in declared } }
        // Tasks inside (or downstream of) a cycle would wait on a gate nobody ever completes.
        val cyclicIds = graph.cycles().toSet()

        (dangling + graph.tasks.filter { it.id in cyclicIds && it !in dangling })
            .distinctBy { it.id }
            .forEach { task ->
                val blocked = SwarmTaskOutcome(
                    taskId = task.id,
                    status = SwarmTaskStatus.BLOCKED,
                    error = if (task.dependsOn.any { it !in declared }) {
                        "depends on an unknown task"
                    } else {
                        "dependency cycle"
                    },
                )
                outcomes[task.id] = blocked
                gates.getValue(task.id).complete(blocked)
            }

        val startable = graph.tasks.filter { it.id !in outcomes.keys }
        val limit = budget.effectiveParallelism(startable.size)
        val semaphore = Semaphore(limit)
        val running = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val ledger = BudgetLedger(maxTokens = budget.maxTokenBudget, maxCostUsd = budget.maxCostUsdBudget)

        // Reserve an even share of the ceiling per task so in-flight work is never invisible to
        // the admission check.
        val perTaskTokens = budget.maxTokenBudget
            ?.let { (it / startable.size.coerceAtLeast(1)).coerceAtLeast(1L) } ?: 0L
        val perTaskCost = budget.maxCostUsdBudget
            ?.let { (it / startable.size.coerceAtLeast(1)).coerceAtLeast(0.0) } ?: 0.0

        var cancelled = false
        try {
            coroutineScope {
                startable.map { task ->
                    async {
                        // 1. Wait for this task's own dependencies only — no wave barrier.
                        val dependencyOutcomes = task.dependsOn.map { id -> gates.getValue(id).await() }
                        val failedDependency = dependencyOutcomes.firstOrNull { !it.succeeded }
                        if (failedDependency != null) {
                            val blocked = SwarmTaskOutcome(
                                taskId = task.id,
                                status = SwarmTaskStatus.BLOCKED,
                                error = if (failedDependency.status == SwarmTaskStatus.BLOCKED) {
                                    "dependency blocked"
                                } else {
                                    "dependency failed"
                                },
                            )
                            outcomes[task.id] = blocked
                            gates.getValue(task.id).complete(blocked)
                            return@async blocked
                        }

                        // 2. Reserve the budget *inside* the permit, so the reservation
                        //    reflects work that is actually running rather than work that is
                        //    merely queued. A task that cannot be admitted is reported instead
                        //    of starting and overshooting the ceiling.
                        var admitted = false
                        val outcome = try {
                            semaphore.withPermit {
                                val stopReason = ledger.reserve(perTaskTokens, perTaskCost)
                                if (stopReason != null) {
                                    SwarmTaskOutcome(
                                        taskId = task.id,
                                        status = SwarmTaskStatus.CANCELLED,
                                        error = stopReason,
                                    )
                                } else {
                                    admitted = true
                                    // The slot is counted inside the permit so a queued task is
                                    // never mistaken for a running one.
                                    val current = running.incrementAndGet()
                                    peak.updateAndGet { previous -> maxOf(previous, current) }
                                    try {
                                        val startedAt = clock()
                                        val result = execute(task)
                                        if (result.startedAtMillis == 0L) {
                                            result.copy(startedAtMillis = startedAt, finishedAtMillis = clock())
                                        } else {
                                            result
                                        }
                                    } finally {
                                        running.decrementAndGet()
                                    }
                                }
                            }
                        } finally {
                            if (admitted) ledger.release(perTaskTokens, perTaskCost)
                        }
                        if (admitted) ledger.settle(outcome)

                        outcomes[task.id] = outcome
                        gates.getValue(task.id).complete(outcome)
                        outcome
                    }
                }.awaitAll()
            }
        } catch (cancellation: CancellationException) {
            // Report what really happened instead of leaving tasks "running" for ever.
            cancelled = true
            startable.filter { it.id !in outcomes.keys }.forEach { task ->
                val stop = SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.CANCELLED)
                outcomes[task.id] = stop
                val gate = gates.getValue(task.id)
                if (!gate.isCompleted) gate.complete(stop)
            }
        }

        val all = graph.tasks.mapNotNull { outcomes[it.id] }
        return SwarmScheduleResult(
            outcomes = all,
            budgetExhausted = ledger.stopReason != null,
            budgetStopReason = ledger.stopReason,
            blockedTaskIds = all
                .filter { it.status == SwarmTaskStatus.BLOCKED || it.status == SwarmTaskStatus.CANCELLED }
                .map { it.taskId },
            cancelled = cancelled,
            peakConcurrency = peak.get(),
        )
    }
}

/**
 * Token and cost accounting with in-flight reservations.
 *
 * A budget that only counts settled work cannot stop a run from overshooting: by the time the
 * results arrive, every task is already running. Admission therefore reserves an estimate first
 * and settles the real number afterwards.
 */
private class BudgetLedger(
    private val maxTokens: Long?,
    private val maxCostUsd: Double?,
) {
    private val lock = Mutex()
    private val spentTokens = AtomicLong(0)
    private var spentCost = 0.0
    private var reservedTokens = 0L
    private var reservedCost = 0.0

    @Volatile
    var stopReason: String? = null
        private set

    /** Returns the stop reason when the task must not start, or null when it is admitted. */
    suspend fun reserve(tokens: Long, cost: Double): String? = lock.withLock {
        stopReason?.let { return@withLock it }
        if (maxTokens != null && spentTokens.get() + reservedTokens + tokens > maxTokens) {
            stopReason = "token-budget"
            return@withLock stopReason
        }
        if (maxCostUsd != null && spentCost + reservedCost + cost > maxCostUsd) {
            stopReason = "cost-budget"
            return@withLock stopReason
        }
        reservedTokens += tokens
        reservedCost += cost
        null
    }

    suspend fun release(tokens: Long, cost: Double) = lock.withLock {
        reservedTokens = (reservedTokens - tokens).coerceAtLeast(0L)
        reservedCost = (reservedCost - cost).coerceAtLeast(0.0)
    }

    suspend fun settle(outcome: SwarmTaskOutcome) = lock.withLock {
        spentTokens.addAndGet(outcome.inputTokens + outcome.outputTokens)
        spentCost += outcome.costUsd ?: 0.0
    }
}
