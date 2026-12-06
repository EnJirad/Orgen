package com.orqen.harness.browser

import android.content.Context
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Built-in loopback-only (`127.0.0.1`) Streamable HTTP MCP Server exposing every
 * Universal AI Browser Tools (`orqen_browser`) to EVERY coding agent inside Orqen:
 * Claude Code, DeepSeek Harness and Antigravity.
 *
 * Security guarantees:
 * - Binds strictly to `127.0.0.1` on an ephemeral OS-assigned port (never public).
 * - Requires a per-process random Bearer token on every request.
 * - Never exposes Android Runtime or local filesystem outside [WorkspacePathHandler].
 */
class BrowserMcpBridgeServer private constructor(
    private val engine: UniversalBrowserEngine,
) {
    private val executor = BrowserToolExecutor(engine)
    private val running = AtomicBoolean(false)
    private val pool = Executors.newCachedThreadPool()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile var port: Int = -1
        private set
    val authToken: String = UUID.randomUUID().toString().replace("-", "")

    val endpointUrl: String
        get() = "http://127.0.0.1:$port/mcp"

    /**
     * True when this process has already started the browser bridge.
     *
     * The agent session uses this to decide whether the browser MCP server is needed at all: it
     * is an optional capability, so it is initialised lazily (on real browser use) instead of on
     * every agent turn.
     */
    fun isRunning(): Boolean = running.get() && port > 0

    fun ensureStarted(): Boolean {
        if (running.get() && port > 0) return true
        return synchronized(this) {
            if (running.get() && port > 0) return@synchronized true
            runCatching {
                val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
                serverSocket = ss
                port = ss.localPort
                running.set(true)
                pool.execute { acceptLoop(ss) }
                true
            }.getOrDefault(false)
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = -1
    }

    fun mcpServerConfigJson(): JSONObject = JSONObject()
        .put("type", "http")
        .put("url", endpointUrl)
        .put("headers", JSONObject().put("Authorization", "Bearer $authToken"))

    private fun acceptLoop(ss: ServerSocket) {
        while (running.get() && !ss.isClosed) {
            val socket = runCatching { ss.accept() }.getOrNull() ?: break
            pool.execute { handleClient(socket) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 30_000
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()
            val headerBytes = ByteArrayOutputStream()
            var prev = 0
            var matched = 0
            while (true) {
                val b = input.read()
                if (b < 0) return
                headerBytes.write(b)
                matched = when {
                    matched == 0 && b == '\r'.code -> 1
                    matched == 1 && b == '\n'.code -> 2
                    matched == 2 && b == '\r'.code -> 3
                    matched == 3 && b == '\n'.code -> 4
                    else -> if (b == '\r'.code) 1 else 0
                }
                if (matched == 4 || headerBytes.size() > 16_384) break
                prev = b
            }
            val headerText = headerBytes.toString("UTF-8")
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val headers = lines.drop(1).mapNotNull { line ->
                val idx = line.indexOf(':')
                if (idx > 0) line.substring(0, idx).trim().lowercase() to line.substring(idx + 1).trim() else null
            }.toMap()

            if (headers["authorization"] != "Bearer $authToken") {
                writeHttpResponse(output, 401, """{"error":"Unauthorized"}""")
                return
            }
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 1_000_000) ?: 0
            val bodyBuf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBuf, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            val bodyStr = String(bodyBuf, 0, read, Charsets.UTF_8)
            if (requestLine.startsWith("GET ")) {
                writeHttpResponse(output, 200, """{"status":"ok","server":"orqen_browser"}""")
                return
            }
            val responseJson = handleJsonRpc(bodyStr)
            writeHttpResponse(output, 200, responseJson)
        }
    }

    internal fun handleJsonRpc(rawBody: String): String {
        val req = runCatching { JSONObject(rawBody) }.getOrNull()
            ?: return jsonRpcError(null, -32700, "Parse error")
        val id = req.opt("id")
        val method = req.optString("method")
        val params = req.optJSONObject("params") ?: JSONObject()

        return when (method) {
            "initialize" -> jsonRpcResult(
                id,
                JSONObject()
                    .put("protocolVersion", "2025-03-26")
                    .put("capabilities", JSONObject().put("tools", JSONObject()))
                    .put("serverInfo", JSONObject().put("name", SERVER_NAME).put("version", "1.0.0")),
            )
            "notifications/initialized", "ping" -> jsonRpcResult(id, JSONObject())
            "tools/list" -> jsonRpcResult(
                id,
                JSONObject().put("tools", BrowserToolRegistry.mcpToolsJsonArray()),
            )
            "tools/call" -> {
                val name = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                val res = runBlocking { executeBounded(name, args) }
                jsonRpcResult(
                    id,
                    JSONObject()
                        .put("isError", !res.ok)
                        .put(
                            "content",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "text")
                                    .put("text", res.output),
                            ),
                        ),
                )
            }
            else -> jsonRpcError(id, -32601, "Method not found: $method")
        }
    }

    /**
     * Runs one tool under its own time budget.
     *
     * A `WebView` that never finishes loading has no way to report that; without this bound the
     * bridge awaited it for ever and the agent's tool call never returned, which is exactly the
     * frozen run this guards against. Timing out turns a silent hang into an ordinary tool error
     * the agent can read and act on. The executor's own `finally` still runs, so the agent
     * activity indicator is cleared even when the call is abandoned.
     */
    private suspend fun executeBounded(name: String, args: JSONObject): BrowserToolCallResult {
        val budget = BrowserToolTimeout.budgetMillisFor(name)
        return withTimeoutOrNull(budget) { executor.execute(name, args) }
            ?: BrowserToolCallResult(ok = false, output = BrowserToolTimeout.timeoutMessage(name, budget))
    }

    private fun jsonRpcResult(id: Any?, result: JSONObject): String =
        JSONObject()
            .put("jsonrpc", "2.0")
            .apply { if (id != null) put("id", id) }
            .put("result", result)
            .toString()

    private fun jsonRpcError(id: Any?, code: Int, message: String): String =
        JSONObject()
            .put("jsonrpc", "2.0")
            .apply { if (id != null) put("id", id) }
            .put("error", JSONObject().put("code", code).put("message", message))
            .toString()

    private fun writeHttpResponse(output: OutputStream, status: Int, jsonBody: String) {
        val bytes = jsonBody.toByteArray(Charsets.UTF_8)
        val statusText = if (status == 200) "OK" else "Unauthorized"
        val head = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    companion object {
        const val SERVER_NAME = "orqen_browser"

        @Volatile
        private var instance: BrowserMcpBridgeServer? = null

        fun getInstance(context: Context): BrowserMcpBridgeServer =
            instance ?: synchronized(this) {
                instance ?: BrowserMcpBridgeServer(UniversalBrowserEngine.getInstance(context)).also { instance = it }
            }
    }
}
