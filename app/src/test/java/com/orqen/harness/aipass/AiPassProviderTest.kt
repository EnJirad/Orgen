package com.orqen.harness.aipass

import com.orqen.harness.intelligence.SessionTelemetryStore
import com.orqen.harness.intelligence.TelemetryDisplayConfig
import com.orqen.harness.intelligence.UsageDataSource
import com.orqen.harness.intelligence.UsageDisplayMode
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ProviderKind
import com.orqen.harness.model.providersForAgent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPassProviderTest {

    @Test
    fun existingProvidersRetainOriginalSingleAgentBehavior() {
        assertTrue(ProviderKind.DEEPSEEK in providersForAgent(AgentKind.DEEPSEEK_HARNESS))
        assertTrue(ProviderKind.CLAUDE in providersForAgent(AgentKind.CLAUDE_CODE))
        assertTrue(providersForAgent(AgentKind.ANTIGRAVITY).isEmpty())
        assertTrue(providersForAgent(AgentKind.AIPASS).isEmpty())
        // Default telemetry stays collapsed (Compact) for minimal chat UI
        assertEquals(UsageDisplayMode.COMPACT, TelemetryDisplayConfig.DEFAULT.mode)
    }

    @Test
    fun recursiveAiPassExecutorSelectionIsPrevented() {
        assertFalse(AgentKind.AIPASS in AiPassProviderConfig.allowedExecutorAgents())
        assertEquals(AgentKind.CLAUDE_CODE, AiPassProviderConfig.sanitizeExecutorAgent(AgentKind.AIPASS))
        val cfg = AiPassProviderConfig(executorAgent = AgentKind.AIPASS).sanitized()
        assertEquals(AgentKind.CLAUDE_CODE, cfg.safeExecutorAgent)
        val order = StructuredWorkOrder(
            sessionId = "s1",
            objective = "Edit file",
            implementationInstructions = "Update Main.kt",
        )
        assertNotNull(TaskDispatcher.validate(order, AgentKind.AIPASS))
    }

    @Test
    fun configJsonRoundTripPreservesAllSettings() {
        val original = AiPassProviderConfig(
            endpointUrl = "https://aipass.example.org/v1",
            authType = AiPassAuthType.API_KEY,
            wireProtocol = AiPassWireProtocol.ANTHROPIC_MESSAGES,
            plannerModel = "aipass-architect-1",
            executorAgent = AgentKind.DEEPSEEK_HARNESS,
            executorProviderKind = ProviderKind.DEEPSEEK,
            executorModel = "deepseek-v4-flash",
            executorReasoningEffort = "low",
            permissionPolicy = AiPassPermissionPolicy.ALLOW_SAFE_TOOLS,
            maxIterations = 8,
            contextPolicy = AiPassContextPolicy.MINIMAL_DIFF,
        )
        val restored = AiPassProviderConfig.fromJson(original.toJson())
        assertEquals(original, restored)
    }

    @Test
    fun secretFilterRedactsKeysAndBlocksDestructiveCommands() {
        val raw = "Use sk-1234567890abcdefghijklmnop and Bearer abcdef1234567890"
        val sanitized = AiPassSecretFilter.sanitize(raw)
        assertFalse(sanitized.contains("sk-123456"))
        assertFalse(sanitized.contains("abcdef123456"))
        assertTrue(sanitized.contains("[REDACTED_SECRET]"))

        assertTrue(AiPassSecretFilter.containsDangerousCommand("rm -rf / "))
        assertTrue(AiPassSecretFilter.containsDangerousCommand("DROP TABLE users;"))
        assertFalse(AiPassSecretFilter.containsDangerousCommand("git status"))
    }

    @Test
    fun coordinatorDispatchesWorkOrderReviewsEvidenceAndReplansOnFailure() = runBlocking {
        val responses = ArrayDeque<AiPassTransportResult>().apply {
            // 1. Initial plan dispatches task 1
            add(
                AiPassTransportResult.Success(
                    content = """{"action":"DISPATCH_WORK_ORDER","planVersion":1,"summary":"Plan step 1","workOrder":{"taskId":"t1","objective":"Implement feature","implementationInstructions":"Edit Foo.kt","relevantFiles":["Foo.kt"],"acceptanceCriteria":["Compiles"]}}""",
                    inputTokens = 1000,
                    outputTokens = 200,
                    cacheReadTokens = 0,
                    cacheWriteTokens = 800,
                ),
            )
            // 2. Review sees failed execution -> replans task 2
            add(
                AiPassTransportResult.Success(
                    content = """{"action":"DISPATCH_WORK_ORDER","planVersion":2,"summary":"Fix compile error","workOrder":{"taskId":"t2","objective":"Fix syntax","implementationInstructions":"Fix missing import in Foo.kt"}}""",
                    inputTokens = 1200,
                    outputTokens = 180,
                    cacheReadTokens = 900,
                ),
            )
            // 3. Review sees verified evidence -> completes
            add(
                AiPassTransportResult.Success(
                    content = """{"action":"COMPLETE","planVersion":2,"summary":"Done","finalResponse":"Implemented and verified Foo.kt."}""",
                    inputTokens = 1100,
                    outputTokens = 150,
                    cacheReadTokens = 1000,
                ),
            )
        }

        val fakeTransport = object : AiPassTransport {
            override suspend fun send(
                config: AiPassProviderConfig,
                secret: String,
                systemPrompt: String,
                userPrompt: String,
            ): AiPassTransportResult = responses.removeFirst()

            override suspend fun testConnection(config: AiPassProviderConfig, secret: String): AiPassTransportResult =
                AiPassTransportResult.Success("OK")
        }

        var execCalls = 0
        val fakeExecutor = object : ExecutorProviderAdapter {
            override val executorAgent: AgentKind = AgentKind.DEEPSEEK_HARNESS
            override suspend fun execute(workOrder: StructuredWorkOrder, prompt: String): ExecutionEvidence {
                execCalls += 1
                assertTrue(prompt.contains(workOrder.taskId))
                return if (execCalls == 1) {
                    ExecutionEvidence(
                        taskId = workOrder.taskId,
                        status = ExecutionStatus.FAILED,
                        errorDetails = "Unresolved reference: Bar",
                    )
                } else {
                    ExecutionEvidence(
                        taskId = workOrder.taskId,
                        status = ExecutionStatus.COMPLETED,
                        modifiedFiles = listOf("Foo.kt"),
                        testResult = "All tests passed",
                    )
                }
            }
        }

        val coordinator = AiPassCoordinator(
            planner = AiPassPlanner(fakeTransport),
            recordTelemetry = false,
        )
        val result = coordinator.run(
            sessionId = "sess-1",
            userRequest = "Add Foo feature",
            projectRoot = null,
            config = AiPassProviderConfig(endpointUrl = "https://aipass.test/v1", executorAgent = AgentKind.DEEPSEEK_HARNESS),
            aiPassSecret = "test-secret",
            executor = fakeExecutor,
        )

        assertTrue(result.succeeded)
        assertEquals("Implemented and verified Foo.kt.", result.finalResponse)
        assertEquals(2, result.tasksDispatched.size)
        assertEquals(2, result.evidences.size)
        assertTrue(result.evidences[1].hasVerifiableEvidence)
        // Role-separated usage: 1 planner call + 2 review calls, 2 executor tasks
        assertEquals(1, result.roleUsage.plannerRequests)
        assertEquals(2, result.roleUsage.reviewRequests)
        assertEquals(2, result.roleUsage.executorTaskCount)
        assertEquals(1000L, result.roleUsage.plannerInputTokens)
        assertEquals(2300L, result.roleUsage.reviewInputTokens)
    }

    @Test
    fun aiPassFailureStopsWorkflowWithoutFallingBackToExecutorAsPlanner() = runBlocking {
        val failingTransport = object : AiPassTransport {
            override suspend fun send(
                config: AiPassProviderConfig,
                secret: String,
                systemPrompt: String,
                userPrompt: String,
            ): AiPassTransportResult = AiPassTransportResult.Failure(
                message = "AiPASS requires interactive login",
                httpStatus = 401,
                requiresHumanAuth = true,
            )

            override suspend fun testConnection(config: AiPassProviderConfig, secret: String): AiPassTransportResult =
                AiPassTransportResult.Failure("Unauthorized", 401, requiresHumanAuth = true)
        }

        var executorInvoked = false
        val executor = object : ExecutorProviderAdapter {
            override val executorAgent: AgentKind = AgentKind.CLAUDE_CODE
            override suspend fun execute(workOrder: StructuredWorkOrder, prompt: String): ExecutionEvidence {
                executorInvoked = true
                return ExecutionEvidence(workOrder.taskId, ExecutionStatus.COMPLETED)
            }
        }

        val coordinator = AiPassCoordinator(AiPassPlanner(failingTransport), recordTelemetry = false)
        val result = coordinator.run(
            sessionId = "sess-fail",
            userRequest = "Build feature",
            projectRoot = null,
            config = AiPassProviderConfig(endpointUrl = "https://aipass.test/v1"),
            aiPassSecret = "bad-token",
            executor = executor,
        )

        assertFalse(result.succeeded)
        assertTrue(result.requiresHumanAuth)
        assertFalse(executorInvoked)
    }

    @Test
    fun sessionTelemetryRemainsIsolatedAcrossSessions() {
        val store = SessionTelemetryStore()
        store.beginTurn("projA/chat1", "AiPASS Planner", "aipass-1")
        store.recordApiRequest(
            sessionKey = "projA/chat1",
            provider = "AiPASS Planner",
            model = "aipass-1",
            inputTokens = 500,
            outputTokens = 100,
            cacheReadTokens = 400,
            dataSource = UsageDataSource.PROVIDER_REPORTED,
        )
        store.beginTurn("projB/chat2", "DeepSeek", "deepseek-v4-flash")
        store.recordApiRequest(
            sessionKey = "projB/chat2",
            provider = "DeepSeek",
            model = "deepseek-v4-flash",
            inputTokens = 1200,
            outputTokens = 300,
            dataSource = UsageDataSource.PROVIDER_REPORTED,
        )

        val snapA = requireNotNull(store.snapshotForSession("projA/chat1"))
        val snapB = requireNotNull(store.snapshotForSession("projB/chat2"))
        assertEquals(500L, snapA.sessionInputTokens)
        assertEquals(400L, snapA.sessionCacheReadTokens)
        assertEquals(1200L, snapB.sessionInputTokens)
        assertEquals(0L, snapB.sessionCacheReadTokens)
    }
}
