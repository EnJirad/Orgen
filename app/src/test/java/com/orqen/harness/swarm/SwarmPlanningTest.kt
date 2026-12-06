package com.orqen.harness.swarm

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the swarm paths that used to fail silently or block the user:
 * provider identity headers (OpenCode Go rejects requests without one), the local planner
 * fallback, and merge degradation when the lead cannot answer.
 */
class SwarmPlanningTest {

    private fun team(
        assignment: SwarmTaskAssignment = SwarmTaskAssignment.LEAD_PLANNED,
        briefs: List<String> = listOf("", ""),
    ): SwarmConfig {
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
            assignment = assignment,
            members = listOf(lead) + workers,
            leadMemberId = lead.id,
        )
    }

    private fun credentials(): Map<String, SwarmApiCredential> = mapOf(
        SwarmProviderIds.of("OPENCODE_GO") to SwarmApiCredential(
            baseUrl = "https://opencode.ai/inference/go/anthropic",
            apiKey = "test-key",
            protocol = "anthropic",
            sessionId = "ses_test",
        ),
    )

    /** Records whether the model was called, and returns whatever the test asks for. */
    private class FakeClient(private val reply: SwarmChatReply) : SwarmCompletionClient {
        var calls = 0
        override suspend fun complete(
            credential: SwarmApiCredential,
            model: String,
            systemPrompt: String,
            userPrompt: String,
            maxTokens: Int,
            promptCharBudget: Int,
        ): SwarmChatReply {
            calls++
            return reply
        }
    }

    // --- provider identity headers ------------------------------------------------------

    @Test
    fun `opencode go endpoint carries a stable session header`() {
        val headers = com.orqen.harness.network.providerIdentityHeaders(
            "https://opencode.ai/inference/go/anthropic/v1/messages",
            "abc123",
        )
        assertEquals("ses_abc123", headers["x-opencode-session"])
    }

    @Test
    fun `session id is url safe`() {
        val headers = com.orqen.harness.network.providerIdentityHeaders(
            "https://opencode.ai/inference/go/anthropic/v1/messages",
            "chat-1/worker-0",
        )
        assertEquals("ses_chat1worker0", headers["x-opencode-session"])
    }

    @Test
    fun `unrelated providers get no identity headers`() {
        val headers = com.orqen.harness.network.providerIdentityHeaders(
            "https://api.anthropic.com/v1/messages",
            "abc123",
        )
        assertTrue(headers.isEmpty())
    }

    @Test
    fun `opencode zen keeps its client session header`() {
        val headers = com.orqen.harness.network.providerIdentityHeaders(
            "https://opencode.ai/zen/v1/chat/completions",
            "abc123",
        )
        assertEquals("session-abc123", headers["x-session-id"])
    }

    // --- local planner -----------------------------------------------------------------

    @Test
    fun `fallback planner gives every worker its own task`() {
        val graph = SwarmLocalPlanner.byAngle("Build the feature", team(), "the lead was unreachable")
        assertEquals(2, graph.tasks.size)
        assertEquals(setOf("worker-0", "worker-1"), graph.tasks.mapNotNull { it.assignedMemberId }.toSet())
        // No dependencies means the whole team runs in one parallel wave.
        assertTrue(graph.tasks.all { it.dependsOn.isEmpty() })
        assertEquals(1, graph.waves().size)
    }

    @Test
    fun `fallback planner keeps each worker brief`() {
        val config = team(briefs = listOf("Write the tests", "Review the build"))
        val graph = SwarmLocalPlanner.fromBriefs("Ship it", config)
        assertEquals(2, graph.tasks.size)
        assertTrue(graph.tasks[0].title.contains("tests"))
        assertTrue(graph.tasks[1].title.contains("build"))
    }

    @Test
    fun `briefs without any text fall back to angles`() {
        val graph = SwarmLocalPlanner.fromBriefs("Ship it", team(briefs = listOf("", "")))
        assertEquals(2, graph.tasks.size)
    }

    // --- executor fallback -------------------------------------------------------------

    @Test
    fun `transport failure falls back to a local plan and says so`() = runBlocking {
        val client = FakeClient(
            SwarmChatReply(httpStatus = 400, errorMessage = "HTTP 400 from opencode.ai"),
        )
        val executor = ProviderSwarmExecutor(credentials(), client = client)
        val graph = executor.plan("Add a feature", team())

        assertEquals(1, client.calls)
        assertTrue(graph.tasks.isNotEmpty())
        assertNotNull("a fallback plan must be announced", executor.planNotice)
    }

    @Test
    fun `auth failure is surfaced instead of hidden behind a fallback`() = runBlocking {
        val client = FakeClient(
            SwarmChatReply(httpStatus = 401, errorMessage = "HTTP 401 from the provider"),
        )
        val executor = ProviderSwarmExecutor(credentials(), client = client)
        val error = runCatching { executor.plan("Add a feature", team()) }.exceptionOrNull()
        assertTrue(error is SwarmNotRunnableException)
        assertTrue(error?.message.orEmpty().contains("401"))
    }

    @Test
    fun `user defined briefs skip the model entirely`() = runBlocking {
        val client = FakeClient(SwarmChatReply(httpStatus = 500, errorMessage = "must not be called"))
        val executor = ProviderSwarmExecutor(credentials(), client = client)
        val graph = executor.plan(
            "Add the feature",
            team(assignment = SwarmTaskAssignment.USER_DEFINED, briefs = listOf("Do the first half", "Do the second half")),
        )

        assertEquals(0, client.calls)
        assertEquals(2, graph.tasks.size)
        assertNull(executor.planNotice)
    }

    @Test
    fun `missing lead key still produces a runnable plan`() = runBlocking {
        val executor = ProviderSwarmExecutor(emptyMap(), client = FakeClient(SwarmChatReply()))
        val graph = executor.plan("Add a feature", team())
        assertTrue(graph.tasks.isNotEmpty())
        assertNotNull(executor.planNotice)
    }

    // --- merge degradation -------------------------------------------------------------

    @Test
    fun `merge keeps worker results when the lead call fails`() = runBlocking {
        val client = FakeClient(SwarmChatReply(httpStatus = 503, errorMessage = "HTTP 503 from the provider"))
        val executor = ProviderSwarmExecutor(credentials(), client = client)
        val merged = executor.merge(
            "Add a feature",
            team(),
            listOf(
                SwarmTaskOutcome(taskId = "worker-0", status = SwarmTaskStatus.SUCCESS, output = "first finding"),
                SwarmTaskOutcome(taskId = "worker-1", status = SwarmTaskStatus.SUCCESS, output = "second finding"),
            ),
        )
        assertTrue(merged.contains("first finding"))
        assertTrue(merged.contains("second finding"))
    }

    // --- coordinator notice ------------------------------------------------------------

    @Test
    fun `coordinator publishes the planner notice`() = runBlocking {
        val config = team()
        val executor = object : SwarmAgentExecutor {
            override val planNotice: String? = "local plan used"
            override suspend fun plan(request: String, config: SwarmConfig): SwarmTaskGraph =
                SwarmLocalPlanner.byAngle(request, config, "test")
            override suspend fun runTask(
                member: SwarmMember,
                task: SwarmTask,
                priorOutputs: Map<String, String>,
                config: SwarmConfig?,
            ): SwarmTaskOutcome = SwarmTaskOutcome(taskId = task.id, status = SwarmTaskStatus.SUCCESS, output = "done")
            override suspend fun merge(
                request: String,
                config: SwarmConfig,
                outcomes: List<SwarmTaskOutcome>,
            ): String = "merged"
        }
        val run = SwarmCoordinator(config, executor).run("Add a feature")

        assertEquals(SwarmRunStatus.COMPLETED, run.status)
        assertEquals("local plan used", run.plannerNotice)
        // The two workers ran; the lead only plans and merges, so it never takes a task.
        assertEquals(2, run.workers.count { it.value.status == SwarmWorkerStatus.COMPLETED })
        assertEquals(2, run.taskGraph.tasks.size)
    }

    // --- reply classification ----------------------------------------------------------

    @Test
    fun `auth failures are classified and never treated as retryable success`() {
        val reply = SwarmChatReply(httpStatus = 403, errorMessage = "HTTP 403")
        assertTrue(reply.isAuthFailure)
        assertFalse(reply.succeeded)
    }
}
