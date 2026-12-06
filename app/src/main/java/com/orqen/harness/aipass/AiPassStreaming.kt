package com.orqen.harness.aipass

import org.json.JSONObject

/** Token counters reported inside a streaming response. */
data class AiPassStreamUsage(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
) {
    /** Anthropic splits input/output across events; take the highest reported value per field. */
    fun merge(other: AiPassStreamUsage): AiPassStreamUsage = AiPassStreamUsage(
        inputTokens = maxOf(inputTokens, other.inputTokens),
        outputTokens = maxOf(outputTokens, other.outputTokens),
        reasoningTokens = maxOf(reasoningTokens, other.reasoningTokens),
        cacheReadTokens = maxOf(cacheReadTokens, other.cacheReadTokens),
        cacheWriteTokens = maxOf(cacheWriteTokens, other.cacheWriteTokens),
    )

    val isEmpty: Boolean
        get() = inputTokens == 0L && outputTokens == 0L && reasoningTokens == 0L &&
            cacheReadTokens == 0L && cacheWriteTokens == 0L
}

/** One parsed Server-Sent-Event line from an AiPASS-compatible stream. */
sealed interface AiPassSseEvent {
    data class Delta(val text: String) : AiPassSseEvent
    data class Usage(val usage: AiPassStreamUsage, val model: String = "") : AiPassSseEvent
    data class Done(val stopReason: String? = null) : AiPassSseEvent
    data class Error(val message: String) : AiPassSseEvent
    data object Ignore : AiPassSseEvent
}

/**
 * Parses OpenAI-style and Anthropic-style SSE payloads.
 *
 * Only what the provider actually sent is reported: an unknown or malformed line is [Ignore]
 * (or [AiPassSseEvent.Error] when the provider sent an error object), never a fabricated delta.
 */
object AiPassSseParser {

    private const val DONE_SENTINEL = "[DONE]"

    fun parseLine(line: String, protocol: AiPassWireProtocol): AiPassSseEvent {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith(":") || trimmed.startsWith("event:")) {
            return AiPassSseEvent.Ignore
        }
        if (!trimmed.startsWith("data:")) return AiPassSseEvent.Ignore
        val payload = trimmed.removePrefix("data:").trim()
        if (payload.isEmpty()) return AiPassSseEvent.Ignore
        if (payload == DONE_SENTINEL) return AiPassSseEvent.Done(null)

        val json = runCatching { JSONObject(payload) }.getOrNull()
            ?: return AiPassSseEvent.Ignore

        if (json.optJSONObject("error") != null || json.optString("type") == "error") {
            val message = json.optJSONObject("error")?.optString("message")
                ?.takeIf(String::isNotBlank)
                ?: json.optString("message").takeIf(String::isNotBlank)
                ?: "AiPASS stream reported an error."
            return AiPassSseEvent.Error(message)
        }

        return when (protocol) {
            AiPassWireProtocol.OPENAI_CHAT -> parseOpenAiChunk(json)
            AiPassWireProtocol.ANTHROPIC_MESSAGES -> parseAnthropicEvent(json)
        }
    }

    private fun parseOpenAiChunk(json: JSONObject): AiPassSseEvent {
        val model = json.optString("model")
        json.optJSONObject("usage")?.let { usage ->
            return AiPassSseEvent.Usage(openAiUsage(usage), model)
        }
        val choice = json.optJSONArray("choices")?.optJSONObject(0)
        if (choice != null) {
            val finish = choice.optString("finish_reason")
            if (finish.isNotBlank() && finish != "null") {
                val delta = choice.optJSONObject("delta")?.optString("content").orEmpty()
                return if (delta.isBlank()) {
                    AiPassSseEvent.Done(finish)
                } else {
                    AiPassSseEvent.Delta(delta)
                }
            }
            val delta = choice.optJSONObject("delta")?.optString("content").orEmpty()
            if (delta.isNotEmpty()) return AiPassSseEvent.Delta(delta)
            // Some gateways stream the full message instead of a delta.
            val message = choice.optJSONObject("message")?.optString("content").orEmpty()
            if (message.isNotEmpty()) return AiPassSseEvent.Delta(message)
        }
        return AiPassSseEvent.Ignore
    }

    private fun parseAnthropicEvent(json: JSONObject): AiPassSseEvent {
        return when (json.optString("type")) {
            "content_block_delta" -> {
                val text = json.optJSONObject("delta")?.optString("text").orEmpty()
                if (text.isEmpty()) AiPassSseEvent.Ignore else AiPassSseEvent.Delta(text)
            }
            "message_start" -> {
                val usage = json.optJSONObject("message")?.optJSONObject("usage")
                val model = json.optJSONObject("message")?.optString("model").orEmpty()
                if (usage == null) AiPassSseEvent.Ignore else AiPassSseEvent.Usage(anthropicUsage(usage), model)
            }
            "message_delta" -> {
                val usage = json.optJSONObject("usage")
                val stop = json.optJSONObject("delta")?.optString("stop_reason").orEmpty()
                if (usage != null && usage.length() > 0) {
                    AiPassSseEvent.Usage(anthropicUsage(usage), "")
                } else if (stop.isNotBlank()) {
                    AiPassSseEvent.Done(stop)
                } else {
                    AiPassSseEvent.Ignore
                }
            }
            "message_stop" -> AiPassSseEvent.Done("message_stop")
            else -> AiPassSseEvent.Ignore
        }
    }

    private fun openAiUsage(usage: JSONObject): AiPassStreamUsage {
        val cacheRead = usage.optJSONObject("prompt_tokens_details")?.optLong("cached_tokens", 0L) ?: 0L
        val reasoning = usage.optJSONObject("completion_tokens_details")?.optLong("reasoning_tokens", 0L) ?: 0L
        val prompt = usage.optLong("prompt_tokens", 0L)
        return AiPassStreamUsage(
            inputTokens = (prompt - cacheRead).coerceAtLeast(0L),
            outputTokens = usage.optLong("completion_tokens", 0L),
            reasoningTokens = reasoning,
            cacheReadTokens = cacheRead,
        )
    }

    private fun anthropicUsage(usage: JSONObject): AiPassStreamUsage = AiPassStreamUsage(
        inputTokens = usage.optLong("input_tokens", 0L),
        outputTokens = usage.optLong("output_tokens", 0L),
        cacheReadTokens = usage.optLong("cache_read_input_tokens", 0L),
        cacheWriteTokens = usage.optLong("cache_creation_input_tokens", 0L),
    )
}
