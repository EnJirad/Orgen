package com.orqen.harness.aipass

import com.orqen.harness.intelligence.UsageDataSource
import com.orqen.harness.model.parseCustomProviderHeaders
import com.orqen.harness.network.LocalNetwork
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

sealed interface AiPassTransportResult {
    data class Success(
        val content: String,
        val inputTokens: Long = 0L,
        val outputTokens: Long = 0L,
        val reasoningTokens: Long = 0L,
        val cacheReadTokens: Long = 0L,
        val cacheWriteTokens: Long = 0L,
        val httpStatus: Int = 200,
        val durationMs: Long = 0L,
        val model: String = "",
        val dataSource: UsageDataSource = UsageDataSource.PROVIDER_REPORTED,
    ) : AiPassTransportResult

    data class Failure(
        val message: String,
        val httpStatus: Int? = null,
        val requiresHumanAuth: Boolean = false,
    ) : AiPassTransportResult
}

/**
 * Authorized transport boundary for AiPASS.
 *
 * Strictly enforces honest connectivity: never assumes an undocumented public endpoint,
 * never bypasses CAPTCHA/OTP/authentication, and never returns fake responses.
 */
interface AiPassTransport {
    suspend fun send(
        config: AiPassProviderConfig,
        secret: String,
        systemPrompt: String,
        userPrompt: String,
    ): AiPassTransportResult

    suspend fun testConnection(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassTransportResult
}

class HttpAiPassTransport : AiPassTransport {

    override suspend fun send(
        config: AiPassProviderConfig,
        secret: String,
        systemPrompt: String,
        userPrompt: String,
    ): AiPassTransportResult {
        val baseUrl = config.endpointUrl.trim().trimEnd('/')
        if (baseUrl.isBlank()) {
            return AiPassTransportResult.Failure(
                message = "AiPASS endpoint URL is not configured. Enter your authorized AiPASS gateway or API URL in Provider Settings → AiPASS.",
            )
        }
        if (secret.isBlank()) {
            return AiPassTransportResult.Failure(
                message = "AiPASS authentication credential is missing. Add your authorized token or API key in Provider Settings → AiPASS.",
                requiresHumanAuth = true,
            )
        }
        if (!LocalNetwork.isPlainHttpAllowed(baseUrl)) {
            return AiPassTransportResult.Failure(
                message = "Plain http:// is only allowed for local network addresses. Use https:// for remote AiPASS endpoints.",
            )
        }
        val extraHeaders = parseCustomProviderHeaders(config.customHeaders)
            ?: return AiPassTransportResult.Failure("Custom headers format is invalid (expected 'Header-Name: value').")

        val endpoint = when (config.wireProtocol) {
            AiPassWireProtocol.OPENAI_CHAT ->
                if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
            AiPassWireProtocol.ANTHROPIC_MESSAGES ->
                if (baseUrl.endsWith("/messages")) baseUrl else "$baseUrl/messages"
        }

        val body = when (config.wireProtocol) {
            AiPassWireProtocol.OPENAI_CHAT -> JSONObject().apply {
                if (config.plannerModel.isNotBlank()) put("model", config.plannerModel)
                put("stream", false)
                put(
                    "messages",
                    JSONArray().apply {
                        if (systemPrompt.isNotBlank()) {
                            put(JSONObject().put("role", "system").put("content", systemPrompt))
                        }
                        put(JSONObject().put("role", "user").put("content", userPrompt))
                    },
                )
            }
            AiPassWireProtocol.ANTHROPIC_MESSAGES -> JSONObject().apply {
                if (config.plannerModel.isNotBlank()) put("model", config.plannerModel)
                put("max_tokens", 4096)
                if (systemPrompt.isNotBlank()) put("system", systemPrompt)
                put(
                    "messages",
                    JSONArray().put(JSONObject().put("role", "user").put("content", userPrompt)),
                )
            }
        }

        val startedAt = System.currentTimeMillis()
        val connection = runCatching { URL(endpoint).openConnection() as HttpURLConnection }.getOrElse { err ->
            return AiPassTransportResult.Failure("Invalid AiPASS endpoint URL: ${err.message}")
        }
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 20_000
            connection.readTimeout = (config.taskTimeoutSeconds * 1_000).coerceIn(30_000, 180_000)
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            when (config.authType) {
                AiPassAuthType.BEARER_TOKEN, AiPassAuthType.SESSION_TOKEN ->
                    connection.setRequestProperty("Authorization", "Bearer ${secret.trim()}")
                AiPassAuthType.API_KEY ->
                    if (config.wireProtocol == AiPassWireProtocol.ANTHROPIC_MESSAGES) {
                        connection.setRequestProperty("x-api-key", secret.trim())
                        connection.setRequestProperty("anthropic-version", "2023-06-01")
                    } else {
                        connection.setRequestProperty("Authorization", "Bearer ${secret.trim()}")
                    }
            }
            extraHeaders.forEach { (k, v) -> connection.setRequestProperty(k, v) }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = connection.responseCode
            val durationMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.use { BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText() }.orEmpty()

            if (code == 401 || code == 403 || looksLikeHtmlChallenge(raw)) {
                return AiPassTransportResult.Failure(
                    message = "AiPASS requires authorized authentication or interactive verification (HTTP $code). Orqen will not bypass login, OTP, or CAPTCHA.",
                    httpStatus = code,
                    requiresHumanAuth = true,
                )
            }
            if (code !in 200..299) {
                val errMsg = extractErrorMessage(raw).ifBlank { "AiPASS request failed with HTTP $code" }
                return AiPassTransportResult.Failure(message = errMsg, httpStatus = code)
            }
            parseSuccess(raw, config.wireProtocol, code, durationMs, config.plannerModel)
        } catch (err: Exception) {
            AiPassTransportResult.Failure("AiPASS connection error: ${err.message ?: err.javaClass.simpleName}")
        } finally {
            connection.disconnect()
        }
    }

    override suspend fun testConnection(
        config: AiPassProviderConfig,
        secret: String,
    ): AiPassTransportResult = send(
        config = config,
        secret = secret,
        systemPrompt = "Reply with OK.",
        userPrompt = "Ping",
    )

    private fun parseSuccess(
        raw: String,
        protocol: AiPassWireProtocol,
        httpStatus: Int,
        durationMs: Long,
        fallbackModel: String,
    ): AiPassTransportResult {
        val json = runCatching { JSONObject(raw) }.getOrNull()
            ?: return AiPassTransportResult.Failure("AiPASS returned non-JSON response (HTTP $httpStatus).", httpStatus)
        val model = json.optString("model").ifBlank { fallbackModel }
        val usage = json.optJSONObject("usage")
        return when (protocol) {
            AiPassWireProtocol.OPENAI_CHAT -> {
                val content = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                val promptTokens = usage?.optLong("prompt_tokens", 0L) ?: 0L
                val completionTokens = usage?.optLong("completion_tokens", 0L) ?: 0L
                val cacheRead = usage?.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens", 0L) ?: 0L
                val reasoning = usage?.optJSONObject("completion_tokens_details")?.optLong("reasoning_tokens", 0L) ?: 0L
                AiPassTransportResult.Success(
                    content = content,
                    inputTokens = (promptTokens - cacheRead).coerceAtLeast(0L),
                    outputTokens = completionTokens,
                    reasoningTokens = reasoning,
                    cacheReadTokens = cacheRead,
                    httpStatus = httpStatus,
                    durationMs = durationMs,
                    model = model,
                    dataSource = if (usage != null) UsageDataSource.PROVIDER_REPORTED else UsageDataSource.LOCAL_ESTIMATE,
                )
            }
            AiPassWireProtocol.ANTHROPIC_MESSAGES -> {
                val contentArr = json.optJSONArray("content")
                val text = buildString {
                    if (contentArr != null) {
                        for (i in 0 until contentArr.length()) {
                            val block = contentArr.optJSONObject(i)
                            if (block?.optString("type") == "text") append(block.optString("text"))
                        }
                    }
                }
                val inputTokens = usage?.optLong("input_tokens", 0L) ?: 0L
                val outputTokens = usage?.optLong("output_tokens", 0L) ?: 0L
                val cacheRead = usage?.optLong("cache_read_input_tokens", 0L) ?: 0L
                val cacheWrite = usage?.optLong("cache_creation_input_tokens", 0L) ?: 0L
                AiPassTransportResult.Success(
                    content = text,
                    inputTokens = inputTokens,
                    outputTokens = outputTokens,
                    cacheReadTokens = cacheRead,
                    cacheWriteTokens = cacheWrite,
                    httpStatus = httpStatus,
                    durationMs = durationMs,
                    model = model,
                    dataSource = if (usage != null) UsageDataSource.PROVIDER_REPORTED else UsageDataSource.LOCAL_ESTIMATE,
                )
            }
        }
    }

    private fun looksLikeHtmlChallenge(raw: String): Boolean {
        val lower = raw.take(600).lowercase()
        return "<html" in lower || "<!doctype html" in lower || "captcha" in lower || "cf-turnstile" in lower
    }

    private fun extractErrorMessage(raw: String): String = runCatching {
        val obj = JSONObject(raw)
        obj.optJSONObject("error")?.optString("message")
            ?: obj.optString("message")
            ?: obj.optString("detail")
    }.getOrNull().orEmpty().trim()
}
