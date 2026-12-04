package com.orqen.harness.runtime

import com.orqen.harness.intelligence.OrqenIntelligence
import com.orqen.harness.intelligence.ToolContextOptimizer
import com.orqen.harness.model.ProviderProfile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/** Adds Orqen' saved OpenRouter routing policy to Anthropic Messages requests. */
internal fun applyOpenRouterRouting(source: JSONObject, profile: ProviderProfile): JSONObject {
    val providers = profile.openRouterProviders
    if (providers.isEmpty()) return source
    val routing = JSONObject()
        .put("order", JSONArray(providers))
        .put("allow_fallbacks", profile.openRouterAllowFallbacks)
    return source.put("provider", routing)
}

/** Loopback proxy used because coding-agent CLIs do not expose OpenRouter's provider body field. */
internal class OpenRouterRoutingGateway(
    private val profile: ProviderProfile,
    private val apiKey: String,
) : AutoCloseable {
    private val running = AtomicBoolean(true)
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val url: String = "http://127.0.0.1:${server.localPort}"

    /** Stable conversation scope for the intelligence engine; never leaves the device. */
    private val intelligenceSession: String = UUID.randomUUID().toString()

    fun start(): OpenRouterRoutingGateway = apply {
        Thread({ acceptLoop() }, "orqen-openrouter-routing").apply { isDaemon = true; start() }
    }

    private fun acceptLoop() {
        while (running.get()) {
            runCatching { server.accept() }.getOrNull()?.let { socket ->
                Thread({ socket.use(::handle) }, "orqen-openrouter-request").apply { isDaemon = true; start() }
            }
        }
    }

    private fun handle(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val path = parts.getOrNull(1).orEmpty().substringBefore('?')
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            val split = line.indexOf(':')
            if (split > 0) headers[line.substring(0, split).lowercase()] = line.substring(split + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val output = BufferedOutputStream(socket.getOutputStream())
        if (length !in 0..MAX_REQUEST_BYTES) {
            writeJson(output, 413, errorJson("Request is too large"))
            return
        }
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(body, offset, length - offset)
            if (count < 0) break
            offset += count
        }
        if (path.endsWith("/count_tokens")) {
            writeJson(output, 200, JSONObject().put("input_tokens", body.decodeToString().length / 4 + 1).toString())
            return
        }
        if (method != "POST" || !path.endsWith("/messages")) {
            writeJson(output, 404, errorJson("Unsupported OpenRouter endpoint"))
            return
        }

        runCatching {
            val request = JSONObject(body.decodeToString())
            // Orqen intelligence engine: condense tool results already present in the
            // request. Provider routing, model and every other field stay untouched.
            val optimized = ToolContextOptimizer.optimizeAnthropicRequest(request, intelligenceSession)
            val routedBody = applyOpenRouterRouting(optimized, profile).toString().toByteArray()
            val endpoint = profile.resolvedBaseUrl.trimEnd('/') + path
            val connection = URL(endpoint).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 20_000
                // Must not be tighter than the agent CLI's own request budget, or this gateway
                // aborts an otherwise healthy long-running request on a slow mobile link.
                connection.readTimeout = 600_000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Accept", headers["accept"] ?: "application/json")
                connection.setRequestProperty("Authorization", "Bearer $apiKey")
                connection.setRequestProperty("anthropic-version", headers["anthropic-version"] ?: "2023-06-01")
                headers["anthropic-beta"]?.let { connection.setRequestProperty("anthropic-beta", it) }
                val startedAt = System.currentTimeMillis()
                connection.outputStream.use { it.write(routedBody) }

                val code = connection.responseCode
                val durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val reason = if (code in 200..299) "OK" else "Error"
                val contentType = connection.contentType ?: "application/json"
                output.write(
                    "HTTP/1.1 $code $reason\r\nContent-Type: $contentType\r\nConnection: close\r\n\r\n".toByteArray(),
                )
                if (code in 200..299) OrqenIntelligence.metrics.recordRequest()
                if (code in 200..299 && !contentType.contains("event-stream")) {
                    // A JSON response carries a usage block we can report truthfully.
                    val payload = stream?.use { it.readBytes() } ?: ByteArray(0)
                    recordProviderUsage(payload, code, durationMs)
                    output.write(payload)
                } else {
                    stream?.use { it.copyTo(output, DEFAULT_BUFFER_SIZE) }
                }
                output.flush()
            } finally {
                connection.disconnect()
            }
        }.onFailure { error ->
            writeJson(output, 502, errorJson(error.message ?: "OpenRouter request failed"))
        }
    }

    /** Records only token counts the provider actually reported. */
    private fun recordProviderUsage(payload: ByteArray, httpStatus: Int, durationMs: Long) {
        val root = runCatching { JSONObject(payload.decodeToString()) }.getOrNull() ?: return
        val usage = root.optJSONObject("usage") ?: return
        val inputTokens = usage.optInt("input_tokens")
        val outputTokens = usage.optInt("output_tokens")
        val cacheRead = usage.optLong("cache_read_input_tokens", 0L)
        val cacheWrite = usage.optLong("cache_creation_input_tokens", 0L)
        OrqenIntelligence.metrics.recordProviderUsage(
            inputTokens = inputTokens,
            outputTokens = outputTokens,
        )
        OrqenIntelligence.telemetry.recordApiRequest(
            provider = "OpenRouter",
            model = root.optString("model", ""),
            httpStatus = httpStatus,
            inputTokens = inputTokens.toLong(),
            outputTokens = outputTokens.toLong(),
            cacheReadTokens = cacheRead,
            cacheWriteTokens = cacheWrite,
            durationMs = durationMs,
            dataSource = com.orqen.harness.intelligence.UsageDataSource.GATEWAY_REPORTED,
        )
    }

    private fun writeJson(output: BufferedOutputStream, code: Int, body: String) {
        val bytes = body.toByteArray()
        output.write(
            "HTTP/1.1 $code Error\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(),
        )
        output.write(bytes)
        output.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = ArrayList<Byte>()
        while (bytes.size <= MAX_HEADER_LINE_BYTES) {
            val value = input.read()
            if (value < 0) return if (bytes.isEmpty()) null else bytes.toByteArray().decodeToString()
            if (value == '\n'.code) return bytes.toByteArray().decodeToString().trimEnd('\r')
            bytes += value.toByte()
        }
        return null
    }

    private fun errorJson(message: String): String = JSONObject()
        .put("type", "error")
        .put("error", JSONObject().put("type", "api_error").put("message", message))
        .toString()

    override fun close() {
        running.set(false)
        runCatching { server.close() }
    }

    private companion object {
        const val MAX_REQUEST_BYTES = 16 * 1024 * 1024
        const val MAX_HEADER_LINE_BYTES = 16 * 1024
    }
}
