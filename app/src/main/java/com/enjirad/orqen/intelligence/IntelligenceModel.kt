package com.enjirad.orqen.intelligence

import kotlin.math.roundToInt

/**
 * How much detail Orqen keeps from a tool result before it reaches the model.
 *
 * [FULL] is an exact pass-through: the engine never rewrites, deduplicates or
 * reorders output, so the model sees byte-for-byte what the tool produced.
 */
enum class OutputLevel(val storageId: String) {
    COMPACT("compact"),
    BALANCED("balanced"),
    FULL("full"),
    ;

    companion object {
        fun fromStorage(value: String?): OutputLevel =
            values().firstOrNull { it.storageId == value?.trim()?.lowercase() } ?: BALANCED
    }
}

/**
 * Role the current agent turn is playing.
 *
 * Orqen's built-in coding agents all run as an implementer today, so every live
 * session currently resolves to [DEVELOPER]. The remaining roles exist because
 * the output processors already behave differently for them, and because the
 * session registry accepts an explicit role when a multi-agent flow arrives.
 */
enum class AgentRole(val storageId: String) {
    DEVELOPER("developer"),
    TESTER("tester"),
    REVIEWER("reviewer"),
    MANAGER("manager"),
    GENERIC("generic"),
    ;

    companion object {
        fun fromStorage(value: String?): AgentRole =
            values().firstOrNull { it.storageId == value?.trim()?.lowercase() } ?: GENERIC
    }
}

/**
 * Everything the engine knows about the turn it is optimizing for.
 *
 * [sessionKey] scopes the deduplication cache: two agents running in parallel in
 * different projects can never observe each other's cached output.
 */
data class TaskContext(
    val role: AgentRole = AgentRole.GENERIC,
    val projectId: String = "",
    val sessionKey: String = "",
    val activeStep: String = "",
    val touchedFiles: Set<String> = emptySet(),
)

/** User-facing engine configuration, persisted by [com.enjirad.orqen.data.AppPreferences]. */
data class IntelligenceConfig(
    val enabled: Boolean = true,
    val level: OutputLevel = OutputLevel.BALANCED,
    val deduplicateIdenticalResults: Boolean = true,
    val minBytesToProcess: Int = 600,
) {
    companion object {
        val DEFAULT = IntelligenceConfig()
    }
}

/**
 * Result of running one tool output through the engine.
 *
 * [fallback] is true whenever the engine decided not to change the text because
 * it was unsure, the processor declined, or processing failed. [deduplicated]
 * marks the case where an identical result was already present in the request.
 */
data class OptimizationResult(
    val text: String,
    val originalBytes: Int,
    val optimizedBytes: Int,
    val processorId: String,
    val level: OutputLevel,
    val fallback: Boolean = false,
    val deduplicated: Boolean = false,
    val estimatedOriginalTokens: Int = 0,
    val estimatedOptimizedTokens: Int = 0,
) {
    val changed: Boolean get() = optimizedBytes < originalBytes

    /** Percentage of the original bytes that no longer enter the model context. */
    val reductionPercent: Double
        get() = if (originalBytes <= 0) 0.0 else ((originalBytes - optimizedBytes) * 1000.0 / originalBytes).roundToInt() / 10.0

    companion object {
        fun passthrough(text: String, level: OutputLevel, processorId: String = "passthrough", fallback: Boolean = false): OptimizationResult {
            val bytes = text.toByteArray().size
            return OptimizationResult(
                text = text,
                originalBytes = bytes,
                optimizedBytes = bytes,
                processorId = processorId,
                level = level,
                fallback = fallback,
                estimatedOriginalTokens = TokenEstimator.estimate(text),
                estimatedOptimizedTokens = TokenEstimator.estimate(text),
            )
        }
    }
}

/**
 * Snapshot of what the engine has done since the app started.
 *
 * Estimated counters are computed locally and labelled as such; provider
 * counters are only ever filled from a real `usage` block returned upstream.
 */
data class MetricsSnapshot(
    val originalBytes: Long = 0,
    val optimizedBytes: Long = 0,
    val estimatedOriginalTokens: Long = 0,
    val estimatedOptimizedTokens: Long = 0,
    val providerReportedInputTokens: Long = 0,
    val providerReportedOutputTokens: Long = 0,
    val cacheHits: Long = 0,
    val cacheMisses: Long = 0,
    val deduplicatedResults: Long = 0,
    val fullFallbacks: Long = 0,
    val failures: Long = 0,
    val requests: Long = 0,
) {
    /** Locally estimated tokens that no longer enter the context. Not a billing figure. */
    val estimatedTokensSaved: Long
        get() = (estimatedOriginalTokens - estimatedOptimizedTokens).coerceAtLeast(0)

    val reductionPercent: Double
        get() = if (originalBytes <= 0) 0.0 else ((originalBytes - optimizedBytes) * 1000.0 / originalBytes).roundToInt() / 10.0

    val hasProviderUsage: Boolean get() = providerReportedInputTokens > 0 || providerReportedOutputTokens > 0
}
