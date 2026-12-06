package com.orqen.harness.aipass

import com.orqen.harness.model.ProviderKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPassModelDiscoveryTest {

    @Test
    fun parsesOpenAiStyleCatalog() {
        val body = """{"object":"list","data":[{"id":"aipass-gpt","display_name":"AiPASS GPT"},{"id":"aipass-claude"}]}"""
        val models = AiPassModelCatalogParser.parse(body)
        assertEquals(2, models.size)
        assertEquals("aipass-gpt", models[0].id)
        assertEquals("AiPASS GPT", models[0].displayName)
        assertEquals("aipass-claude", models[1].id)
        assertEquals("aipass-claude", models[1].displayName)
    }

    @Test
    fun parsesAnthropicStyleCatalogWithDisplayNames() {
        val body = """{"data":[{"id":"claude-3-5-sonnet","display_name":"Claude 3.5 Sonnet","type":"model"}]}"""
        val models = AiPassModelCatalogParser.parse(body)
        assertEquals(1, models.size)
        assertEquals("Claude 3.5 Sonnet", models[0].displayName)
    }

    @Test
    fun parsesBareArrayAndStringEntries() {
        val models = AiPassModelCatalogParser.parse("""["model-a","model-b"]""")
        assertEquals(listOf("model-a", "model-b"), models.map { it.id })
    }

    @Test
    fun duplicatesAndBlankIdsAreDropped() {
        val body = """{"data":[{"id":"dup"},{"id":"DUP"},{"id":""},{"name":"named"}]}"""
        val models = AiPassModelCatalogParser.parse(body)
        assertEquals(listOf("dup", "named"), models.map { it.id })
    }

    @Test
    fun unparseableBodyYieldsNoModels() {
        assertTrue(AiPassModelCatalogParser.parse("<html>login</html>").isEmpty())
        assertTrue(AiPassModelCatalogParser.parse("").isEmpty())
    }

    @Test
    fun modelsUrlIsDerivedFromChatEndpoint() {
        assertEquals(
            "https://gateway.example.com/v1/models",
            AiPassModelDiscoveryUrls.modelsUrl("https://gateway.example.com/v1/chat/completions"),
        )
        assertEquals(
            "https://gateway.example.com/v1/models",
            AiPassModelDiscoveryUrls.modelsUrl("https://gateway.example.com/v1/"),
        )
        assertEquals(
            "https://gateway.example.com/v1/models",
            AiPassModelDiscoveryUrls.modelsUrl("https://gateway.example.com/v1/models"),
        )
        assertEquals(
            "https://gateway.example.com/models",
            AiPassModelDiscoveryUrls.modelsUrl("https://gateway.example.com"),
        )
    }

    @Test
    fun authHeadersFollowConfiguredAuthType() {
        val bearer = AiPassModelDiscoveryUrls.headers(
            AiPassProviderConfig(authType = AiPassAuthType.SESSION_TOKEN),
            "secret-token",
        )
        assertEquals("Bearer secret-token", bearer["Authorization"])

        val anthropicKey = AiPassModelDiscoveryUrls.headers(
            AiPassProviderConfig(authType = AiPassAuthType.API_KEY, wireProtocol = AiPassWireProtocol.ANTHROPIC_MESSAGES),
            "anthropic-key",
        )
        assertEquals("anthropic-key", anthropicKey["x-api-key"])
        assertEquals("2023-06-01", anthropicKey["anthropic-version"])
        assertFalse(anthropicKey.containsKey("Authorization"))
    }

    @Test
    fun gatewayCatalogIsReturnedVerbatim() = runBlocking {
        val discovery = NativeAiPassModelDiscovery(
            fetcher = { request ->
                assertEquals("https://gateway.example.com/v1/models", request.url)
                AiPassFetchResult(
                    httpStatus = 200,
                    body = """{"data":[{"id":"aipass-1","display_name":"AiPASS One"}]}""",
                )
            },
            webModels = { emptyList() },
            isWebSessionAttached = { false },
        )
        val catalog = discovery.discover(
            AiPassProviderConfig(
                endpointUrl = "https://gateway.example.com/v1",
                plannerModel = "aipass-1",
            ),
            secret = "token",
        )
        assertTrue(catalog.isVerified)
        assertEquals(AiPassModelSource.GATEWAY_CATALOG, catalog.source)
        assertEquals(listOf("aipass-1"), catalog.models.map { it.id })
    }

    @Test
    fun unsupportedCatalogIsReportedHonestly() = runBlocking {
        val discovery = NativeAiPassModelDiscovery(
            fetcher = { AiPassFetchResult(httpStatus = 404, body = "not found") },
            webModels = { emptyList() },
            isWebSessionAttached = { false },
        )
        val catalog = discovery.discover(
            AiPassProviderConfig(endpointUrl = "https://gateway.example.com/v1"),
            secret = "token",
        )
        assertTrue(catalog.isEmpty)
        assertNotNull(catalog.errorMessage)
        assertTrue(catalog.errorMessage!!.contains("404"))
    }

    @Test
    fun webSessionCatalogIsUsedWhenGatewayIsNotConfigured() = runBlocking {
        val discovery = NativeAiPassModelDiscovery(
            fetcher = { error("gateway must not be called without an endpoint") },
            webModels = { listOf("AiPASS Pro", "AiPASS Fast") },
            isWebSessionAttached = { true },
        )
        val catalog = discovery.discover(AiPassProviderConfig(endpointUrl = ""), secret = "")
        assertTrue(catalog.isVerified)
        assertEquals(AiPassModelSource.WEB_SESSION, catalog.source)
        assertEquals(listOf("AiPASS Pro", "AiPASS Fast"), catalog.models.map { it.displayName })
    }

    @Test
    fun missingCredentialDoesNotSendARequest() = runBlocking {
        var fetched = false
        val discovery = NativeAiPassModelDiscovery(
            fetcher = {
                fetched = true
                AiPassFetchResult(200, "{}")
            },
            webModels = { emptyList() },
            isWebSessionAttached = { false },
        )
        val catalog = discovery.discover(
            AiPassProviderConfig(endpointUrl = "https://gateway.example.com/v1"),
            secret = "",
        )
        assertFalse(fetched)
        assertTrue(catalog.isEmpty)
        assertNotNull(catalog.errorMessage)
    }

    @Test
    fun directWebPortalUrlIsNotScrapedForModels() = runBlocking {
        var fetched = false
        val discovery = NativeAiPassModelDiscovery(
            fetcher = {
                fetched = true
                AiPassFetchResult(200, "{\"data\":[{\"id\":\"x\"}]}")
            },
            webModels = { emptyList() },
            isWebSessionAttached = { false },
        )
        val catalog = discovery.discover(
            AiPassProviderConfig(endpointUrl = "https://de.aipass.net/chat"),
            secret = "cookie",
        )
        assertFalse(fetched)
        assertTrue(catalog.isEmpty)
        assertEquals(AiPassBridgeAdapter.UNSUPPORTED_PORTAL_REASON, catalog.errorMessage)
    }

    @Test
    fun providerDefaultsAreUntouchedByAiPassDiscovery() {
        assertEquals(ProviderKind.DEEPSEEK, AiPassProviderConfig.DEFAULT.executorProviderKind)
        assertEquals(AiPassExecutionMode.PLANNER_EXECUTOR, AiPassProviderConfig.DEFAULT.executionMode)
    }
}
