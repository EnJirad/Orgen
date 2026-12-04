package com.enjirad.orqen.runtime

import com.enjirad.orqen.model.ProviderKind
import com.enjirad.orqen.model.ProviderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeLaunchConfigBuilderTest {
    @Test
    fun claudeCustomGatewayReceivesNormalizedHeaders() {
        val profile = ProviderProfile(
            ProviderKind.CUSTOM,
            "https://gateway.example",
            "claude-model",
            customHeaders = "X-Tenant:  example \r\nAuthorization: Bearer test:token",
        )

        val config = RuntimeLaunchConfigBuilder.build(profile)
        assertEquals(
            "X-Tenant: example\nAuthorization: Bearer test:token",
            config.environment["ANTHROPIC_CUSTOM_HEADERS"],
        )
        assertNull(RuntimeLaunchConfigBuilder.build(profile.copy(kind = ProviderKind.ANTHROPIC))
            .environment["ANTHROPIC_CUSTOM_HEADERS"])
    }

    @Test
    fun malformedAndDuplicateCustomHeadersAreRejected() {
        assertNull(com.enjirad.orqen.model.parseCustomProviderHeaders("X-Tenant example"))
        assertNull(com.enjirad.orqen.model.parseCustomProviderHeaders("X-Tenant: one\nx-tenant: two"))
        assertNull(com.enjirad.orqen.model.parseCustomProviderHeaders("X-Tenant: one\u0000two"))
    }

    @Test
    fun gatewayProfileUsesCustomBaseUrlAndModel() {
        val config = RuntimeLaunchConfigBuilder.build(
            ProviderProfile(ProviderKind.LLM_ROUTER, "https://gateway.example/", "model-a", true),
        )

        assertEquals("https://gateway.example", config.environment["ANTHROPIC_BASE_URL"])
        assertEquals("model-a", config.environment["ANTHROPIC_MODEL"])
        assertEquals("1", config.environment["DISABLE_AUTOUPDATER"])
        assertFalse(config.arguments.contains("--dangerously-skip-permissions"))
    }

    @Test
    fun kimiUsesItsAnthropicCompatibleEndpointDirectly() {
        val config = RuntimeLaunchConfigBuilder.build(ProviderProfile(ProviderKind.KIMI))

        assertEquals("https://api.moonshot.ai/anthropic", config.environment["ANTHROPIC_BASE_URL"])
        assertEquals("kimi-k2.6", config.environment["ANTHROPIC_MODEL"])
    }

    @Test
    fun configuresEveryClaudeModelRoleAndInMemoryAuth() {
        val config = RuntimeLaunchConfigBuilder.build(
            ProviderProfile(ProviderKind.CUSTOM, "https://example.test/anthropic", "custom-model", true),
            authToken = "temporary-secret",
        )

        assertEquals("custom-model", config.environment["ANTHROPIC_DEFAULT_OPUS_MODEL"])
        assertEquals("custom-model", config.environment["ANTHROPIC_DEFAULT_SONNET_MODEL"])
        assertEquals("custom-model", config.environment["ANTHROPIC_DEFAULT_HAIKU_MODEL"])
        assertEquals("custom-model", config.environment["CLAUDE_CODE_SUBAGENT_MODEL"])
        assertEquals("1", config.environment["CLAUDE_CODE_ENABLE_GATEWAY_MODEL_DISCOVERY"])
        assertEquals("temporary-secret", config.environment["ANTHROPIC_AUTH_TOKEN"])
        assertEquals("temporary-secret", config.environment["ANTHROPIC_API_KEY"])
    }

    @Test
    fun openRouterMatchesVerifiedClaudeCodeEnvironment() {
        val config = RuntimeLaunchConfigBuilder.build(
            ProviderProfile(ProviderKind.LLM_ROUTER, "https://openrouter.ai/api/", "stealth/ox-alpha", true),
            authToken = "temporary-openrouter-secret",
        )

        assertEquals("https://openrouter.ai/api", config.environment["ANTHROPIC_BASE_URL"])
        assertEquals("temporary-openrouter-secret", config.environment["ANTHROPIC_AUTH_TOKEN"])
        assertEquals("temporary-openrouter-secret", config.environment["OPENROUTER_API_KEY"])
        assertEquals("", config.environment["ANTHROPIC_API_KEY"])
    }

    @Test
    fun openRouterCanUseLocalRoutingGateway() {
        val config = RuntimeLaunchConfigBuilder.build(
            ProviderProfile(ProviderKind.LLM_ROUTER),
            authToken = "temporary-openrouter-secret",
            localGatewayUrl = "http://127.0.0.1:23456",
        )

        assertEquals("http://127.0.0.1:23456", config.environment["ANTHROPIC_BASE_URL"])
    }

    @Test
    fun claudeSubscriptionUsesOAuthTokenWithoutApiKeyFallback() {
        val config = RuntimeLaunchConfigBuilder.build(
            ProviderProfile(ProviderKind.CLAUDE),
            authToken = "subscription-token",
        )

        assertEquals("subscription-token", config.environment["CLAUDE_CODE_OAUTH_TOKEN"])
        assertEquals("", config.environment["ANTHROPIC_API_KEY"])
        assertEquals("", config.environment["ANTHROPIC_AUTH_TOKEN"])
        assertNull(config.environment["ANTHROPIC_BASE_URL"])
    }

    @Test(expected = IllegalArgumentException::class)
    fun claudeSubscriptionRequiresToken() {
        RuntimeLaunchConfigBuilder.build(ProviderProfile(ProviderKind.CLAUDE))
    }

    @Test
    fun nvidiaNimUsesOpenAiCompatibilityGateway() {
        val profile = ProviderProfile(ProviderKind.NVIDIA_NIM)
        val config = RuntimeLaunchConfigBuilder.build(
            profile,
            authToken = "nvapi-secret",
            localGatewayUrl = "http://127.0.0.1:12345",
        )

        assertEquals("http://127.0.0.1:12345", config.environment["ANTHROPIC_BASE_URL"])
        assertEquals("claude-sonnet-4-6", config.environment["ANTHROPIC_MODEL"])
    }

    @Test
    fun openCodeGoUsesFixedAnthropicBaseWithoutLocalGateway() {
        val config = RuntimeLaunchConfigBuilder.build(
            ProviderProfile(ProviderKind.OPENCODE_GO, baseUrl = "https://evil.example/"),
            authToken = "oc_sk_secret",
        )

        assertEquals("https://opencode.ai/inference/go/anthropic", config.environment["ANTHROPIC_BASE_URL"])
        assertEquals("deepseek-v4.1-flash", config.environment["ANTHROPIC_MODEL"])
        assertEquals("oc_sk_secret", config.environment["ANTHROPIC_AUTH_TOKEN"])
    }

    @Test
    fun longRunningRequestsGetAGenerousExplicitTimeout() {
        // Claude Code gives up on a provider request when its own API deadline expires and
        // reports "Request timed out." That default assumes a fast desktop link, so a phone
        // running a long agent turn tripped it. Every launch sets a long explicit budget.
        val config = RuntimeLaunchConfigBuilder.build(
            ProviderProfile(ProviderKind.CUSTOM, "https://example.test/anthropic", "custom-model", true),
        )

        assertEquals("600000", config.environment["API_TIMEOUT_MS"])
    }

    @Test
    fun agentTurnCapAllowsMultiFileTasksToFinish() {
        // A cap of 25 turns ended ordinary multi-file tasks partway through, which users saw as
        // the agent stopping by itself. The bound must stay, but high enough to finish real work.
        assertTrue(ClaudeRuntimeBridge.CLAUDE_MAX_TURNS >= 100)
    }
}
