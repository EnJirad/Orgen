package com.orqen.harness.swarm

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the swarm scheduler.
 *
 * Three defects are pinned here, all of which were visible to the user as a team that looked
 * busy but did not really work:
 *
 *  - the active counter lived outside the semaphore, so queued tasks were counted as running and
 *    "parallelism" was really the batch size;
 *  - the graph ran in waves, so a task whose dependency had already finished still waited for the
 *    slowest task in the same wave;
 *  - the budget was only checked after a batch finished and never accounted for work in flight.
 */
class SwarmSchedulerTest {

    private fun task(id: String, dependsOn: Set<String> = emptySet()) =
        SwarmTask(id = id, title = "task $id", dependsOn = dependsOn)

    private fun SwarmTask.succeededWith(
        inputTokens: Long = 0L,
        outputTokens: Long = 0L,
        costUsd: Double? = null,
    ) = SwarmTaskOutcome(
        taskId = id,
        status = SwarmTaskStatus.SUCCESS,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        costUsd = costUsd,
    )

    @Test
    fun `peak concurrency counts only workers that are actually executing`() = runBlocking {
        // Four independent tasks, two permits. If the counter sat outside the semaphore it would
        // report 4 here, because all four coroutines start before any permit is granted.
        val scheduler = SwarmTaskScheduler(SwarmBudget(maxParallelism = 2))
        val graph = SwarmTaskGraph(tasks = (1..4).map { task("t$it") })

        val result = scheduler.run(graph) { task ->
            delay(60)
            task.succeededWith()
        }

        assertEquals("two workers may run at once", 2, result.peakConcurrency)
        assertEquals(4, result.succeeded.size)
    }

    @Test
    fun `a task starts as soon as its own dependency finishes without waiting for the wave`() = runBlocking {
        // A finishes fast, C is slow and independent. B depends only on A, so it must start while C
        // is still running. An implementation that awaits a whole wave would delay B until C,
        // the slowest task in that wave, also finished.
        val startedAt = ConcurrentHashMap<String, Long>()
        val finishedAt = ConcurrentHashMap<String, Long>()
        val scheduler = SwarmTaskScheduler(SwarmBudget(maxParallelism = 2))
        val graph = SwarmTaskGraph(
            tasks = listOf(
                task("a"),
                task("b", dependsOn = setOf("a")),
                task("c"),
            ),
        )

        scheduler.run(graph) { task ->
            startedAt[task.id] = System.currentTimeMillis()
            delay(if (task.id == "c") 400 else 40)
            finishedAt[task.id] = System.currentTimeMillis()
            task.succeededWith()
        }

        val bStarted = startedAt.getValue("b")
        val cFinished = finishedAt.getValue("c")
        assertTrue(
            "dependent task should start while the unrelated slow task still runs " +
                "(b=$bStarted, c finished=$cFinished)",
            bStarted < cFinished,
        )
    }

    @Test
    fun `a failed task blocks only its own dependants`() = runBlocking {
        val executed = ConcurrentHashMap.newKeySet<String>()
        val scheduler = SwarmTaskScheduler(SwarmBudget(maxParallelism = 3))
        val graph = SwarmTaskGraph(
            tasks = listOf(
                task("root"),
                task("child", dependsOn = setOf("root")),
                task("grandchild", dependsOn = setOf("child")),
                task("unrelated"),
            ),
        )

        val result = scheduler.run(graph) { task ->
            executed += task.id
            if (task.id == "root") {
                SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.FAILED, error = "boom")
            } else {
                task.succeededWith()
            }
        }

        // The unrelated branch kept working.
        assertTrue("unrelated work must not be blocked", "unrelated" in executed)
        assertTrue(result.outcomes.first { it.taskId == "unrelated" }.succeeded)
        // The dependants never ran and are reported as blocked, not as silent successes.
        assertFalse("child" in executed)
        assertFalse("grandchild" in executed)
        assertEquals(SwarmTaskStatus.BLOCKED, result.outcomes.first { it.taskId == "child" }.status)
        assertEquals(SwarmTaskStatus.BLOCKED, result.outcomes.first { it.taskId == "grandchild" }.status)
        assertFalse(result.allSucceeded)
    }

    @Test
    fun `a dependency cycle is reported instead of deadlocking`() = runBlocking {
        val scheduler = SwarmTaskScheduler()
        val graph = SwarmTaskGraph(
            tasks = listOf(
                task("a", dependsOn = setOf("b")),
                task("b", dependsOn = setOf("a")),
                task("free"),
            ),
        )

        val result = scheduler.run(graph) { task -> task.succeededWith() }

        assertEquals(SwarmTaskStatus.BLOCKED, result.outcomes.first { it.taskId == "a" }.status)
        assertEquals(SwarmTaskStatus.BLOCKED, result.outcomes.first { it.taskId == "b" }.status)
        assertTrue(result.outcomes.first { it.taskId == "free" }.succeeded)
    }

    @Test
    fun `an unknown dependency blocks the task rather than running it on missing input`() = runBlocking {
        val scheduler = SwarmTaskScheduler()
        val graph = SwarmTaskGraph(tasks = listOf(task("a", dependsOn = setOf("ghost"))))

        val result = scheduler.run(graph) { task -> task.succeededWith() }

        assertEquals(SwarmTaskStatus.BLOCKED, result.outcomes.single().status)
        assertTrue(result.blockedTaskIds.contains("a"))
    }

    @Test
    fun `token budget stops new work once settled spend will not fit`() = runBlocking {
        // One worker at a time, 80 tokens spent per task, a 100 token ceiling. The reservation is
        // a third of the ceiling, so once the first task has settled its real cost the second can
        // no longer be admitted.
        val scheduler = SwarmTaskScheduler(
            SwarmBudget(maxParallelism = 1, maxTokenBudget = 100),
        )
        val graph = SwarmTaskGraph(tasks = listOf(task("a"), task("b"), task("c")))

        val result = scheduler.run(graph) { task ->
            delay(10)
            task.succeededWith(inputTokens = 40, outputTokens = 40)
        }

        assertEquals(1, result.succeeded.size)
        assertTrue("the run must report that the budget stopped it", result.budgetExhausted)
        assertEquals("token-budget", result.budgetStopReason)
        assertTrue(result.outcomes.count { it.status == SwarmTaskStatus.CANCELLED } >= 1)
    }

    @Test
    fun `cost budget is enforced the same way as the token budget`() = runBlocking {
        val scheduler = SwarmTaskScheduler(
            SwarmBudget(maxParallelism = 1, maxCostUsdBudget = 0.10),
        )
        val graph = SwarmTaskGraph(tasks = listOf(task("a"), task("b")))

        val result = scheduler.run(graph) { task ->
            delay(10)
            task.succeededWith(costUsd = 0.09)
        }

        assertEquals(1, result.succeeded.size)
        assertTrue(result.budgetExhausted)
        assertEquals("cost-budget", result.budgetStopReason)
    }

    @Test
    fun `a run with no budget set is never stopped for budget reasons`() = runBlocking {
        val scheduler = SwarmTaskScheduler(SwarmBudget(maxParallelism = 2))
        val graph = SwarmTaskGraph(tasks = (1..4).map { task("t$it") })

        val result = scheduler.run(graph) { task ->
            task.succeededWith(inputTokens = 1_000_000, costUsd = 99.0)
        }

        assertFalse("an unset budget is not a zero budget", result.budgetExhausted)
        assertNull(result.budgetStopReason)
        assertEquals(4, result.succeeded.size)
    }

    @Test
    fun `usage from lead planning worker review and retry is summed from real outcomes`() = runBlocking {
        val scheduler = SwarmTaskScheduler(SwarmBudget(maxParallelism = 2))
        val graph = SwarmTaskGraph(tasks = listOf(task("a"), task("b")))

        val result = scheduler.run(graph) { task ->
            task.succeededWith(inputTokens = 10, outputTokens = 5, costUsd = 0.02)
        }

        assertEquals(20L, result.totalInputTokens)
        assertEquals(10L, result.totalOutputTokens)
        assertEquals(0.04, result.totalCostUsd!!, 1e-9)
    }

    @Test
    fun `a run where every task failed is not reported as a success`() = runBlocking {
        val scheduler = SwarmTaskScheduler()
        val graph = SwarmTaskGraph(tasks = (1..3).map { task("t$it") })

        val result = scheduler.run(graph) { task ->
            SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.FAILED, error = "boom")
        }

        assertEquals(3, result.failed.size)
        assertTrue(result.succeeded.isEmpty())
        assertFalse(result.allSucceeded)
    }

    @Test
    fun `cancellation stops admitting new work`() = runBlocking {
        val scheduler = SwarmTaskScheduler(SwarmBudget(maxParallelism = 1))
        val graph = SwarmTaskGraph(tasks = (1..4).map { task("t$it") })
        val started = AtomicInteger(0)

        val job = launch {
            scheduler.run(graph) { task ->
                started.incrementAndGet()
                delay(5_000)
                task.succeededWith()
            }
        }
        delay(150)
        job.cancel()
        job.join()

        assertTrue("only the single permitted worker may have started", started.get() <= 1)
    }

    @Test
    fun `task timing is filled in even when the executor does not report it`() = runBlocking {
        val scheduler = SwarmTaskScheduler()
        val graph = SwarmTaskGraph(tasks = listOf(task("a")))

        val result = scheduler.run(graph) { task -> task.succeededWith() }

        val only = result.outcomes.single()
        assertTrue(only.startedAtMillis > 0L)
        assertTrue(only.finishedAtMillis >= only.startedAtMillis)
    }

    @Test
    fun `executor-supplied timing is preserved`() = runBlocking {
        val scheduler = SwarmTaskScheduler()
        val graph = SwarmTaskGraph(tasks = listOf(task("a")))

        val result = scheduler.run(graph) { task ->
            SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.SUCCESS,
                startedAtMillis = 1_000L,
                finishedAtMillis = 2_500L,
            )
        }

        assertEquals(1_500L, result.outcomes.single().durationMillis)
    }

    @Test
    fun `an empty graph completes without pretending work happened`() = runBlocking {
        val result = SwarmTaskScheduler().run(SwarmTaskGraph()) { task -> task.succeededWith() }

        assertTrue(result.outcomes.isEmpty())
        assertFalse(result.allSucceeded)
    }
}
