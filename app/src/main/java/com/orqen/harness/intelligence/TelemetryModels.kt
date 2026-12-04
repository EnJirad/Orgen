package com.orqen.harness.intelligence

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Controls how much telemetry is expanded by default in the minimal chat UI.
 * Background telemetry collection always records every request regardless of mode.
 */
enum class UsageDisplayMode(val storageId: String) {
    MINIMAL("minimal"),
    COMPACT("compact"),
    DETAILED("detailed"),
    DEVELOPER("developer"),
    ;

    companion object {
        fun fromStorage(value: String?): UsageDisplayMode =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: COMPACT
    }
}

/** Persisted user preferences for chat telemetry visibility. */
data class TelemetryDisplayConfig(
    val mode: UsageDisplayMode = UsageDisplayMode.COMPACT,
    val showContextIndicator: Boolean = true,
    val showTokenUsage: Boolean = true,
    val showCachePercentage: Boolean = true,
    val showEstimatedCost: Boolean = true,
    val showGenerationSpeed: Boolean = true,
    val showRequestDuration: Boolean = true,
    val showAgentActivity: Boolean = true,
) {
    companion object {
        val DEFAULT = TelemetryDisplayConfig()
    }
}

/** Origin of token/usage numbers so local estimates are never confused with provider billing data. */
enum class UsageDataSource(val storageId: String) {
    PROVIDER_REPORTED("provider"),
    GATEWAY_REPORTED("gateway"),
    LOCAL_ESTIMATE("estimate"),
    HYBRID("hybrid"),
    ;

    companion object {
        fun fromStorage(value: String?): UsageDataSource =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase(Locale.ROOT) } ?: LOCAL_ESTIMATE
    }
}

/** Prompt cache outcome for a single API request. Cache miss is normal, never an error. */
enum class CacheStatus { HIT, MISS_WRITE, MISS, NONE }

/** Telemetry captured for a single upstream API request within a conversation turn. */
data class ApiRequestTelemetry(
    val requestIndex: Int,
    val timestampMillis: Long = System.currentTimeMillis(),
    val provider: String = "",
    val model: String = "",
    val httpStatus: Int? = null,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val durationMs: Long = 0L,
    val timeToFirstTokenMs: Long? = null,
    val estimatedCostUsd: Double? = null,
    val dataSource: UsageDataSource = UsageDataSource.LOCAL_ESTIMATE,
    val wasRetried: Boolean = false,
    val recoveredError: String? = null,
    val sanitizedNote: String? = null,
) {
    val totalPromptTokens: Long get() = inputTokens + cacheReadTokens + cacheWriteTokens
    val totalTokens: Long get() = totalPromptTokens + outputTokens

    val cacheHitRate: Double?
        get() {
            val denom = inputTokens + cacheReadTokens + cacheWriteTokens
            if (denom <= 0L) return null
            if (cacheReadTokens <= 0L && cacheWriteTokens <= 0L) return null
            return ((cacheReadTokens.toDouble() / denom.toDouble()) * 1000.0).roundToInt() / 10.0
        }

    val cacheStatus: CacheStatus
        get() = when {
            cacheReadTokens > 0L -> CacheStatus.HIT
            cacheWriteTokens > 0L -> CacheStatus.MISS_WRITE
            dataSource == UsageDataSource.PROVIDER_REPORTED || dataSource == UsageDataSource.GATEWAY_REPORTED -> CacheStatus.MISS
            else -> CacheStatus.NONE
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("requestIndex", requestIndex)
        put("timestampMillis", timestampMillis)
        put("provider", provider)
        put("model", model)
        httpStatus?.let { put("httpStatus", it) }
        put("inputTokens", inputTokens)
        put("outputTokens", outputTokens)
        put("reasoningTokens", reasoningTokens)
        put("cacheReadTokens", cacheReadTokens)
        put("cacheWriteTokens", cacheWriteTokens)
        put("durationMs", durationMs)
        timeToFirstTokenMs?.let { put("timeToFirstTokenMs", it) }
        estimatedCostUsd?.let { put("estimatedCostUsd", it) }
        put("dataSource", dataSource.storageId)
        put("wasRetried", wasRetried)
        recoveredError?.let { put("recoveredError", it) }
        sanitizedNote?.let { put("sanitizedNote", it) }
    }

    companion object {
        fun fromJson(json: JSONObject): ApiRequestTelemetry = ApiRequestTelemetry(
            requestIndex = json.optInt("requestIndex", 1),
            timestampMillis = json.optLong("timestampMillis", 0L),
            provider = json.optString("provider", ""),
            model = json.optString("model", ""),
            httpStatus = if (json.has("httpStatus")) json.optInt("httpStatus") else null,
            inputTokens = json.optLong("inputTokens", 0L),
            outputTokens = json.optLong("outputTokens", 0L),
            reasoningTokens = json.optLong("reasoningTokens", 0L),
            cacheReadTokens = json.optLong("cacheReadTokens", 0L),
            cacheWriteTokens = json.optLong("cacheWriteTokens", 0L),
            durationMs = json.optLong("durationMs", 0L),
            timeToFirstTokenMs = if (json.has("timeToFirstTokenMs")) json.optLong("timeToFirstTokenMs") else null,
            estimatedCostUsd = if (json.has("estimatedCostUsd")) json.optDouble("estimatedCostUsd") else null,
            dataSource = UsageDataSource.fromStorage(json.optString("dataSource")),
            wasRetried = json.optBoolean("wasRetried", false),
            recoveredError = json.optString("recoveredError").takeIf(String::isNotBlank),
            sanitizedNote = json.optString("sanitizedNote").takeIf(String::isNotBlank),
        )
    }
}

/** Aggregated telemetry for a single completed AI turn, attached to the final assistant message. */
data class TurnTelemetry(
    val turnId: String,
    val provider: String = "",
    val model: String = "",
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val reasoningTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val estimatedCostUsd: Double? = null,
    val requestCount: Int = 0,
    val durationMs: Long = 0L,
    val timeToFirstTokenMs: Long? = null,
    val dataSource: UsageDataSource = UsageDataSource.LOCAL_ESTIMATE,
    val requests: List<ApiRequestTelemetry> = emptyList(),
) {
    val totalPromptTokens: Long get() = inputTokens + cacheReadTokens + cacheWriteTokens
    val totalTokens: Long get() = totalPromptTokens + outputTokens

    val cacheHitRate: Double?
        get() {
            val denom = inputTokens + cacheReadTokens + cacheWriteTokens
            if (denom <= 0L) return null
            if (cacheReadTokens <= 0L && cacheWriteTokens <= 0L) return null
            return ((cacheReadTokens.toDouble() / denom.toDouble()) * 1000.0).roundToInt() / 10.0
        }

    val tokensPerSecond: Double?
        get() {
            if (outputTokens <= 0L || durationMs <= 0L) return null
            return ((outputTokens * 1000.0 / durationMs) * 10.0).roundToInt() / 10.0
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("turnId", turnId)
        put("provider", provider)
        put("model", model)
        put("inputTokens", inputTokens)
        put("outputTokens", outputTokens)
        put("reasoningTokens", reasoningTokens)
        put("cacheReadTokens", cacheReadTokens)
        put("cacheWriteTokens", cacheWriteTokens)
        estimatedCostUsd?.let { put("estimatedCostUsd", it) }
        put("requestCount", requestCount)
        put("durationMs", durationMs)
        timeToFirstTokenMs?.let { put("timeToFirstTokenMs", it) }
        put("dataSource", dataSource.storageId)
        put("requests", JSONArray().apply { requests.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(json: JSONObject): TurnTelemetry {
            val list = mutableListOf<ApiRequestTelemetry>()
            val arr = json.optJSONArray("requests")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { list += ApiRequestTelemetry.fromJson(it) }
                }
            }
            return TurnTelemetry(
                turnId = json.optString("turnId", ""),
                provider = json.optString("provider", ""),
                model = json.optString("model", ""),
                inputTokens = json.optLong("inputTokens", 0L),
                outputTokens = json.optLong("outputTokens", 0L),
                reasoningTokens = json.optLong("reasoningTokens", 0L),
                cacheReadTokens = json.optLong("cacheReadTokens", 0L),
                cacheWriteTokens = json.optLong("cacheWriteTokens", 0L),
                estimatedCostUsd = if (json.has("estimatedCostUsd")) json.optDouble("estimatedCostUsd") else null,
                requestCount = json.optInt("requestCount", list.size),
                durationMs = json.optLong("durationMs", 0L),
                timeToFirstTokenMs = if (json.has("timeToFirstTokenMs")) json.optLong("timeToFirstTokenMs") else null,
                dataSource = UsageDataSource.fromStorage(json.optString("dataSource")),
                requests = list,
            )
        }
    }
}

/** Records a context compaction/optimization event for a chat session. */
data class ContextCompactionEvent(
    val timestampMillis: Long,
    val savedTokensEstimate: Long,
    val originalBytes: Long,
    val optimizedBytes: Long,
    val note: String,
)

/** Per-session context and cumulative usage telemetry, strictly isolated by chat sessionKey. */
data class SessionContextTelemetry(
    val sessionKey: String,
    val provider: String = "",
    val model: String = "",
    val contextWindowTokens: Long = 200_000L,
    val usedContextTokens: Long = 0L,
    val reservedOutputTokens: Long = 8_192L,
    val sessionInputTokens: Long = 0L,
    val sessionOutputTokens: Long = 0L,
    val sessionReasoningTokens: Long = 0L,
    val sessionCacheReadTokens: Long = 0L,
    val sessionCacheWriteTokens: Long = 0L,
    val sessionCacheHits: Long = 0L,
    val sessionCacheMisses: Long = 0L,
    val sessionEstimatedCostUsd: Double? = null,
    val sessionRequestCount: Int = 0,
    val providerQuotaNote: String? = null,
    val compactionHistory: List<ContextCompactionEvent> = emptyList(),
    val dataSource: UsageDataSource = UsageDataSource.LOCAL_ESTIMATE,
) {
    val availableContextTokens: Long
        get() = (contextWindowTokens - usedContextTokens - reservedOutputTokens).coerceAtLeast(0L)

    val contextUsagePercent: Int
        get() = if (contextWindowTokens <= 0L) 0
        else ((usedContextTokens.toDouble() / contextWindowTokens.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)

    val sessionTotalTokens: Long
        get() = sessionInputTokens + sessionCacheReadTokens + sessionCacheWriteTokens + sessionOutputTokens

    val sessionCacheHitRate: Double?
        get() {
            val denom = sessionInputTokens + sessionCacheReadTokens + sessionCacheWriteTokens
            if (denom <= 0L) return null
            if (sessionCacheReadTokens <= 0L && sessionCacheWriteTokens <= 0L) return null
            return ((sessionCacheReadTokens.toDouble() / denom.toDouble()) * 1000.0).roundToInt() / 10.0
        }
}

/** Resolves realistic context window and conservative cost estimates by model family. */
object TelemetryModelCatalog {
    fun contextWindowForModel(model: String): Long {
        val m = model.lowercase(Locale.ROOT)
        return when {
            "gemini" in m -> 1_000_000L
            "claude" in m -> 200_000L
            "deepseek" in m -> 128_000L
            "kimi" in m || "moonshot" in m -> 128_000L
            "gpt-5" in m || "gpt-4.1" in m -> 1_000_000L
            "gpt-4o" in m || "gpt-4" in m || "o1" in m || "o3" in m -> 128_000L
            "qwen" in m || "llama" in m -> 128_000L
            else -> 128_000L
        }
    }

    fun reservedOutputForModel(model: String): Long {
        val m = model.lowercase(Locale.ROOT)
        return when {
            "claude-opus" in m || "claude-sonnet-4" in m -> 16_384L
            "gemini" in m -> 16_384L
            else -> 8_192L
        }
    }

    /**
     * Conservative USD estimate when provider did not report exact cost.
     * Returns null for unknown/self-hosted models rather than fabricating a cost.
     */
    fun estimateCostUsd(
        model: String,
        inputTokens: Long,
        outputTokens: Long,
        cacheReadTokens: Long,
        cacheWriteTokens: Long,
    ): Double? {
        val m = model.lowercase(Locale.ROOT)
        // Rates per 1M tokens: (input, output, cacheRead, cacheWrite)
        val rates: DoubleArray = when {
            "claude-opus" in m -> doubleArrayOf(15.0, 75.0, 1.5, 18.75)
            "claude-sonnet" in m -> doubleArrayOf(3.0, 15.0, 0.3, 3.75)
            "claude-haiku" in m -> doubleArrayOf(0.8, 4.0, 0.08, 1.0)
            "deepseek-reasoner" in m || "deepseek-r1" in m -> doubleArrayOf(0.55, 2.19, 0.14, 0.55)
            "deepseek" in m -> doubleArrayOf(0.27, 1.10, 0.07, 0.27)
            "gemini" in m && "pro" in m -> doubleArrayOf(1.25, 10.0, 0.31, 1.25)
            "gemini" in m && "flash" in m -> doubleArrayOf(0.15, 0.60, 0.0375, 0.15)
            "gpt-4o-mini" in m -> doubleArrayOf(0.15, 0.60, 0.075, 0.15)
            "gpt-4o" in m -> doubleArrayOf(2.50, 10.0, 1.25, 2.50)
            "kimi" in m || "moonshot" in m -> doubleArrayOf(0.60, 2.50, 0.15, 0.60)
            else -> return null
        }
        val total = (inputTokens * rates[0] +
            outputTokens * rates[1] +
            cacheReadTokens * rates[2] +
            cacheWriteTokens * rates[3]) / 1_000_000.0
        return if (total > 0.0) total else null
    }
}
