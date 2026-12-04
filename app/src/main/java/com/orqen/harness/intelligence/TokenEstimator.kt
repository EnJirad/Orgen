package com.orqen.harness.intelligence

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil

/**
 * Local token estimation.
 *
 * Orqen does not ship provider tokenizers, so this is deliberately a heuristic
 * and is always reported as one. It never claims to predict a provider bill.
 *
 * Model: ASCII text runs at roughly four characters per token; every non-ASCII
 * code point is counted as a full token because Thai, CJK and emoji tokenize far
 * less efficiently than Latin text. Code and paths are mostly ASCII, so the
 * result tracks real usage closely enough to compare an original output with the
 * optimized one.
 */
object TokenEstimator {
    const val METHOD: String = "orqen-heuristic-v1 (ascii/4 + nonAscii×1)"

    fun estimate(text: String): Int {
        if (text.isEmpty()) return 0
        var ascii = 0
        var wide = 0
        var index = 0
        while (index < text.length) {
            val code = text.codePointAt(index)
            if (code < 0x80) ascii++ else wide++
            index += Character.charCount(code)
        }
        return ceil(ascii / 4.0 + wide).toInt().coerceAtLeast(1)
    }

    /** Byte-bounded variant used when only a size is known. */
    fun estimateBytes(bytes: Int): Int = if (bytes <= 0) 0 else ceil(bytes / 4.0).toInt().coerceAtLeast(1)
}

/**
 * Thread-safe counters for the intelligence engine.
 *
 * Parallel agent turns write into the same instance, so every field is an
 * atomic counter and every read produces an immutable snapshot.
 */
class IntelligenceMetrics {
    private val originalBytes = AtomicLong()
    private val optimizedBytes = AtomicLong()
    private val estimatedOriginalTokens = AtomicLong()
    private val estimatedOptimizedTokens = AtomicLong()
    private val providerInput = AtomicLong()
    private val providerOutput = AtomicLong()
    private val cacheHits = AtomicLong()
    private val cacheMisses = AtomicLong()
    private val deduplicated = AtomicLong()
    private val fallbacks = AtomicLong()
    private val failures = AtomicLong()
    private val requests = AtomicLong()

    fun recordRequest() {
        requests.incrementAndGet()
    }

    fun record(result: OptimizationResult) {
        originalBytes.addAndGet(result.originalBytes.toLong())
        optimizedBytes.addAndGet(result.optimizedBytes.toLong())
        estimatedOriginalTokens.addAndGet(result.estimatedOriginalTokens.toLong())
        estimatedOptimizedTokens.addAndGet(result.estimatedOptimizedTokens.toLong())
        if (result.deduplicated) deduplicated.incrementAndGet()
        if (result.fallback) fallbacks.incrementAndGet()
    }

    fun recordCacheHit() {
        cacheHits.incrementAndGet()
    }

    fun recordCacheMiss() {
        cacheMisses.incrementAndGet()
    }

    fun recordFailure() {
        failures.incrementAndGet()
    }

    /** Only called with numbers the provider actually reported. */
    fun recordProviderUsage(inputTokens: Int, outputTokens: Int) {
        if (inputTokens > 0) providerInput.addAndGet(inputTokens.toLong())
        if (outputTokens > 0) providerOutput.addAndGet(outputTokens.toLong())
    }

    fun snapshot(): MetricsSnapshot = MetricsSnapshot(
        originalBytes = originalBytes.get(),
        optimizedBytes = optimizedBytes.get(),
        estimatedOriginalTokens = estimatedOriginalTokens.get(),
        estimatedOptimizedTokens = estimatedOptimizedTokens.get(),
        providerReportedInputTokens = providerInput.get(),
        providerReportedOutputTokens = providerOutput.get(),
        cacheHits = cacheHits.get(),
        cacheMisses = cacheMisses.get(),
        deduplicatedResults = deduplicated.get(),
        fullFallbacks = fallbacks.get(),
        failures = failures.get(),
        requests = requests.get(),
    )

    fun reset() {
        listOf(
            originalBytes, optimizedBytes, estimatedOriginalTokens, estimatedOptimizedTokens,
            providerInput, providerOutput, cacheHits, cacheMisses, deduplicated, fallbacks,
            failures, requests,
        ).forEach { it.set(0) }
    }
}
