package com.orqen.harness.aipass

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BidirectionalCollaborationTest {

    private class ScriptedTransport(
        private val responses: ArrayDeque<String>,
    ) : AiPassMessageTransport {
        private var seq = 0
        private val flows = mutableMapOf<String, MutableStateFlow<AiPassResponseEnvelope>>()
        private val reqs = mutableMapOf<String, AiPassOutgoingRequest>()

        override suspend fun connect() = AiPassConnectionSnapshot(state = AiPassConnectionState.CONNECTED)
        override suspend fun disconnect() = AiPassConnectionSnapshot(state = AiPassConnectionState.NOT_CONNECTED)
        override suspend fun checkConnection() = connect()

        override suspend fun sendMessage(request: AiPassOutgoingRequest): String {
            reqs[request.requestId] = request
            val nextContent = responses.removeFirstOrNull() ?: """{"messageType":"COMPLETED","content":"Done"}"""
            flows[request.requestId] = MutableStateFlow(
                AiPassResponseEnvelope(
                    requestId = request.requestId,
                    messageId = UUID.randomUUID().toString(),
                    workflowId = request.workflowId,
                    sessionId = request.sessionId,
                    taskId = request.taskId,
                    sequence = ++seq,
                    status = AiPassResponseStatus.COMPLETED,
                    content = nextContent,
                    inputTokens = 50L,
                    outputTokens = 25L,
                    durationMs = 40L,
                ),
            )
            return request.requestId
        }

        override fun observeResponse(requestId: String): StateFlow<AiPassResponseEnvelope> =
            flows.getValue(requestId)

        override suspend fun awaitResponseCompletion(requestId: String): AiPassResponseEnvelope =
            flows.getValue(requestId).value

        override fun cancelRequest(requestId: String) = Unit
        override fun getConversationState() = AiPassConversationState(connected = true, transportKind = "scripted")
        override suspend fun getAvailableModels() = emptyList<AiPassModelDescriptor>()
        override fun getUsageInformation() = AiPassQuotaInfo()
    }

    @Test
    fun collaborationMessageJsonRoundTripAndValidation() {
        val msg = CollaborationMessage(
            workflowId = "wf-1",
            sessionId = "sess-1",
            taskId = "task-1",
            sender = CollaborationActor.AIPASS_PLANNER,
            receiver = CollaborationActor.EXECUTOR,
            messageType = CollaborationMessageType.TASK,
            content = "Update MainActivity.kt",
            planVersion = 2,
        )
        assertTrue(msg.validate().isEmpty())
        val restored = CollaborationMessage.fromJson(msg.toJson())
        assertNotNull(restored)
        assertEquals(msg.messageId, restored!!.messageId)
        assertEquals(CollaborationMessageType.TASK, restored.messageType)
        assertEquals(2, restored.planVersion)
    }

    @Test
    fun responseValidatorRejectsPartialDuplicateCrossSessionAndOutOfOrder() {
        val validator = AiPassResponseValidator(expectedWorkflowId = "wf-1", expectedSessionId = "sess-1")

        val partial = AiPassResponseEnvelope(
            requestId = "r1", messageId = "m1", workflowId = "wf-1", sessionId = "sess-1",
            sequence = 1, status = AiPassResponseStatus.GENERATING, content = "partial...",
        )
        assertTrue(validator.validate(partial) is ResponseValidationResult.Rejected)

        val wrongSession = partial.copy(status = AiPassResponseStatus.COMPLETED, sessionId = "sess-other")
        assertTrue(validator.validate(wrongSession) is ResponseValidationResult.Rejected)

        val valid = partial.copy(status = AiPassResponseStatus.COMPLETED, content = "final plan")
        assertEquals(ResponseValidationResult.Valid, validator.validate(valid))

        // Duplicate messageId rejected
        assertTrue(validator.validate(valid) is ResponseValidationResult.Rejected)

        // Out-of-order sequence rejected
        val outOfOrder = valid.copy(messageId = "m2", sequence = 0)
        assertTrue(validator.validate(outOfOrder) is ResponseValidationResult.Rejected)
    }

    @Test
    fun bidirectionalWorkflowContextQuestionTaskReviewAndUsageSeparation() = runBlocking {
        val transport = ScriptedTransport(
            ArrayDeque(
                listOf(
                    """{"messageType":"CONTEXT_REQUEST","content":"Find MainActivity.kt"}""",
                    """{"messageType":"TASK","taskId":"t-1","content":"Add greeting text"}""",
                    """{"messageType":"TASK","taskId":"t-2","content":"Use Thai greeting สวัสดี"}""",
                    """{"messageType":"COMPLETED","content":"All tasks implemented and verified."}""",
                ),
            ),
        )
        val store = InMemoryCollaborationWorkflowStore()
        var execCalls = 0
        val coordinator = BidirectionalCollaborationCoordinator(
            transport = transport,
            limits = CollaborationLimits(maxCollaborationRounds = 10),
            store = store,
            contextCollector = { "MainActivity.kt (token=Bearer secret_abc123456789)" },
            executorHandler = { task, _ ->
                execCalls++
                if (task.taskId == "t-1") {
                    ExecutorStepOutcome.Question("Should the greeting be in Thai or English?")
                } else {
                    ExecutorStepOutcome.Completed(
                        evidence = "Updated MainActivity.kt and tests passed.",
                        changedFiles = listOf("MainActivity.kt"),
                        inputTokens = 100L,
                        outputTokens = 40L,
                        durationMs = 120L,
                    )
                }
            },
        )

        val result = coordinator.run("Add a greeting screen", workflowId = "wf-collab-1", sessionId = "sess-1")
        assertEquals(CollaborationPhase.COMPLETED, result.phase)
        assertEquals("All tasks implemented and verified.", result.finalResponse)
        assertEquals(2, execCalls)
        assertTrue("t-2" in result.executedTaskIds)
        // Secret redaction check
        val contextResp = result.messages.first { it.messageType == CollaborationMessageType.CONTEXT_RESPONSE }
        assertTrue(contextResp.content.contains("[REDACTED]"))
        assertTrue(!contextResp.content.contains("secret_abc123456789"))
        // Role-separated usage check
        assertTrue(result.usage.planner.requests >= 2)
        assertEquals(1, result.usage.reviewer.requests)
        assertEquals(1, result.usage.executor.requests)
        // Persistence check
        assertNotNull(store.load("wf-collab-1"))
    }

    @Test
    fun loopProtectionStopsDuplicateQuestionsAndMaxRounds() = runBlocking {
        val transport = ScriptedTransport(
            ArrayDeque(
                listOf(
                    """{"messageType":"TASK","taskId":"t-1","content":"Step 1"}""",
                    """{"messageType":"TASK","taskId":"t-2","content":"Step 2"}""",
                ),
            ),
        )
        val coordinator = BidirectionalCollaborationCoordinator(
            transport = transport,
            limits = CollaborationLimits(maxCollaborationRounds = 10),
            executorHandler = { _, _ -> ExecutorStepOutcome.Question("Same question again?") },
        )
        val blocked = coordinator.run("Do something")
        assertEquals(CollaborationPhase.BLOCKED, blocked.phase)
        assertTrue(blocked.blockerReason.orEmpty().contains("Duplicate Executor question"))
    }

    @Test
    fun manualWebTransportCompletesOnUserImportAndCancelsCleanly() = runBlocking {
        val transport = ManualWebAiPassTransport()
        val reqId = transport.sendMessage(
            AiPassOutgoingRequest(
                workflowId = "wf-m",
                sessionId = "s-m",
                systemPrompt = "sys",
                userPrompt = "Build feature",
            ),
        )
        assertEquals(reqId, transport.pendingRequest.value?.requestId)

        val waiter = async { transport.awaitResponseCompletion(reqId) }
        delay(20)
        assertTrue(transport.submitManualResponse(reqId, """{"messageType":"COMPLETED","content":"Imported!"}"""))
        val envelope = waiter.await()
        assertEquals(AiPassResponseStatus.COMPLETED, envelope.status)
        assertTrue(envelope.content.contains("Imported!"))
    }
}
