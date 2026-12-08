package com.orqen.harness.swarm

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the live inspector state published by [SwarmCoordinator]:
 * per-task progress, per-worker multi-task accumulation, and clean cancellation settlement.
 */
class SwarmCoordinatorStateTest {

    private fun team(workerCount: Int = 2): SwarmConfig {
        val lead = SwarmMember(
            id = "lead-1",
            role = SwarmRole.LEAD,
            name = "Lead",
            providerLabel = "OpenCode Go",
            providerKind = SwarmProviderIds.of("OPENCODE_GO"),
            model = "deepseek-v4.1-flash",
        )
        val workers = (0 until workerCount).map { index ->
            SwarmMember(
                id = "worker-$index",
                role = SwarmRole.WORKER,
                name = "Worker ${index + 1}",
                providerLabel = "OpenCode Go",
                providerKind = SwarmProviderIds.of("OPENCODE_GO"),
                model = "deepseek-v4.1-flash",
            )
        }
        return SwarmConfig(
            chatId = "chat-inspector",
            enabled = true,
            assignment = SwarmTaskAssignment.LEAD_PLANNED,
            members = listOf(lead) + workers,
            leadMemberId = lead.id,
        )
    }

    @Test
    fun `coordinator accumulates tokens, task count, and preserves first start time across tasks`() = runBlocking {
        val clockValue = AtomicLong(1_000L)
        val tasks = listOf(
            SwarmTask(id = "t1", title = "Parse models", detail = "Step 1", assignedMemberId = "worker-0"),
            SwarmTask(
                id = "t2",
                title = "Wire state",
                detail = "Step 2",
                assignedMemberId = "worker-0",
                dependsOn = setOf("t1"),
            ),
        )
        val executor = object : SwarmAgentExecutor {
            override suspend fun plan(request: String, config: SwarmConfig) = SwarmTaskGraph(tasks)

            override suspend fun runTask(
                member: SwarmMember,
                task: SwarmTask,
                priorOutputs: Map<String, String>,
                config: SwarmConfig?,
            ): SwarmTaskOutcome {
                val start = clockValue.addAndGet(100L)
                val end = clockValue.addAndGet(250L)
                return if (task.id == "t1") {
                    SwarmTaskOutcome(
                        taskId = task.id,
                        status = SwarmTaskStatus.SUCCESS,
                        output = "models ok",
                        startedAtMillis = start,
                        finishedAtMillis = end,
                        inputTokens = 120L,
                        outputTokens = 40L,
                    )
                } else {
                    SwarmTaskOutcome(
                        taskId = task.id,
                        status = SwarmTaskStatus.SUCCESS,
                        output = "state ok",
                        startedAtMillis = start,
                        finishedAtMillis = end,
                        inputTokens = 200L,
                        outputTokens = 60L,
                    )
                }
            }

            override suspend fun merge(
                request: String,
                config: SwarmConfig,
                outcomes: List<SwarmTaskOutcome>,
            ) = "all done"
        }

        val coordinator = SwarmCoordinator(
            config = team(workerCount = 1),
            executor = executor,
            clock = { clockValue.addAndGet(10L) },
        )

        val finalState = coordinator.run("Build feature")
        val worker = finalState.workers.getValue("worker-0")

        assertEquals(SwarmRunStatus.COMPLETED, finalState.status)
        assertEquals(2, finalState.totalTasks)
        assertEquals(2, finalState.doneTasks)
        assertEquals(0, finalState.failedTasks)
        assertEquals(1f, finalState.progressFraction, 1e-6f)
        assertEquals(SwarmTaskProgress.DONE, finalState.taskProgress["t1"])
        assertEquals(SwarmTaskProgress.DONE, finalState.taskProgress["t2"])

        assertEquals(SwarmWorkerStatus.COMPLETED, worker.status)
        assertEquals(2, worker.tasksCompleted)
        assertEquals("Wire state", worker.currentTaskTitle)
        assertEquals("Step 2", worker.currentTaskDetail)
        assertEquals(320L, worker.inputTokens)
        assertEquals(100L, worker.outputTokens)
        assertEquals(320L, finalState.totalInputTokens)
        assertEquals(100L, finalState.totalOutputTokens)
        assertTrue("worker start time should reflect first task start", worker.startedAtMillis in 1_000L..1_100L)
        assertTrue("worker duration should span from first start to last finish", worker.durationMillis > 0L)
        assertTrue(worker.updatedAtMillis >= worker.startedAtMillis)
    }

    @Test
    fun `cancel settles both running workers and queued tasks so inspector never spins forever`() = runBlocking {
        val taskStarted = CompletableDeferred<Unit>()
        val releaseTask = CompletableDeferred<Unit>()
        val tasks = listOf(
            SwarmTask(id = "t1", title = "Long task", assignedMemberId = "worker-0"),
            SwarmTask(id = "t2", title = "Queued task", assignedMemberId = "worker-1", dependsOn = setOf("t1")),
        )
        val executor = object : SwarmAgentExecutor {
            override suspend fun plan(request: String, config: SwarmConfig) = SwarmTaskGraph(tasks)

            override suspend fun runTask(
                member: SwarmMember,
                task: SwarmTask,
                priorOutputs: Map<String, String>,
                config: SwarmConfig?,
            ): SwarmTaskOutcome {
                taskStarted.complete(Unit)
                releaseTask.await()
                return SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.SUCCESS, output = "late")
            }

            override suspend fun merge(
                request: String,
                config: SwarmConfig,
                outcomes: List<SwarmTaskOutcome>,
            ) = "unreachable"
        }

        val coordinator = SwarmCoordinator(config = team(workerCount = 2), executor = executor)
        val runDeferred = async { coordinator.run("Long work") }

        taskStarted.await()
        // While t1 is executing, the live state reflects real running progress.
        val liveState = coordinator.state.value
        assertEquals(SwarmRunStatus.RUNNING, liveState.status)
        assertEquals(SwarmTaskProgress.RUNNING, liveState.taskProgress["t1"])
        assertEquals(SwarmTaskProgress.QUEUED, liveState.taskProgress["t2"])
        assertEquals(SwarmWorkerStatus.RUNNING, liveState.workers["worker-0"]?.status)
        assertEquals("Long task", liveState.workers["worker-0"]?.currentTaskTitle)

        coordinator.cancel()
        val cancelledSnapshot = coordinator.state.value
        assertEquals(SwarmRunStatus.CANCELLED, cancelledSnapshot.status)
        assertEquals(SwarmTaskProgress.FAILED, cancelledSnapshot.taskProgress["t1"])
        assertEquals(SwarmTaskProgress.FAILED, cancelledSnapshot.taskProgress["t2"])
        assertFalse(
            "no worker should remain RUNNING after cancel",
            cancelledSnapshot.workers.values.any { it.status == SwarmWorkerStatus.RUNNING || it.status == SwarmWorkerStatus.PENDING },
        )
        assertEquals(SwarmWorkerStatus.CANCELLED, cancelledSnapshot.workers["worker-0"]?.status)
        assertEquals(SwarmWorkerStatus.CANCELLED, cancelledSnapshot.workers["worker-1"]?.status)

        releaseTask.complete(Unit)
        val finalState = runDeferred.await()
        assertEquals(SwarmRunStatus.CANCELLED, finalState.status)
        assertFalse(
            finalState.workers.values.any { it.status == SwarmWorkerStatus.RUNNING || it.status == SwarmWorkerStatus.PENDING },
        )
    }

    @Test
    fun `failing all tasks settles unfinished tasks and pending workers cleanly`() = runBlocking {
        val tasks = listOf(
            SwarmTask(id = "t1", title = "Broken root", assignedMemberId = "worker-0"),
            SwarmTask(id = "t2", title = "Blocked child", assignedMemberId = "worker-1", dependsOn = setOf("t1")),
        )
        val executor = object : SwarmAgentExecutor {
            override suspend fun plan(request: String, config: SwarmConfig) = SwarmTaskGraph(tasks)

            override suspend fun runTask(
                member: SwarmMember,
                task: SwarmTask,
                priorOutputs: Map<String, String>,
                config: SwarmConfig?,
            ): SwarmTaskOutcome = SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.FAILED,
                error = "401 Unauthorized",
            )

            override suspend fun merge(
                request: String,
                config: SwarmConfig,
                outcomes: List<SwarmTaskOutcome>,
            ) = "unreachable"
        }

        val finalState = SwarmCoordinator(config = team(workerCount = 2), executor = executor).run("Fail gracefully")

        assertEquals(SwarmRunStatus.FAILED, finalState.status)
        assertEquals(SwarmTaskProgress.FAILED, finalState.taskProgress["t1"])
        assertEquals(SwarmTaskProgress.FAILED, finalState.taskProgress["t2"])
        assertEquals(SwarmWorkerStatus.FAILED, finalState.workers["worker-0"]?.status)
        assertEquals(SwarmWorkerStatus.CANCELLED, finalState.workers["worker-1"]?.status)
        assertEquals(1f, finalState.progressFraction, 1e-6f)
    }
}
