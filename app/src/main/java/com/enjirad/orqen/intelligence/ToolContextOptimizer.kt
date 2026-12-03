package com.enjirad.orqen.intelligence

import org.json.JSONArray
import org.json.JSONObject

/**
 * Applies the intelligence engine to the tool results of a live provider request.
 *
 * Coding-agent CLIs assemble their own conversation history inside the PRoot
 * guest and send it to a provider in Anthropic Messages format. Orqen cannot see
 * individual tool executions, but every request passes through Orqen's loopback
 * gateway, and that body contains every `tool_result` block the model is about to
 * read. This class walks that body and rewrites the tool result text before the
 * request leaves the device.
 *
 * Design constraints that motivated the implementation:
 *  - only `tool_result` content is touched; system prompts, user/assistant text,
 *    tool schemas, model, temperature and every other field pass through
 *    untouched, so model routing and prompt structure are unchanged;
 *  - the tool name and arguments are recovered from the matching `tool_use` block
 *    so command-aware processors can be selected;
 *  - any block that is not plain text (images, documents) is left exactly as it
 *    was, because rewriting it could lose information;
 *  - the rewrite is deterministic for a given input, which keeps the request
 *    prefix stable so provider prompt caching still hits;
 *  - failures degrade to the original text, never to an error.
 */
object ToolContextOptimizer {

    /**
     * Rewrites tool results in [body] and returns the same [JSONObject] instance.
     *
     * @param sessionKey stable identifier for the conversation. It scopes the
     *   deduplication cache so parallel sessions cannot observe each other.
     */
    fun optimizeAnthropicRequest(
        body: JSONObject,
        sessionKey: String,
        role: AgentRole = AgentRole.DEVELOPER,
        engine: OrqenIntelligenceEngine = OrqenIntelligence.engine,
    ): JSONObject {
        if (!OrqenIntelligence.config.enabled) return body
        return runCatching {
            val messages = body.optJSONArray("messages") ?: return body
            val toolUses = collectToolUses(messages)
            val context = TaskContext(role = role, sessionKey = sessionKey)
            for (index in 0 until messages.length()) {
                val message = messages.optJSONObject(index) ?: continue
                val content = message.opt("content") as? JSONArray ?: continue
                for (partIndex in 0 until content.length()) {
                    val part = content.optJSONObject(partIndex) ?: continue
                    if (part.optString("type") != "tool_result") continue
                    optimizeToolResult(part, toolUses, context, engine)
                }
            }
            body
        }.getOrDefault(body)
    }

    /** OpenAI chat format: tool results arrive as `role: "tool"` messages. */
    fun optimizeOpenAiRequest(
        body: JSONObject,
        sessionKey: String,
        role: AgentRole = AgentRole.DEVELOPER,
        engine: OrqenIntelligenceEngine = OrqenIntelligence.engine,
    ): JSONObject {
        if (!OrqenIntelligence.config.enabled) return body
        return runCatching {
            val messages = body.optJSONArray("messages") ?: return body
            val callNames = collectOpenAiToolCalls(messages)
            val context = TaskContext(role = role, sessionKey = sessionKey)
            for (index in 0 until messages.length()) {
                val message = messages.optJSONObject(index) ?: continue
                if (message.optString("role") != "tool") continue
                val text = message.opt("content") as? String ?: continue
                if (text.isBlank()) continue
                val callId = message.optString("tool_call_id")
                val (name, arguments) = callNames[callId] ?: ("" to "")
                val result = engine.optimize(
                    toolName = name,
                    toolInputJson = arguments.takeIf { it.isNotBlank() },
                    output = text,
                    context = context,
                    toolCallId = callId,
                )
                if (result.changed && !result.fallback) message.put("content", result.text)
            }
            body
        }.getOrDefault(body)
    }

    private fun optimizeToolResult(
        part: JSONObject,
        toolUses: Map<String, ToolUse>,
        context: TaskContext,
        engine: OrqenIntelligenceEngine,
    ) {
        val callId = part.optString("tool_use_id")
        val raw = part.opt("content")
        // Structured content may carry images or documents; only plain text is safe to rewrite.
        val text: String
        val rebuild: (String) -> Any
        when (raw) {
            is String -> {
                text = raw
                rebuild = { optimized -> optimized }
            }
            is JSONArray -> {
                if (hasNonTextBlock(raw)) return
                text = joinTextBlocks(raw)
                rebuild = { optimized ->
                    JSONArray().put(JSONObject().put("type", "text").put("text", optimized))
                }
            }
            else -> return
        }
        if (text.isBlank()) return
        val use = toolUses[callId]
        val result = engine.optimize(
            toolName = use?.name.orEmpty(),
            toolInputJson = use?.arguments,
            output = text,
            context = context,
            toolCallId = callId,
        )
        if (result.changed && !result.fallback) part.put("content", rebuild(result.text))
    }

    private data class ToolUse(val name: String, val arguments: String?)

    private fun collectToolUses(messages: JSONArray): Map<String, ToolUse> {
        if (messages.length() == 0) return emptyMap()
        val uses = HashMap<String, ToolUse>(messages.length() * 2)
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            val content = message.opt("content") as? JSONArray ?: continue
            for (partIndex in 0 until content.length()) {
                val part = content.optJSONObject(partIndex) ?: continue
                if (part.optString("type") != "tool_use") continue
                val id = part.optString("id")
                if (id.isBlank()) continue
                uses[id] = ToolUse(part.optString("name"), part.optJSONObject("input")?.toString())
            }
        }
        return uses
    }

    private fun collectOpenAiToolCalls(messages: JSONArray): Map<String, Pair<String, String>> {
        val calls = HashMap<String, Pair<String, String>>(messages.length() * 2)
        for (index in 0 until messages.length()) {
            val message = messages.optJSONObject(index) ?: continue
            val toolCalls = message.optJSONArray("tool_calls") ?: continue
            for (callIndex in 0 until toolCalls.length()) {
                val call = toolCalls.optJSONObject(callIndex) ?: continue
                val function = call.optJSONObject("function") ?: continue
                val id = call.optString("id")
                if (id.isBlank()) continue
                calls[id] = function.optString("name") to function.optString("arguments")
            }
        }
        return calls
    }

    private fun hasNonTextBlock(content: JSONArray): Boolean {
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index)
            if (block == null || block.optString("type") != "text") return true
        }
        return false
    }

    private fun joinTextBlocks(content: JSONArray): String = buildString {
        for (index in 0 until content.length()) {
            val block = content.optJSONObject(index) ?: continue
            if (isNotEmpty()) append('\n')
            append(block.optString("text"))
        }
    }
}
