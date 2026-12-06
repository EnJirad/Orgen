package com.orqen.harness.runtime

/**
 * Well-known MCP endpoints, so connecting to a common service does not require
 * remembering its URL or guessing the transport.
 *
 * GitHub's remote MCP server accepts `Authorization: Bearer <personal access token>`
 * and speaks Streamable HTTP at this endpoint.
 */
internal object McpPresets {

    data class Preset(
        val name: String,
        val url: String,
        val transport: McpTransport,
        val documentationUrl: String,
    )

    val GITHUB = Preset(
        name = "github",
        url = "https://api.githubcopilot.com/mcp/",
        transport = McpTransport.HTTP,
        documentationUrl = "https://github.com/github/github-mcp-server",
    )

    val ALL = listOf(GITHUB)
}
