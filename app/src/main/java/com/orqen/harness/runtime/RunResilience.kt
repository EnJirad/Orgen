package com.orqen.harness.runtime

import kotlin.random.Random

/**
 * Why a run stopped.
 *
 * The distinction matters because only some reasons are worth retrying. A dropped
 * connection should continue the task; a rejected API key must stop and ask the
 * user, otherwise Orqen burns quota on a credential that cannot work.
 */
enum class RunFailureKind {
    /** Network drops, timeouts, rate limits, 5xx, turn caps: continue. */
    TRANSIENT,

    /** The credential is missing or rejected: retrying cannot help. */
    AUTHENTICATION,

    /** The runtime itself is broken (not installed, bad checksum, bad launch). */
    CONFIGURATION,

    /** The user pressed stop: never resume. */
    USER_CANCELLED,

    /** Not recognised, so the run is reported instead of looping. */
    UNKNOWN,
}

/**
 * How many times, and how patiently, an interrupted run continues on its own.
 *
 * Defaults describe the behaviour users asked for: keep going until the work is
 * finished, waiting for the network instead of failing while offline.
 */
data class AutoResumePolicy(
    val enabled: Boolean = true,
    /**
     * How many times in a row a task may stop **without making progress**.
     *
     * The counter is reset every time a continuation produces new output or changes a
     * file, so this bounds a task that is stuck, not a task that is simply long.
     */
    val maxAttempts: Int = 8,
    /**
     * Absolute ceiling for one task, so a run that always makes a little progress can
     * never continue for ever. Reaching it is reported to the user, never silent.
     */
    val totalAttemptLimit: Int = 40,
    val baseDelayMillis: Long = 2_000L,
    val capDelayMillis: Long = 60_000L,
    val waitForNetwork: Boolean = true,
    val maxNetworkWaitMillis: Long = 15 * 60_000L,
)

/** What the supervisor should do with a run that just stopped. */
sealed interface ResumeDecision {
    data class Retry(val attempt: Int, val delayMillis: Long, val kind: RunFailureKind) : ResumeDecision

    data class Stop(val kind: RunFailureKind, val reason: String) : ResumeDecision
}

/**
 * Maps a runtime failure message onto [RunFailureKind].
 *
 * The markers are matched against the message the bridge produced, which is
 * already sanitised: it never contains a token or an API key.
 */
object RunFailureClassifier {

    private val userCancelledMarkers = listOf(
        "stopped by user",
        "cancelled by user",
        "canceled by user",
        "user stopped",
        "stop requested",
    )

    /**
     * A rejected credential. Rate limiting (429) is deliberately not here: it is
     * temporary and belongs in [transientMarkers].
     */
    private val authenticationMarkers = listOf(
        "user not found",
        "invalid api key",
        "invalid_api_key",
        "authentication_failed",
        "authentication failed",
        "unauthorized",
        "forbidden",
        "http 401",
        "http 403",
        "provider rejected the saved api key",
        "no api key is saved",
        "no claude subscription token",
        "invalid x-api-key",
        "insufficient_quota",
        "quota exceeded",
        "billing",
        "expired",
    )

    private val configurationMarkers = listOf(
        "not installed",
        "verification failed",
        "checksum",
        "unsupported android runtime process",
        "could not start",
        "no such file or directory",
        "command not found",
        "permission denied",
        "read-only file system",
        "no space left on device",
    )

    /**
     * Recoverable reasons. "stopped with exit code" is included because the CLI
     * exits non-zero when it hits its turn cap or dies mid-stream, which is
     * exactly the case that must continue rather than end the task.
     */
    private val transientMarkers = listOf(
        "timed out",
        "timeout",
        "deadline exceeded",
        "http 408",
        "http 425",
        "http 429",
        "http 500",
        "http 502",
        "http 503",
        "http 504",
        "http 529",
        "bad gateway",
        "gateway timeout",
        "service unavailable",
        "internal server error",
        "rate limit",
        "rate_limit",
        "too many requests",
        "overloaded",
        "econnreset",
        "econnrefused",
        "etimedout",
        "epipe",
        "eai_again",
        "enotfound",
        "ehostunreach",
        "enetunreach",
        "econnaborted",
        "connection reset",
        "connection refused",
        "connection closed",
        "connection aborted",
        "socket hang up",
        "socket closed",
        "broken pipe",
        "network is unreachable",
        "network unreachable",
        "no internet",
        "offline",
        "temporarily unavailable",
        "stream error",
        "stream interrupted",
        "unexpected eof",
        "premature close",
        "eof",
        "max turns",
        "maximum number of turns",
        "turn limit",
        "stopped with exit code",
        "stopped unexpectedly",
        // Every bridge reports the CLI exit code, and a non-zero exit is the runtime giving
        // up (turn cap, dropped stream, killed wrapper). That must continue, not end the task.
        "exit code",
        "process exited",
        "runtime interrupted",
        "try again",
    )

    /**
     * True when stopping for [kind] is worth continuing.
     *
     * Everything except a rejected credential, a broken runtime and an explicit user stop
     * is continued. An unrecognised message used to end the task outright, which is what
     * produced "Orqen could not finish the task" for reasons nobody could act on; an
     * unknown cause is exactly the case where one more attempt, with the work already done
     * handed back to the agent, usually finishes the job.
     */
    fun isContinuable(kind: RunFailureKind): Boolean = when (kind) {
        RunFailureKind.TRANSIENT, RunFailureKind.UNKNOWN -> true
        RunFailureKind.AUTHENTICATION, RunFailureKind.CONFIGURATION, RunFailureKind.USER_CANCELLED -> false
    }

    fun classify(reason: String): RunFailureKind {
        val text = reason.lowercase()
        if (text.isBlank()) return RunFailureKind.UNKNOWN
        return when {
            userCancelledMarkers.any { it in text } -> RunFailureKind.USER_CANCELLED
            authenticationMarkers.any { it in text } -> RunFailureKind.AUTHENTICATION
            configurationMarkers.any { it in text } -> RunFailureKind.CONFIGURATION
            transientMarkers.any { it in text } -> RunFailureKind.TRANSIENT
            else -> RunFailureKind.UNKNOWN
        }
    }
}

/** Turns an attempt number into a decision, with bounded exponential backoff. */
object RunRetryPolicy {

    /** Attempts start at zero, so the first retry uses the base delay. */
    fun backoffMillis(
        attempt: Int,
        policy: AutoResumePolicy,
        random: Random = Random.Default,
    ): Long {
        val safeAttempt = attempt.coerceIn(0, 20)
        val exponential = policy.baseDelayMillis shl safeAttempt
        val capped = exponential.coerceAtMost(policy.capDelayMillis).coerceAtLeast(0L)
        // Jitter keeps several resumed workers from hitting the provider together.
        val jitter = (capped * JITTER_RATIO * random.nextDouble()).toLong()
        return (capped + jitter).coerceAtMost(policy.capDelayMillis)
    }

    /**
     * Decides whether a stopped run continues.
     *
     * [attempt] counts consecutive stops **without progress**; the caller resets it as soon
     * as a continuation produces new output. [totalAttempts] is the absolute count for the
     * whole task and is what stops a run that keeps limping along for ever.
     */
    fun decide(
        attempt: Int,
        reason: String,
        policy: AutoResumePolicy,
        totalAttempts: Int = attempt,
        random: Random = Random.Default,
    ): ResumeDecision {
        val kind = RunFailureClassifier.classify(reason)
        if (!policy.enabled) return ResumeDecision.Stop(kind, reason)
        if (!RunFailureClassifier.isContinuable(kind)) return ResumeDecision.Stop(kind, reason)
        if (totalAttempts >= policy.totalAttemptLimit.coerceAtLeast(1)) {
            return ResumeDecision.Stop(kind, reason)
        }
        if (attempt >= policy.maxAttempts.coerceAtLeast(0)) return ResumeDecision.Stop(kind, reason)
        return ResumeDecision.Retry(
            attempt = attempt,
            delayMillis = backoffMillis(attempt, policy, random),
            kind = kind,
        )
    }

    /** At most a quarter of the delay is added, so the cap still holds. */
    const val JITTER_RATIO = 0.25
}
