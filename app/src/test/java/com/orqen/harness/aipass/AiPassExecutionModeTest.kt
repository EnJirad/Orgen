package com.orqen.harness.aipass

import com.orqen.harness.model.AgentKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AiPassExecutionModeTest {

    private class RecordingTransport(
        private val reply: (String) -> AiPassTransportResult,
    ) : AiPassTransport {
        val sendCount = AtomicInteger(0)
        var lastUserPrompt: String = ""

        override suspend fun send(
            config: AiPassProviderConfig,
            secret: String,
            systemPrompt: String,
            userPrompt: String,
        ): AiPassTransportResult {
            sendCount.incrementAndGet()
            lastUserPrompt = userPrompt
            return reply(userPrompt)
        }

        override suspend fun testConnection(
            config: AiPassProviderConfig,
            secret: String,
        ): AiPassTransportResult = reply("ping")
    }

    private class RecordingExecutor : ExecutorProviderAdapter {
        override val executorAgent: AgentKind = AgentKind.CLAUDE_CODE
        val calls = AtomicInteger(0)

        override suspend fun execute(workOrder: StructuredWorkOrder, prompt: String): ExecutionEvidence {
            calls.incrementAndGet()
            return ExecutionEvidence(taskId = workOrder.taskId, status = ExecutionStatus.COMPLETED)
        }
    }

    private fun coordinator(transport: AiPassTransport) = AiPassCoordinator(AiPassPlanner(transport))

    private val directConfig = AiPassProviderConfig(
        executionMode = AiPassExecutionMode.DIRECT,
        endpointUrl = "https://gateway.example.com/v1",
        plannerModel = "aipass-1",
    )

    @Test
    fun executionModeStorageRoundTrip() {
        AiPassExecutionMode.entries.forEach { mode ->
            val config = AiPassProviderConfig(executionMode = mode)
            assertEquals(mode, AiPassProviderConfig.fromJson(config.toJson()).executionMode)
        }
        assertEquals(AiPassExecutionMode.PLANNER_EXECUTOR, AiPassExecutionMode.fromStorage("unknown"))
        assertEquals(AiPassExecutionMode.DIRECT, AiPassExecutionMode.fromStorage("DIRECT"))
        assertEquals(AiPassExecutionMode.NORMAL, AiPassExecutionMode.fromStorage(" normal "))
    }

    @Test
    fun pacingValuesAreSanitized() {
        val sanitized = AiPassProviderConfig(minRequestIntervalSeconds = 0, maxRequestsPerMinute = 999).sanitized()
        assertEquals(1, sanitized.minRequestIntervalSeconds)
        assertEquals(60, sanitized.maxRequestsPerMinute)
    }

    @Test
    fun directModeAnswersWithoutDispatchingToExecutor() = runBlocking {
        val transport = RecordingTransport {
            AiPassTransportResult.Success(
                content = "AiPASS answer",
                inputTokens = 30,
                outputTokens = 12,
                model = "aipass-1",
            )
        }
        val executor = RecordingExecutor()
        val result = coordinator(transport).run(
            sessionId = "s1",
            userRequest = "What is the plan?",
            projectRoot = null,
            config = directConfig,
            aiPassSecret = "token",
            executor = executor,
        )
        assertTrue(result.succeeded)
        assertEquals("AiPASS answer", result.finalResponse)
        assertEquals(0, executor.calls.get())
        assertEquals(1, transport.sendCount.get())
        assertEquals(1, result.roleUsage.plannerRequests)
        assertEquals(30L, result.roleUsage.plannerInputTokens)
    }

    @Test
    fun directModeReceivesConversationContext() = runBlocking {
        val transport = RecordingTransport { AiPassTransportResult.Success(content = "ok") }
        coordinator(transport).run(
            sessionId = "s1",
            userRequest = "Continue",
            projectRoot = null,
            config = directConfig,
            aiPassSecret = "token",
            executor = RecordingExecutor(),
            conversationContext = "User: hello\n\nAssistant: hi",
        )
        assertTrue(transport.lastUserPrompt.contains("User: hello"))
        assertTrue(transport.lastUserPrompt.contains("Continue"))
    }

    @Test
    fun directModeNeverReportsAnEmptyAnswerAsSuccess() = runBlocking {
        val transport = RecordingTransport { AiPassTransportResult.Success(content = "   ") }
        val result = coordinator(transport).run(
            sessionId = "s1",
            userRequest = "Answer",
            projectRoot = null,
            config = directConfig,
            aiPassSecret = "token",
            executor = RecordingExecutor(),
        )
        assertFalse(result.succeeded)
        assertNotNull(result.errorMessage)
        assertTrue(result.finalResponse.isEmpty())
    }

    @Test
    fun directModeSurfacesProviderFailure() = runBlocking {
        val transport = RecordingTransport {
            AiPassTransportResult.Failure("AiPASS returned 429", httpStatus = 429)
        }
        val result = coordinator(transport).run(
            sessionId = "s1",
            userRequest = "Answer",
            projectRoot = null,
            config = directConfig,
            aiPassSecret = "token",
            executor = RecordingExecutor(),
        )
        assertFalse(result.succeeded)
        assertEquals("AiPASS returned 429", result.errorMessage)
    }

    @Test
    fun plannerExecutorModeStillDispatchesWorkOrders() = runBlocking {
        val responses = ArrayDeque(
            listOf(
                AiPassTransportResult.Success(
                    content = """{"action":"DISPATCH_WORK_ORDER","planVersion":1,"summary":"work","workOrder":{"taskId":"t1","objective":"Update UI","implementationInstructions":"Edit Main.kt"}}""",
                ),
                AiPassTransportResult.Success(
                    content = """{"action":"COMPLETE","planVersion":1,"summary":"done","finalResponse":"All done"}""",
                ),
            ),
        )
        val transport = RecordingTransport { responses.removeFirst() }
        val executor = RecordingExecutor()
        val result = coordinator(transport).run(
            sessionId = "s1",
            userRequest = "Update the UI",
            projectRoot = null,
            config = AiPassProviderConfig(executionMode = AiPassExecutionMode.PLANNER_EXECUTOR),
            aiPassSecret = "token",
            executor = executor,
        )
        assertTrue(result.succeeded)
        assertEquals(1, executor.calls.get())
        assertEquals(1, result.tasksDispatched.size)
    }

    @Test
    fun rateLimitStopsFurtherPlannerRequestsHonestly() = runBlocking {
        val transport = RecordingTransport {
            AiPassTransportResult.Success(
                content = """{"action":"DISPATCH_WORK_ORDER","planVersion":1,"workOrder":{"taskId":"t1","objective":"x","implementationInstructions":"y"}}""",
            )
        }
        val limiter = AiPassRateLimiter(
            minIntervalMs = 200_000L,
            maxRequestsPerMinute = 10,
            clock = { 1_000L },
            sleeper = { _ -> },
        )
        val result = coordinator(transport).run(
            sessionId = "s1",
            userRequest = "Do work",
            projectRoot = null,
            config = AiPassProviderConfig(executionMode = AiPassExecutionMode.PLANNER_EXECUTOR, maxIterations = 4),
            aiPassSecret = "token",
            executor = RecordingExecutor(),
            rateLimiter = limiter,
        )
        assertFalse(result.succeeded)
        assertNotNull(result.errorMessage)
        assertTrue(result.errorMessage!!.contains("rate limit"))
        assertEquals(1, transport.sendCount.get())
    }

    @Test
    fun directModeHonoursRateLimitBeforeSending() = runBlocking {
        val transport = RecordingTransport { AiPassTransportResult.Success(content = "ok") }
        val limiter = AiPassRateLimiter(
            minIntervalMs = 200_000L,
            maxRequestsPerMinute = 10,
            clock = { 1_000L },
            sleeper = { _ -> },
        )
        // Burn the single available slot first.
        limiter.acquire()
        val result = coordinator(transport).run(
            sessionId = "s1",
            userRequest = "Answer",
            projectRoot = null,
            config = directConfig,
            aiPassSecret = "token",
            executor = RecordingExecutor(),
            rateLimiter = limiter,
        )
        assertFalse(result.succeeded)
        assertEquals(0, transport.sendCount.get())
    }

    @Test
    fun normalModeKeepsExecutorSelectionAndNeverTargetsAiPass() {
        val config = AiPassProviderConfig(
            executionMode = AiPassExecutionMode.NORMAL,
            executorAgent = AgentKind.DEEPSEEK_HARNESS,
        )
        assertEquals(AgentKind.DEEPSEEK_HARNESS, config.safeExecutorAgent)
        assertFalse(config.safeExecutorAgent == AgentKind.AIPASS)
    }
}
