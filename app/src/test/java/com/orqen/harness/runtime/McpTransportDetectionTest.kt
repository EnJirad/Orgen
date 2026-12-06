package com.orqen.harness.runtime

import com.orqen.harness.model.AgentKind
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Transport detection decides which protocol the probe tries first. A wrong
 * answer here is what makes an otherwise healthy server look broken.
 */
class McpTransportDetectionTest {

    private fun server(
        config: JSONObject,
        name: String = "github",
        agents: Set<AgentKind> = setOf(AgentKind.CLAUDE_CODE),
    ) = ManagedMcpServer(name = name, config = config, agents = agents)

    @Test
    fun `explicit streamable http is detected`() {
        assertEquals(
            McpTransport.HTTP,
            mcpTransport(JSONObject().put("type", "http").put("url", "https://api.githubcopilot.com/mcp/")),
        )
        assertEquals(
            McpTransport.HTTP,
            mcpTransport(JSONObject().put("type", "streamable-http").put("url", "https://example.com/mcp")),
        )
    }

    @Test
    fun `legacy sse is only chosen when asked for`() {
        assertEquals(
            McpTransport.SSE,
            mcpTransport(JSONObject().put("type", "sse").put("url", "https://example.com/sse")),
        )
    }

    @Test
    fun `auto is used for a plain endpoint`() {
        assertEquals(
            McpTransport.AUTO,
            mcpTransport(JSONObject().put("url", "https://example.com/mcp")),
        )
        assertEquals(
            McpTransport.AUTO,
            mcpTransport(JSONObject().put("type", "auto").put("url", "https://example.com/mcp")),
        )
    }

    @Test
    fun `stdio wins when only a command is present`() {
        assertEquals(
            McpTransport.STDIO,
            mcpTransport(JSONObject().put("command", "npx").put("args", org.json.JSONArray().put("-y").put("srv"))),
        )
        assertEquals(
            McpTransport.STDIO,
            mcpTransport(JSONObject().put("type", "stdio").put("command", "node")),
        )
    }

    @Test
    fun `mismatched combinations are rejected instead of guessed`() {
        // An endpoint plus a command cannot be both a server and a local process.
        assertNull(mcpTransport(JSONObject().put("type", "http").put("url", "https://x.dev/mcp").put("command", "npx")))
        // stdio without a command has nothing to start.
        assertNull(mcpTransport(JSONObject().put("type", "stdio")))
        // An unknown transport is not silently treated as something else.
        assertNull(mcpTransport(JSONObject().put("type", "websocket").put("url", "https://x.dev/mcp")))
    }

    @Test
    fun `a valid https endpoint passes validation`() {
        validateMcpServer(
            server(JSONObject().put("type", "http").put("url", "https://api.githubcopilot.com/mcp/")),
        )
    }

    @Test
    fun `plain http is only allowed for loopback`() {
        validateMcpServer(
            server(JSONObject().put("url", "http://127.0.0.1:8080/mcp"), name = "local"),
        )
        assertThrows(IllegalArgumentException::class.java) {
            validateMcpServer(server(JSONObject().put("url", "http://example.com/mcp")))
        }
    }

    @Test
    fun `credentials in the url are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            validateMcpServer(server(JSONObject().put("url", "https://user:pass@example.com/mcp")))
        }
    }

    @Test
    fun `header values with line breaks are rejected`() {
        val headers = JSONObject().put("Authorization", "Bearer abc\r\nX-Injected: 1")
        assertThrows(IllegalArgumentException::class.java) {
            validateMcpServer(
                server(JSONObject().put("url", "https://example.com/mcp").put("headers", headers)),
            )
        }
    }

    @Test
    fun `a doubled bearer never reaches the wire`() {
        val config = JSONObject()
            .put("type", "http")
            .put("url", "https://api.githubcopilot.com/mcp/")
            .put("headers", JSONObject().put("Authorization", "Bearer Bearer ghp_abc"))
        validateMcpServer(server(config))
        val sent = mcpRequestHeaders(config)
        assertEquals("Bearer ghp_abc", sent.getString("Authorization"))
        assertEquals(1, sent.length())
    }

    @Test
    fun `imported json keeps the endpoint and drops disabled servers`() {
        val json = """
            {"mcpServers":{
              "github":{"type":"http","url":"https://api.githubcopilot.com/mcp/"},
              "off":{"command":"npx","args":["-y","srv"],"disabled":true}
            }}
        """.trimIndent()
        val imported = importMcpServers(json, setOf(AgentKind.CLAUDE_CODE))
        assertTrue(imported.any { it.name == "github" && it.config.optString("url").isNotBlank() })
        assertTrue(imported.none { it.name == "off" && it.enabled })
    }
}
