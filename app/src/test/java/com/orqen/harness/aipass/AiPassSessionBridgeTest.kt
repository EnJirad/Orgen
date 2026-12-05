package com.orqen.harness.aipass

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPassSessionBridgeTest {

    private class FakeAiPassTransport(
        private val reply: () -> AiPassTransportResult,
    ) : AiPassTransport {
        override suspend fun send(
            config: AiPassProviderConfig,
            secret: String,
            systemPrompt: String,
            userPrompt: String,
        ): AiPassTransportResult = reply()

        override suspend fun testConnection(
            config: AiPassProviderConfig,
            secret: String,
        ): AiPassTransportResult = reply()
    }

    @Test
    fun directAiPassWebPortalReportsUnsupportedInsteadOfFakeConnected() = runBlocking {
        val adapter = AiPassBridgeAdapter(
            underlyingTransport = FakeAiPassTransport {
                AiPassTransportResult.Success(content = "OK", model = "fake")
            },
        )
        val config = AiPassProviderConfig(
            sessionMode = AiPassSessionMode.AUTHORIZED_SESSION_BRIDGE,
            endpointUrl = "https://de.aipass.net/chat",
        )
        val snapshot = adapter.connect(config, secret = "session-cookie")
        assertEquals(AiPassConnectionState.UNSUPPORTED_CONNECTION, snapshot.state)
        assertFalse(snapshot.isVerifiedConnected)
        assertTrue(snapshot.statusDetail.contains("de.aipass.net"))
    }

    @Test
    fun verifiedRoundTripTransitionsToConnectedAndRecordsModel() = runBlocking {
        val sessionManager = AiPassSessionManager()
        val adapter = AiPassBridgeAdapter(
            underlyingTransport = FakeAiPassTransport {
                AiPassTransportResult.Success(
                    content = "OK",
                    inputTokens = 12,
                    outputTokens = 4,
                    httpStatus = 200,
                    durationMs = 85,
                    model = "aipass-planner-v1",
                )
            },
            sessionManager = sessionManager,
        )
        val config = AiPassProviderConfig(
            sessionMode = AiPassSessionMode.AUTHORIZED_SESSION_BRIDGE,
            endpointUrl = "https://gateway.example.com/v1",
        )
        val snapshot = adapter.connect(config, secret = "valid-token")
        assertEquals(AiPassConnectionState.CONNECTED, snapshot.state)
        assertTrue(snapshot.isVerifiedConnected)
        assertEquals("aipass-planner-v1", snapshot.account.verifiedModel)
        assertEquals(1, sessionManager.modelRegistry.discoveredModels.value.size)
        assertEquals(12L, adapter.usageInfo().totalInputTokens)

        val afterDisconnect = adapter.disconnect()
        assertEquals(AiPassConnectionState.NOT_CONNECTED, afterDisconnect.state)
        assertTrue(sessionManager.modelRegistry.discoveredModels.value.isEmpty())
    }

    @Test
    fun unauthorizedMapsToSessionExpiredAndForbiddenMapsToReconnectRequired() = runBlocking {
        val expiredAdapter = AiPassBridgeAdapter(
            underlyingTransport = FakeAiPassTransport {
                AiPassTransportResult.Failure("Unauthorized", httpStatus = 401, requiresHumanAuth = true)
            },
        )
        val config = AiPassProviderConfig(endpointUrl = "https://gateway.example.com/v1")
        assertEquals(
            AiPassConnectionState.SESSION_EXPIRED,
            expiredAdapter.connect(config, secret = "old").state,
        )

        val challengeAdapter = AiPassBridgeAdapter(
            underlyingTransport = FakeAiPassTransport {
                AiPassTransportResult.Failure("CAPTCHA required", httpStatus = 403, requiresHumanAuth = true)
            },
        )
        assertEquals(
            AiPassConnectionState.RECONNECT_REQUIRED,
            challengeAdapter.connect(config, secret = "token").state,
        )
    }

    @Test
    fun manualWorkOrderModeNeverFakesAutomatedConnection() = runBlocking {
        val adapter = AiPassBridgeAdapter(
            underlyingTransport = FakeAiPassTransport {
                AiPassTransportResult.Success(content = "OK")
            },
        )
        val config = AiPassProviderConfig(sessionMode = AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE)
        val snapshot = adapter.connect(config, secret = "")
        assertEquals(AiPassConnectionState.UNSUPPORTED_CONNECTION, snapshot.state)
        assertFalse(snapshot.isVerifiedConnected)
    }
}
