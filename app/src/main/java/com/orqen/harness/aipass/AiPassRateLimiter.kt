package com.orqen.harness.aipass

import kotlinx.coroutines.delay
import java.util.ArrayDeque

/** Outcome of asking the limiter for permission to make one AiPASS request. */
sealed interface AiPassRateLimitOutcome {
    /** Request may proceed. [waitedMs] is how long the caller actually had to wait. */
    data class Granted(val waitedMs: Long) : AiPassRateLimitOutcome

    /**
     * The required wait is longer than the caller allows. Nothing was sent, so the caller can
     * report the limit honestly instead of hammering AiPASS or inventing an answer.
     */
    data class TooSlow(
        val requiredWaitMs: Long,
        val reason: AiPassRateLimitReason,
    ) : AiPassRateLimitOutcome
}

enum class AiPassRateLimitReason(val message: String) {
    MIN_INTERVAL("Waiting for the minimum interval between AiPASS requests"),
    PER_MINUTE_CAP("Waiting because the per-minute AiPASS request cap was reached"),
}

/** Read-only state for the settings / inspector UI. */
data class AiPassRateLimitState(
    val requestsInWindow: Int,
    val maxRequestsPerMinute: Int,
    val minIntervalMs: Long,
    val nextAllowedInMs: Long,
)

/**
 * Local, human-like pacing for AiPASS traffic.
 *
 * AiPASS is a browser-first service whose rules require normal, human-rate usage and allow the
 * operator to permanently ban accounts that burst requests. This limiter therefore enforces a
 * minimum gap between requests plus a rolling one-minute cap, entirely on-device. It never
 * bypasses a provider-side limit: when a wait would be unacceptably long it reports
 * [AiPassRateLimitOutcome.TooSlow] and the caller surfaces that instead of sending.
 *
 * The clock and sleeper are injectable so unit tests never really wait. All shared state is
 * guarded by one plain JVM lock because every critical section is non-suspending.
 */
class AiPassRateLimiter(
    private val minIntervalMs: Long,
    private val maxRequestsPerMinute: Int,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {
    private val lock = Any()
    private val requestTimestamps = ArrayDeque<Long>()
    private var lastRequestAtMs: Long? = null

    init {
        require(minIntervalMs >= 0L) { "minIntervalMs must be >= 0" }
        require(maxRequestsPerMinute >= 1) { "maxRequestsPerMinute must be >= 1" }
    }

    /**
     * Waits until one AiPASS request is allowed, then reserves its slot.
     *
     * @param maxWaitMs the longest wait the caller tolerates; beyond this the request is refused
     *   instead of being silently delayed for an unbounded time.
     */
    suspend fun acquire(maxWaitMs: Long = DEFAULT_MAX_WAIT_MS): AiPassRateLimitOutcome {
        val startedAt = clock()
        while (true) {
            val decision = synchronized(lock) { evaluate(clock()) }
            if (decision.waitMs <= 0L) {
                synchronized(lock) { reserve(clock()) }
                return AiPassRateLimitOutcome.Granted(clock() - startedAt)
            }
            val elapsed = clock() - startedAt
            if (elapsed + decision.waitMs > maxWaitMs) {
                return AiPassRateLimitOutcome.TooSlow(
                    requiredWaitMs = decision.waitMs,
                    reason = decision.reason ?: AiPassRateLimitReason.MIN_INTERVAL,
                )
            }
            sleeper(decision.waitMs)
        }
    }

    /** Current window statistics, used by the usage inspector. */
    fun snapshot(): AiPassRateLimitState = synchronized(lock) {
        val now = clock()
        prune(now)
        val waitByInterval = lastRequestAtMs?.let { (it + minIntervalMs - now).coerceAtLeast(0L) } ?: 0L
        val waitByWindow = if (requestTimestamps.size >= maxRequestsPerMinute) {
            (requestTimestamps.peekFirst() + WINDOW_MS - now).coerceAtLeast(0L)
        } else {
            0L
        }
        AiPassRateLimitState(
            requestsInWindow = requestTimestamps.size,
            maxRequestsPerMinute = maxRequestsPerMinute,
            minIntervalMs = minIntervalMs,
            nextAllowedInMs = maxOf(waitByInterval, waitByWindow),
        )
    }

    /** Clears pacing history (used when the user switches transport/session). */
    fun reset() {
        synchronized(lock) {
            requestTimestamps.clear()
            lastRequestAtMs = null
        }
    }

    // ---- internals -------------------------------------------------------

    private data class Decision(val waitMs: Long, val reason: AiPassRateLimitReason?)

    /** Caller must hold [lock]. */
    private fun evaluate(now: Long): Decision {
        prune(now)
        val byInterval = lastRequestAtMs?.let { (it + minIntervalMs - now).coerceAtLeast(0L) } ?: 0L
        val byWindow = if (requestTimestamps.size >= maxRequestsPerMinute) {
            (requestTimestamps.peekFirst() + WINDOW_MS - now).coerceAtLeast(0L)
        } else {
            0L
        }
        return when {
            byWindow > 0L && byWindow >= byInterval ->
                Decision(byWindow, AiPassRateLimitReason.PER_MINUTE_CAP)
            byInterval > 0L -> Decision(byInterval, AiPassRateLimitReason.MIN_INTERVAL)
            else -> Decision(0L, null)
        }
    }

    /** Caller must hold [lock]. */
    private fun reserve(now: Long) {
        prune(now)
        requestTimestamps.addLast(now)
        lastRequestAtMs = now
    }

    /** Caller must hold [lock]. */
    private fun prune(now: Long) {
        while (requestTimestamps.isNotEmpty() && now - requestTimestamps.peekFirst() >= WINDOW_MS) {
            requestTimestamps.removeFirst()
        }
    }

    companion object {
        const val WINDOW_MS: Long = 60_000L
        const val DEFAULT_MAX_WAIT_MS: Long = 65_000L

        fun fromConfig(config: AiPassProviderConfig): AiPassRateLimiter {
            val safe = config.sanitized()
            return AiPassRateLimiter(
                minIntervalMs = safe.minRequestIntervalSeconds * 1_000L,
                maxRequestsPerMinute = safe.maxRequestsPerMinute,
            )
        }
    }
}
