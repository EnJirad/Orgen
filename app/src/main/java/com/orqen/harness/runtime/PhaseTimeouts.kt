package com.orqen.harness.runtime

import com.orqen.harness.model.RunPhase

/**
 * Per-phase silence budgets, replacing one global timeout.
 *
 * A single "no output for N minutes" rule cannot be right for every phase. Fifteen seconds of
 * silence while a socket is connecting is a dead connection; fifteen seconds of silence while
 * Gradle compiles is completely normal. The old design used the *same* long window for both, so a
 * dead connection looked like a slow tool, and a fast tool was at risk of being killed by a
 * timeout meant for a stuck provider. Each phase now has its own bound, and long-running tools
 * are explicitly excluded from provider inactivity.
 */
data class PhaseTimeouts(
    /** Network connection establishment. Short on purpose: a dead socket must not look busy. */
    val connectTimeoutMillis: Long = 15_000L,
    /** Where the local runtime is prepared (workspace, checkpoint, prompt) before any process. */
    val preparationTimeoutMillis: Long = 180_000L,
    /** Spawn of the runtime process, measured after the environment is ready. */
    val runtimeStartupMillis: Long = 30_000L,
    /** Waiting for the provider's first token after the request was sent. */
    val firstResponseMillis: Long = 60_000L,
    /** Allowed gap between two streamed tokens. */
    val streamInactivityMillis: Long = 90_000L,
    /**
     * Provider silence tolerated while a tool is running.
     *
     * Deliberately far longer than any provider timeout: `gradle assemble`, `npm install` and a
     * long Bash command are silent by nature and must never be killed for it.
     */
    val toolActivityGraceMillis: Long = 900_000L,
    /** Upper bound for tearing down a runtime before a new one may start. */
    val runtimeShutdownMillis: Long = 8_000L,
    /** Upper bound for one whole recovery attempt, from "stop the old" to "new session up". */
    val recoveryAttemptDeadlineMillis: Long = 150_000L,
    /** Absolute ceiling for one recovery cycle, so a spinner always ends. */
    val recoveryCycleDeadlineMillis: Long = 600_000L,
) {

    /**
     * How long [phase] may stay silent before the supervisor must act.
     *
     * [toolActive] lets a caller that knows a tool is running (even if the phase drift was not
     * reported) claim the tool budget explicitly.
     */
    fun limitMillis(phase: RunPhase, toolActive: Boolean = phase.isToolActive): Long {
        if (toolActive) return toolActivityGraceMillis.coerceAtLeast(1L)
        return when (phase) {
            RunPhase.PREPARING_RUNTIME -> preparationTimeoutMillis
            RunPhase.STARTING_PROCESS -> runtimeStartupMillis
            RunPhase.CONNECTING_PROVIDER -> connectTimeoutMillis
            RunPhase.WAITING_FIRST_RESPONSE -> firstResponseMillis
            RunPhase.STREAMING -> streamInactivityMillis
            RunPhase.EXECUTING_TOOL -> toolActivityGraceMillis
            RunPhase.RECOVERING -> recoveryAttemptDeadlineMillis
            RunPhase.COMPLETED, RunPhase.FAILED -> 0L
        }.coerceAtLeast(1L)
    }

    /**
     * The phase name shown in a timeout message.
     *
     * A user reporting "it stopped" is far more useful when the app says which step it stopped in.
     */
    fun describe(phase: RunPhase): String = when (phase) {
        RunPhase.PREPARING_RUNTIME -> "preparing the workspace"
        RunPhase.STARTING_PROCESS -> "starting the runtime process"
        RunPhase.CONNECTING_PROVIDER -> "connecting to the provider"
        RunPhase.WAITING_FIRST_RESPONSE -> "waiting for the provider's first response"
        RunPhase.STREAMING -> "streaming the answer"
        RunPhase.EXECUTING_TOOL -> "running a tool"
        RunPhase.RECOVERING -> "reconnecting"
        RunPhase.COMPLETED -> "finishing"
        RunPhase.FAILED -> "failing"
    }
}

/**
 * Reads a provider's `Retry-After` hint out of a failure message.
 *
 * Rate limiting is the one case where retrying as fast as we like is actively wrong: the provider
 * has told us when it will accept work again. The hint is honoured, but always inside the policy
 * cap, so a bogus or hostile header cannot park a task for a day.
 */
object RetryAfter {

    private val explicitSeconds = listOf(
        Regex("(?i)retry[\\s_-]*after\\s*[:=]?\\s*(\\d+)\\s*(?:s\\b|sec|secs|second|seconds)?"),
        Regex("(?i)retry[\\s_-]*after[^0-9]{0,12}(\\d+)"),
    )

    private val retryAfterDate = Regex(
        "(?i)retry[\\s_-]*after\\s*[:=]?\\s*([A-Z][a-z]{2}, ?\\d{1,2} [A-Z][a-z]{2} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT)",
    )

    /**
     * Milliseconds the provider asked us to wait, or null when the message carries no hint.
     *
     * Values are clamped to [MAX_HINT_MILLIS] so a garbage number cannot stall the task.
     */
    fun parseMillis(message: String): Long? {
        if (message.isBlank()) return null
        retryAfterDate.find(message)?.let { match ->
            val parsed = runCatching {
                java.time.ZonedDateTime.parse(
                    match.groupValues[1],
                    java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
                ).toInstant().toEpochMilli()
            }.getOrNull()
            if (parsed != null) {
                val wait = parsed - System.currentTimeMillis()
                return wait.coerceIn(0L, MAX_HINT_MILLIS)
            }
        }
        explicitSeconds.forEach { pattern ->
            pattern.find(message)?.let { match ->
                val count = match.groupValues[1].toLongOrNull() ?: return@let
                return (count * 1_000L).coerceIn(0L, MAX_HINT_MILLIS)
            }
        }
        return null
    }

    /** The wait the supervisor will actually use: the hint, capped by the policy. */
    fun honoredMillis(message: String, policy: AutoResumePolicy): Long? =
        parseMillis(message)?.coerceIn(0L, policy.capDelayMillis.coerceAtLeast(0L))

    /** Two hours: long enough for any honest hint, short enough to remain bounded. */
    private const val MAX_HINT_MILLIS = 2 * 60 * 60 * 1_000L
}
