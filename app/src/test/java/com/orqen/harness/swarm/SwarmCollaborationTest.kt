package com.orqen.harness.swarm

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the part of a swarm that makes it a team rather than several agents in the same room:
 * a task that depends on another one really receives that task's result, so the second worker
 * builds on the first one's work instead of starting from nothing.
 */
class SwarmCollaborationTest {

    private fun team(): SwarmConfig {
        val lead = SwarmMember(
            id = "lead-1",
            role = SwarmRole.LEAD,
            name = "Lead",
            providerLabel = "OpenCode Go",
            providerKind = SwarmProviderIds.of("OPENCODE_GO"),
            model = "deepseek-v4.1-flash",
        )
        val workers = (0..1).map { index ->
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
            chatId = "chat-1",
            enabled = true,
            assignment = SwarmTaskAssignment.LEAD_PLANNED,
            members = listOf(lead) + workers,
            leadMemberId = lead.id,
        )
    }

    /** Executor that records exactly what each task was handed before it ran. */
    private class RecordingExecutor(
        private val graph: SwarmTaskGraph,
        private val output: (SwarmTask) -> String,
    ) : SwarmAgentExecutor {
        val seen = ConcurrentHashMap<String, Map<String, String>>()

        override suspend fun plan(request: String, config: SwarmConfig): SwarmTaskGraph = graph

        override suspend fun runTask(
            member: SwarmMember,
            task: SwarmTask,
            priorOutputs: Map<String, String>,
            config: SwarmConfig?,
        ): SwarmTaskOutcome {
            seen[task.title] = HashMap(priorOutputs)
            return SwarmTaskOutcome(
                taskId = task.id,
                status = SwarmTaskStatus.SUCCESS,
                output = output(task),
            )
        }

        override suspend fun merge(
            request: String,
            config: SwarmConfig,
            outcomes: List<SwarmTaskOutcome>,
        ): String = "merged answer"
    }

    @Test
    fun `a dependent task receives the result of the task it depends on`() = runBlocking {
        val first = SwarmTask(id = "a", title = "Write parser", detail = "", dependsOn = emptySet())
        val second = SwarmTask(id = "b", title = "Write screen", detail = "", dependsOn = setOf("a"))
        val executor = RecordingExecutor(SwarmTaskGraph(tasks = listOf(first, second))) { task ->
            if (task.id == "a") "parser source" else "screen source"
        }

        val run = SwarmCoordinator(team(), executor).run("Do the work")

        assertEquals(SwarmRunStatus.COMPLETED, run.status)
        // The dependency really ran before the dependent task, and its output crossed over.
        assertEquals(mapOf("a" to "parser source"), executor.seen["Write screen"])
        assertTrue(executor.seen["Write parser"].orEmpty().isEmpty())
    }

    @Test
    fun `every worker in the team finishes and the lead answer is the one reported`() = runBlocking {
        val left = SwarmTask(id = "a", title = "Write docs", detail = "", dependsOn = emptySet())
        val right = SwarmTask(id = "b", title = "Write tests", detail = "", dependsOn = emptySet())
        val executor = RecordingExecutor(SwarmTaskGraph(tasks = listOf(left, right))) { "done" }

        val run = SwarmCoordinator(team(), executor).run("Do the work")

        assertEquals(SwarmRunStatus.COMPLETED, run.status)
        // Both tasks really ran, on two different members of the team.
        assertTrue(executor.seen.containsKey("Write docs"))
        assertTrue(executor.seen.containsKey("Write tests"))
        assertEquals(2, run.workers.count { it.value.status == SwarmWorkerStatus.COMPLETED })
        assertEquals("merged answer", run.leadSummary)
    }
}
