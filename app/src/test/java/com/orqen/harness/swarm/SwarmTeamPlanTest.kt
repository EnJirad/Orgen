package com.orqen.harness.swarm

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the coordination rules that make a team actually work together:
 *
 *  - two tasks that edit the same file are ordered instead of racing,
 *  - a worker that failed for a recoverable reason is repaired once,
 *  - finished work is never thrown away because one task failed,
 *  - the plan reader keeps the file scope the lead declared.
 */
class SwarmTeamPlanTest {

    private fun team(briefs: List<String> = listOf("", "")): SwarmConfig {
        val lead = SwarmMember(
            id = "lead-1",
            role = SwarmRole.LEAD,
            name = "Lead",
            providerLabel = "OpenCode Go",
            providerKind = SwarmProviderIds.of("OPENCODE_GO"),
            model = "deepseek-v4.1-flash",
        )
        val workers = briefs.mapIndexed { index, brief ->
            SwarmMember(
                id = "worker-$index",
                role = SwarmRole.WORKER,
                name = "Worker ${index + 1}",
                providerLabel = "OpenCode Go",
                providerKind = SwarmProviderIds.of("OPENCODE_GO"),
                model = "deepseek-v4.1-flash",
                brief = brief,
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

    private fun task(id: String, title: String = id, files: List<String> = emptyList()) =
        SwarmTask(id = id, title = title, detail = "", owns = files, dependsOn = emptySet())

    // --- file ownership --------------------------------------------------------------

    @Test
    fun `tasks that share a file are ordered instead of racing`() {
        val graph = SwarmTaskGraph(
            tasks = listOf(
                task("a", files = listOf("app/Main.kt")),
                task("b", files = listOf("app/Main.kt")),
            ),
        )
        val coordinated = SwarmTeamPlan.serializeSharedFiles(graph)

        assertTrue(coordinated.tasks[1].dependsOn.contains("a"))
        // The earlier task must not wait on the later one, or the graph would be a cycle.
        assertTrue(coordinated.tasks[0].dependsOn.isEmpty())
        assertTrue(coordinated.cycles().isEmpty())
    }

    @Test
    fun `tasks with different files stay parallel`() {
        val graph = SwarmTaskGraph(
            tasks = listOf(
                task("a", files = listOf("app/Main.kt")),
                task("b", files = listOf("app/Other.kt")),
            ),
        )
        val coordinated = SwarmTeamPlan.serializeSharedFiles(graph)

        assertTrue(coordinated.tasks[1].dependsOn.isEmpty())
        assertTrue(SwarmTeamPlan.conflictingPairs(coordinated).isEmpty())
    }

    @Test
    fun `file paths are compared regardless of formatting`() {
        val graph = SwarmTaskGraph(
            tasks = listOf(
                task("a", files = listOf("./App/Main.kt")),
                task("b", files = listOf("app\\main.kt")),
            ),
        )
        val coordinated = SwarmTeamPlan.serializeSharedFiles(graph)

        assertEquals(setOf("a"), coordinated.tasks[1].dependsOn)
        assertEquals("app/main.kt", SwarmTeamPlan.canonicalPath("./App/Main.kt"))
    }

    @Test
    fun `tasks without a declared file scope are untouched`() {
        val graph = SwarmTaskGraph(tasks = listOf(task("a"), task("b")))
        val coordinated = SwarmTeamPlan.serializeSharedFiles(graph)

        assertTrue(coordinated.tasks.all { it.dependsOn.isEmpty() })
    }

    // --- gaps ------------------------------------------------------------------------

    @Test
    fun `unfinished work is appended so a partial run cannot look complete`() {
        val merged = "All done."
        val gaps = listOf("Tests — HTTP 429")
        val combined = SwarmTeamPlan.withGaps(merged, gaps)

        assertTrue(combined.startsWith(merged))
        assertTrue(combined.contains("Unfinished work"))
        assertTrue(combined.contains("Tests — HTTP 429"))
    }

    @Test
    fun `a complete run keeps the answer untouched`() {
        assertEquals("All done.", SwarmTeamPlan.withGaps("All done.", emptyList()))
    }

    // --- parser ----------------------------------------------------------------------

    @Test
    fun `the lead's declared files are kept on the task`() {
        val raw = """
            {"tasks":[{"id":"t1","title":"Add the screen","files":["ui/Screen.kt","ui/Theme.kt"]}]}
        """.trimIndent()
        val graph = SwarmPlanParser.parse(raw, team())

        assertEquals(listOf("ui/Screen.kt", "ui/Theme.kt"), graph.tasks.single().owns)
    }

    @Test
    fun `files written as one comma separated string are accepted`() {
        val raw = """{"tasks":[{"title":"Fix build","files":"build.gradle.kts, gradle.properties"}]}"""
        val graph = SwarmPlanParser.parse(raw, team())

        assertEquals(listOf("build.gradle.kts", "gradle.properties"), graph.tasks.single().owns)
    }

    @Test
    fun `a plan without file scope still parses`() {
        val raw = """{"tasks":[{"title":"Investigate the crash"}]}"""
        val graph = SwarmPlanParser.parse(raw, team())

        assertTrue(graph.tasks.single().owns.isEmpty())
    }

    // --- coordinator resilience ------------------------------------------------------

    /** Executor whose worker behaviour is decided per task id by the test. */
    private class ScriptedExecutor(
        private val graph: SwarmTaskGraph,
        private val behaviour: (SwarmTask, Int) -> SwarmTaskOutcome,
    ) : SwarmAgentExecutor {
        val calls = java.util.concurrent.ConcurrentHashMap<String, Int>()

        override suspend fun plan(request: String, config: SwarmConfig): SwarmTaskGraph = graph

        override suspend fun runTask(
            member: SwarmMember,
            task: SwarmTask,
            priorOutputs: Map<String, String>,
            config: SwarmConfig?,
        ): SwarmTaskOutcome {
            val attempt = calls.merge(task.title, 1) { previous, _ -> previous + 1 } ?: 1
            return behaviour(task, attempt)
        }

        override suspend fun merge(
            request: String,
            config: SwarmConfig,
            outcomes: List<SwarmTaskOutcome>,
        ): String = "merged answer"
    }

    @Test
    fun `a task that failed for a recoverable reason is repaired and the run completes`() = runBlocking {
        val graph = SwarmTaskGraph(tasks = listOf(task("a", "Write tests"), task("b", "Write docs")))
        val executor = ScriptedExecutor(graph) { task, attempt ->
            if (task.title.startsWith("Repair:") || attempt > 1) {
                SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.SUCCESS, output = "done")
            } else {
                SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.FAILED, error = "connection reset")
            }
        }

        val run = SwarmCoordinator(team(), executor).run("Do the work")

        assertEquals(SwarmRunStatus.COMPLETED, run.status)
        assertTrue(run.gaps.isEmpty())
        // The lead only plans and merges, so only the two workers take tasks.
        assertEquals(2, run.workers.count { it.value.status == SwarmWorkerStatus.COMPLETED })
    }

    @Test
    fun `finished work is kept when another task cannot finish`() = runBlocking {
        val graph = SwarmTaskGraph(tasks = listOf(task("a", "Add parser"), task("b", "Add screen")))
        val executor = ScriptedExecutor(graph) { task, _ ->
            if (task.title == "Add screen") {
                // Credentials rejected: retrying this one would just burn budget twice.
                SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.FAILED, error = "authentication failed")
            } else {
                SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.SUCCESS, output = "parser done")
            }
        }

        val run = SwarmCoordinator(team(), executor).run("Do the work")

        assertEquals(SwarmRunStatus.COMPLETED, run.status)
        assertEquals(1, run.gaps.size)
        assertTrue(run.gaps.first().contains("Add screen"))
        assertTrue(run.leadSummary.contains("merged answer"))
        assertTrue(run.leadSummary.contains("Unfinished work"))
    }

    @Test
    fun `a run where nothing succeeded still fails honestly`() = runBlocking {
        val graph = SwarmTaskGraph(tasks = listOf(task("a", "Only task")))
        val executor = ScriptedExecutor(graph) { task, _ ->
            SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.FAILED, error = "authentication failed")
        }

        val run = SwarmCoordinator(team(), executor).run("Do the work")

        assertEquals(SwarmRunStatus.FAILED, run.status)
        assertFalse(run.blockerReason.isNullOrBlank())
    }
}
