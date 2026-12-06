package com.orqen.harness.runtime

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The Authorization header must survive every shape a user may paste.
 * A doubled `Bearer Bearer` prefix makes remote servers answer
 * `HTTP 400: Authorization ... is badly formatted`, so it is the regression
 * this test class exists to prevent.
 */
class McpAuthNormalizerTest {

    @Test
    fun `raw token becomes a single bearer scheme`() {
        assertEquals("Bearer ghp_abc123", McpAuthNormalizer.normalizeAuthorization("ghp_abc123"))
    }

    @Test
    fun `complete bearer value is left intact`() {
        assertEquals("Bearer ghp_abc123", McpAuthNormalizer.normalizeAuthorization("Bearer ghp_abc123"))
        assertEquals("Bearer ghp_abc123", McpAuthNormalizer.normalizeAuthorization("bearer ghp_abc123"))
    }

    @Test
    fun `repeated bearer prefixes collapse to one`() {
        assertEquals("Bearer ghp_abc123", McpAuthNormalizer.normalizeAuthorization("Bearer Bearer ghp_abc123"))
        assertEquals("Bearer ghp_abc123", McpAuthNormalizer.normalizeAuthorization("Bearer Bearer Bearer ghp_abc123"))
        assertEquals("Bearer ghp_abc123", McpAuthNormalizer.normalizeAuthorization("Bearer: Bearer ghp_abc123"))
    }

    @Test
    fun `basic authentication is never rewritten`() {
        assertEquals("Basic dXNlcjpwYXNz", McpAuthNormalizer.normalizeAuthorization("Basic dXNlcjpwYXNz"))
        assertEquals("Basic dXNlcjpwYXNz", McpAuthNormalizer.normalizeAuthorization("basic dXNlcjpwYXNz"))
    }

    @Test
    fun `custom schemes are preserved`() {
        assertEquals("Token abc123", McpAuthNormalizer.normalizeAuthorization("Token abc123"))
        assertEquals("ApiKey abc123", McpAuthNormalizer.normalizeAuthorization("ApiKey abc123"))
    }

    @Test
    fun `bearer prefix in front of basic is dropped as a mistake`() {
        assertEquals("Basic dXNlcjpwYXNz", McpAuthNormalizer.normalizeAuthorization("Bearer Basic dXNlcjpwYXNz"))
    }

    @Test
    fun `a pasted whole header line keeps only the value`() {
        assertEquals("Bearer ghp_abc", McpAuthNormalizer.normalizeAuthorization("Authorization: Bearer ghp_abc"))
        assertEquals("Bearer ghp_abc", McpAuthNormalizer.normalizeAuthorization("authorization:ghp_abc"))
    }

    @Test
    fun `surrounding quotes are removed`() {
        assertEquals("Bearer ghp_abc", McpAuthNormalizer.normalizeAuthorization("\"Bearer ghp_abc\""))
        assertEquals("Bearer ghp_abc", McpAuthNormalizer.normalizeAuthorization("'ghp_abc'"))
    }

    @Test
    fun `header breaking characters are stripped`() {
        assertEquals("Bearer ghp_abc", McpAuthNormalizer.normalizeAuthorization("Bearer\r\n ghp_abc"))
        assertEquals("Bearer ghp_abc", McpAuthNormalizer.normalizeAuthorization("Bearer   ghp_abc\n"))
    }

    @Test
    fun `blank input yields no header`() {
        assertNull(McpAuthNormalizer.normalizeAuthorization(null))
        assertNull(McpAuthNormalizer.normalizeAuthorization(""))
        assertNull(McpAuthNormalizer.normalizeAuthorization("   "))
        assertNull(McpAuthNormalizer.normalizeAuthorization("Bearer"))
        assertNull(McpAuthNormalizer.normalizeAuthorization("Bearer "))
    }

    @Test
    fun `headers keep exactly one canonical authorization entry`() {
        val headers = JSONObject()
            .put("authorization", "Bearer ghp_abc")
            .put("Authorization", "Bearer Bearer ghp_abc")
            .put("X-Client", "orqen")

        val normalized = McpAuthNormalizer.normalizeHeaders(headers)

        val authorizationKeys = normalized.keys().asSequence().filter { it.equals("Authorization", true) }.toList()
        assertEquals(listOf("Authorization"), authorizationKeys)
        assertEquals("Bearer ghp_abc", normalized.getString("Authorization"))
        assertEquals("orqen", normalized.getString("X-Client"))
    }

    @Test
    fun `basic customization survives header normalization`() {
        val normalized = McpAuthNormalizer.normalizeHeaders(JSONObject().put("Authorization", "Basic dXNlcjpwYXNz"))
        assertEquals("Basic dXNlcjpwYXNz", normalized.getString("Authorization"))
    }

    @Test
    fun `explicit authorization argument replaces an existing header`() {
        val headers = McpAuthNormalizer.buildHeaders(
            rawAuthorization = "Bearer new-token",
            extraHeaders = JSONObject().put("Authorization", "Bearer old-token"),
        )
        assertEquals("Bearer new-token", headers.getString("Authorization"))
    }

    @Test
    fun `blank authorization never removes explicit extra headers`() {
        val headers = McpAuthNormalizer.buildHeaders(
            rawAuthorization = "",
            extraHeaders = JSONObject().put("Authorization", "Bearer kept"),
        )
        assertEquals("Bearer kept", headers.getString("Authorization"))
    }

    @Test
    fun `bearer token extraction only applies to bearer values`() {
        assertEquals("ghp_abc", McpAuthNormalizer.bearerTokenOf("Bearer ghp_abc"))
        assertEquals("ghp_abc", McpAuthNormalizer.bearerTokenOf("ghp_abc"))
        assertNull(McpAuthNormalizer.bearerTokenOf("Basic dXNlcjpwYXNz"))
        assertNull(McpAuthNormalizer.bearerTokenOf(null))
    }

    @Test
    fun `scheme detection distinguishes explicit schemes from raw tokens`() {
        assertTrue(McpAuthNormalizer.hasExplicitScheme("Bearer abc"))
        assertTrue(McpAuthNormalizer.hasExplicitScheme("Basic abc"))
        assertFalse(McpAuthNormalizer.hasExplicitScheme("abc123"))
    }

    @Test
    fun `header validation rejects line breaks and bad names`() {
        runCatching {
            McpAuthNormalizer.validateHeaders(JSONObject().put("X-Test", "line1\nline2"))
        }.onSuccess { fail("Line breaks must be rejected.") }

        runCatching {
            McpAuthNormalizer.validateHeaders(JSONObject().put("Bad Header", "value"))
        }.onSuccess { fail("Invalid header names must be rejected.") }

        McpAuthNormalizer.validateHeaders(JSONObject().put("X-Test", "value"))
    }

    @Test
    fun `secret headers are recognized so they can be masked`() {
        assertTrue(McpAuthNormalizer.isSecretHeader("Authorization"))
        assertTrue(McpAuthNormalizer.isSecretHeader("X-Api-Key"))
        assertFalse(McpAuthNormalizer.isSecretHeader("Content-Type"))
    }

    @Test
    fun `native configs never carry a doubled bearer prefix`() {
        val config = JSONObject()
            .put("type", "http")
            .put("url", "https://api.githubcopilot.com/mcp/")
            .put("headers", JSONObject().put("Authorization", "Bearer Bearer ghp_abc"))

        val native = nativeMcpConfig(com.orqen.harness.model.AgentKind.CLAUDE_CODE, config)

        assertEquals("Bearer ghp_abc", native?.getJSONObject("headers")?.getString("Authorization"))
    }

    @Test
    fun `validation accepts a well formed bearer token`() {
        validateMcpServer(
            ManagedMcpServer(
                name = "github",
                config = JSONObject()
                    .put("type", "http")
                    .put("url", "https://api.githubcopilot.com/mcp/")
                    .put("headers", JSONObject().put("Authorization", "Bearer ghp_abc")),
                agents = setOf(com.orqen.harness.model.AgentKind.CLAUDE_CODE),
            ),
        )
    }

    @Test
    fun `github preset matches the documented remote endpoint`() {
        assertEquals("https://api.githubcopilot.com/mcp/", McpPresets.GITHUB.url)
        assertEquals(McpTransport.HTTP, McpPresets.GITHUB.transport)
    }
}
