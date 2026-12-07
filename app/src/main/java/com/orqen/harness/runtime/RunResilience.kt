package com.orqen.harness.runtime

import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.RunPhase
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
    /**
     * How long a session may stay **completely silent** before the supervisor treats it as
     * wedged and continues the task.
     *
     * A session that produces no event at all is not working: it is a provider request that
     * never answered, a CLI waiting on a pipe nobody drains, or a dead child whose exit was
     * never observed. Without this bound the task sits there for ever, which is exactly the
     * "it stopped and just waits" behaviour users report.
     *
     * The value is deliberately above the runtime's own request timeout (10 minutes) so a slow
     * provider surfaces its own timeout first, carrying a precise reason; this only catches the
     * cases that timeout cannot see.
     */
    val idleTimeoutMillis: Long = 12 * 60_000L,
    /** After this much silence the UI is told the task is alive but waiting, not dead. */
    val idleNoticeMillis: Long = 90_000L,
    /**
     * How long a session that has **not announced itself yet** may stay silent.
     *
     * This is a different failure from a long tool run. Until a bridge reports
     * `SessionStarted`, nothing is running: the child process may have failed to spawn, the
     * wrapper may be blocked before it printed anything, or the runtime bundle may be wedged.
     * Waiting [idleTimeoutMillis] (twelve minutes) for that leaves the screen spinning on a
     * session that was never going to start, so startup gets its own, shorter bound.
     *
     * It is deliberately generous — a first launch that unpacks a runtime bundle is slow — and
     * it can never exceed [idleTimeoutMillis]: startup is bounded by the same ceiling as any
     * other silence, so a policy that lowers the idle window also lowers this one.
     */
    val startupTimeoutMillis: Long = 120_000L,
    /**
     * How long a session may stay silent **while its child process is still alive**.
     *
     * This is the difference between "wedged" and "thinking". A model that is reasoning, a CLI
     * that is waiting on its own HTTP request, and a provider that buffers a long completion all
     * look exactly like a dead session on the wire: nothing arrives. The only trustworthy signal
     * that separates them is whether the child process still exists. While it does, silence is
     * *expected*, so the run is reported as thinking and is given this much longer ceiling before
     * the supervisor intervenes. Without this, every reasoning model was killed mid-thought and
     * restarted, which is what produced the endless "no response for N s" loop.
     */
    val liveProcessCeilingMillis: Long = 900_000L,
    /**
     * Per-phase budgets.
     *
     * Silence means different things in different phases, so the single window above is only the
     * fallback for [silenceLimitMillis]. The supervisor asks [phaseSilenceLimitMillis] whenever it
     * knows the run's phase, which is what lets a 30-second connect timeout coexist with a
     * 15-minute Gradle build.
     */
    val phaseTimeouts: PhaseTimeouts = PhaseTimeouts(),
) {
    /**
     * How much silence is tolerated before the supervisor breaks the session.
     *
     * A session that already announced itself is judged by [idleTimeoutMillis]: it may be in the
     * middle of a long Gradle build and must not be restarted. One that has not is judged by
     * [startupTimeoutMillis], and the result never exceeds the idle ceiling.
     */
    fun silenceLimitMillis(sessionAnnounced: Boolean): Long {
        val idle = idleTimeoutMillis.coerceAtLeast(1L)
        if (sessionAnnounced) return idle
        return startupTimeoutMillis.coerceIn(1L, idle)
    }

    /**
     * The silence budget for the run's current [phase].
     *
     * This is the bound the watchdog really uses. It never exceeds [idleTimeoutMillis] unless a
     * tool is active, because a tool is the one case where provider silence carries no
     * information: Gradle, `npm install` and a long Bash command can run for many minutes without
     * the model saying anything, and killing them would destroy real work.
     *
     * [kind] narrows the answer to the provider that is running; see [PhaseTimeouts.forProvider].
     */
    fun phaseSilenceLimitMillis(
        phase: RunPhase,
        toolActive: Boolean = phase.isToolActive,
        kind: AgentKind? = null,
    ): Long {
        val timeouts = if (kind != null) phaseTimeouts.forProvider(kind) else phaseTimeouts
        val phaseLimit = timeouts.limitMillis(phase, toolActive)
        val idleCeiling = idleTimeoutMillis.coerceAtLeast(1L)
        val cap = if (toolActive) phaseLimit else maxOf(idleCeiling, phaseLimit)
        return phaseLimit.coerceIn(1L, cap.coerceAtLeast(1L))
    }

    /**
     * How long one whole recovery cycle may last before it must be reported as unrecoverable.
     *
     * Without an absolute ceiling, a run that keeps failing at slightly different stages can
     * reconnect for ever and leave the spinner on screen with no end.
     */
    fun recoveryCycleDeadlineMillis(): Long =
        phaseTimeouts.recoveryCycleDeadlineMillis.coerceIn(1L, maxOf(1L, idleTimeoutMillis))
}

/**
 * Decides whether a continuation waits for connectivity before it starts.
 *
 * Resuming on a phone that is offline spends an attempt and fails at once, which is how a task
 * that was only waiting in a tunnel ends up reported as unrecoverable. The supervisor therefore
 * parks the continuation until the network comes back — but only while the policy allows it and
 * only for the bounded window the policy carries.
 */
object ResumeGate {

    /** True when the continuation must wait for connectivity before it may start. */
    fun shouldWaitForNetwork(policy: AutoResumePolicy, online: Boolean): Boolean =
        policy.waitForNetwork && !online

    /** How long the wait is allowed to last; never negative, never unbounded. */
    fun networkWaitBudgetMillis(policy: AutoResumePolicy): Long =
        policy.maxNetworkWaitMillis.coerceAtLeast(0L)
}

/**
 * Reason recorded when the watchdog has to continue a session that went silent.
 *
 * It is deliberately a plain transient phrase: the supervisor classifies it like any other
 * failure, so a stalled session is continued by exactly the same budget as a dropped socket.
 */
const val STALLED_RUN_REASON = "runtime stopped responding: the session produced no output"

/**
 * The phrase every bridge uses when a session was ended on purpose.
 *
 * It lives here, next to the classifier that reads it, so a synthetic stop reported by the
 * supervisor and a real one from a bridge are recognised by exactly the same rule. If this text
 * ever stopped matching [RunFailureClassifier]'s user-cancel markers, a stop would be retried
 * as though the provider had failed.
 */
const val STOPPED_BY_USER = "Stopped by user"

/**
 * Reason recorded when a session ended without producing an answer or doing any work.
 *
 * Classified as transient on purpose: a provider that closes the stream before its first token
 * usually succeeds on the next attempt, and the alternative — showing an empty "completed" turn —
 * is far worse than one more try.
 */
const val EMPTY_ANSWER_REASON = "runtime completed without producing an answer"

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
        // The watchdog's own reason: a session that produces no output at all is wedged, and
        // continuing it is the whole point of the bound in [AutoResumePolicy.idleTimeoutMillis].
        "stopped responding",
        "stalled",
        "produced no output",
        // A turn that closed without answering: the request never reached the provider.
        "without producing an answer",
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

/**
 * Turns an attempt number into a retry delay.
 *
 * The first interruption is retried **immediately** (0 ms): most drops are a single dead socket,
 * and making the user watch a spinner for a problem that is already gone is worse than retrying
 * at once. Only if that does not stick does the wait grow (1 s, 2 s, 4 s, 8 s) and then follow a
 * capped exponential backoff. Jitter is applied from the second step so several resumed workers
 * do not hit the provider together.
 */
object RunRetryPolicy {

    /** Immediate first attempt, then the documented 1/2/4/8 second ladder. */
    val INITIAL_RETRY_SCHEDULE_MS: LongArray = longArrayOf(0L, 1_000L, 2_000L, 4_000L, 8_000L)

    /** At most a quarter of the delay is added, so the cap still holds. */
    const val JITTER_RATIO = 0.25

    fun backoffMillis(
        attempt: Int,
        policy: AutoResumePolicy,
        random: Random = Random.Default,
    ): Long {
        val safeAttempt = attempt.coerceIn(0, 20)
        val cap = policy.capDelayMillis.coerceAtLeast(0L)

        // The explicit ladder. Step 0 is a real 0 ms retry, never a fabricated minimum wait.
        if (safeAttempt < INITIAL_RETRY_SCHEDULE_MS.size) {
            val scheduled = INITIAL_RETRY_SCHEDULE_MS[safeAttempt].coerceAtMost(cap)
            if (scheduled <= 0L) return 0L
            val jitter = (scheduled * JITTER_RATIO * random.nextDouble()).toLong()
            return (scheduled + jitter).coerceAtMost(cap).coerceAtLeast(1L)
        }

        // Past the ladder, double from the last step until the policy cap is reached.
        val extra = safeAttempt - (INITIAL_RETRY_SCHEDULE_MS.size - 1)
        var value = INITIAL_RETRY_SCHEDULE_MS.last()
        repeat(extra.coerceIn(0, 16)) {
            value = if (value >= cap || value > Long.MAX_VALUE / 2) cap else value * 2L
        }
        val capped = value.coerceAtMost(cap).coerceAtLeast(0L)
        if (capped <= 0L) return 0L
        val jitter = (capped * JITTER_RATIO * random.nextDouble()).toLong()
        return (capped + jitter).coerceAtMost(cap).coerceAtLeast(1L)
    }

    /**
     * Decides whether a stopped run continues.
     *
     * [attempt] counts consecutive stops **without progress**; the caller resets it as soon
     * as a continuation produces new output. [totalAttempts] is the absolute count for the
     * whole task and is what stops a run that keeps limping along for ever.
     *
     * [retryAfterMillis] carries a provider hint (HTTP 429 `Retry-After` or an equivalent): the
     * wait is never shorter than what the provider asked for, and it is still bounded by the
     * policy cap so a hostile header cannot park the task for ever.
     */
    fun decide(
        attempt: Int,
        reason: String,
        policy: AutoResumePolicy,
        totalAttempts: Int = attempt,
        random: Random = Random.Default,
        retryAfterMillis: Long? = null,
    ): ResumeDecision {
        val kind = RunFailureClassifier.classify(reason)
        if (!policy.enabled) return ResumeDecision.Stop(kind, reason)
        if (!RunFailureClassifier.isContinuable(kind)) return ResumeDecision.Stop(kind, reason)
        if (totalAttempts >= policy.totalAttemptLimit.coerceAtLeast(1)) {
            return ResumeDecision.Stop(kind, reason)
        }
        if (attempt >= policy.maxAttempts.coerceAtLeast(0)) return ResumeDecision.Stop(kind, reason)
        val scheduled = backoffMillis(attempt, policy, random)
        val honored = retryAfterMillis
            ?.coerceIn(0L, policy.capDelayMillis.coerceAtLeast(0L))
            ?.takeIf { it > scheduled }
            ?: scheduled
        return ResumeDecision.Retry(
            attempt = attempt,
            delayMillis = honored,
            kind = kind,
        )
    }
}

/**
 * What the supervisor should do about a run that has produced nothing for a while.
 *
 * Silence is an ambiguous signal and the three outcomes exist to keep it that way:
 *
 *  - [HEALTHY] — nothing to report;
 *  - [THINKING] — the run is alive and working, the UI should say so;
 *  - [STALL] — the run is provably not working, so it must be continued or reported.
 */
enum class SilenceOutcome {
    HEALTHY,
    THINKING,
    STALL,
}

/**
 * The unit-testable core of the run watchdog.
 *
 * The watchdog used to decide on silence alone: `silence >= firstResponseMillis` meant "kill the
 * session". That is wrong for the exact case it was meant to protect. A reasoning model produces
 * **no** output while it thinks — sometimes for minutes — and a tool call produces no output
 * either. Killing on silence therefore killed healthy runs mid-thought, and the auto-recovery
 * restarted them from the beginning, so the task could never finish the thinking it needed to
 * answer. The observed symptom was a session that reported "no response for 77 s" and then
 * reconnected in a loop without ever answering.
 *
 * The rule here is deliberately narrow:
 *
 *  - A live child process is **proof of work**. While it exists, silence only produces a
 *    [SilenceOutcome.THINKING] status, and the run is given [AutoResumePolicy.liveProcessCeilingMillis]
 *    — many minutes, not seconds — before anything is broken.
 *  - A dead child process is proof of *nothing happening*. Then the phase budget applies as
 *    written, so a genuinely wedged run is continued promptly instead of waiting for the ceiling.
 *  - A tool that reported progress recently is always working, whatever the model is doing.
 *
 * Everything is expressed as a pure function of explicit arguments so the behaviour for a 77 s,
 * 120 s or 180 s pause can be asserted directly, without a clock or a real provider.
 */
object RunWatchdogPolicy {

    /** The notice published when the run is alive but has been quiet for a while. */
    const val THINKING_TITLE = "run_thinking_title"

    data class Assessment(
        val outcome: SilenceOutcome,
        val silenceMillis: Long,
        /** The silence at which the UI is told the run is thinking rather than silent. */
        val noticeMillis: Long,
        /** The silence at which a stall would be declared for the observed process state. */
        val limitMillis: Long,
        /** True when the limit came from the live-process ceiling rather than the phase budget. */
        val gatedByLiveProcess: Boolean,
    ) {
        val isStall: Boolean get() = outcome == SilenceOutcome.STALL
        val isThinking: Boolean get() = outcome == SilenceOutcome.THINKING
    }

    /**
     * Decides the outcome for [silenceMillis] of silence in [phase].
     *
     * [processAlive] must be the real state of the runtime child process, not the mere existence
     * of a session id: a session id outlives the process it promised.
     */
    fun assess(
        phase: RunPhase,
        toolActive: Boolean,
        silenceMillis: Long,
        policy: AutoResumePolicy,
        processAlive: Boolean,
        kind: AgentKind? = null,
    ): Assessment {
        val notice = policy.idleNoticeMillis.coerceAtLeast(1L)
        val phaseLimit = policy.phaseSilenceLimitMillis(phase, toolActive, kind)
        // A finished or failed phase has no liveness question left to answer.
        if (phase.isTerminal) {
            return Assessment(SilenceOutcome.HEALTHY, silenceMillis, notice, phaseLimit, false)
        }
        // A tool that is reporting progress is working, and a tool may be alive inside a provider
        // turn whose process is otherwise quiet: the grace window applies, never the phase budget.
        val ceiling = if (processAlive) {
            maxOf(policy.liveProcessCeilingMillis.coerceAtLeast(phaseLimit), phaseLimit)
        } else {
            phaseLimit
        }
        return when {
            silenceMillis >= ceiling -> Assessment(
                SilenceOutcome.STALL,
                silenceMillis,
                notice,
                ceiling,
                gatedByLiveProcess = processAlive,
            )
            // Alive and quiet: the model is thinking, so say that instead of showing an error.
            processAlive && silenceMillis >= minOf(phaseLimit, notice) -> Assessment(
                SilenceOutcome.THINKING,
                silenceMillis,
                notice,
                ceiling,
                gatedByLiveProcess = true,
            )
            !processAlive && silenceMillis >= notice -> Assessment(
                SilenceOutcome.THINKING,
                silenceMillis,
                notice,
                ceiling,
                gatedByLiveProcess = false,
            )
            else -> Assessment(
                SilenceOutcome.HEALTHY,
                silenceMillis,
                notice,
                ceiling,
                gatedByLiveProcess = processAlive,
            )
        }
    }
}

/**
 * Suppresses repeated, identical run-status lines.
 *
 * A reconnect that fails and retries produces the same "Connection lost … reconnecting" status
 * several times. Showing each one turns the single status surface into a wall of noise, so only a
 * change of state is reported; [reset] is called when a new run starts or the run ends.
 */
class RunStatusGate {
    private var lastKey: String? = null

    fun shouldEmit(title: String, detail: String): Boolean {
        val key = "$title\u0000$detail"
        if (key == lastKey) return false
        lastKey = key
        return true
    }

    /** True when nothing has been reported yet for the current run. */
    fun isEmpty(): Boolean = lastKey == null

    fun reset() {
        lastKey = null
    }
}

/**
 * Publishes the "still working" notice **once per phase**, not once per interval.
 *
 * The supervisor used to re-emit it every `idleNoticeMillis` with the silence in seconds, so the
 * number changed each time and the duplicate-suppression gate never matched. A single long phase
 * therefore appended a new line to the chat on every tick ("… 99 s", "… 189 s", …), which reads as
 * activity and buries the one line that matters. Liveness is a property of a phase, so the notice
 * belongs to a phase: it is emitted when the run first goes quiet in that phase and then stays
 * silent until the phase actually changes.
 */
class IdleNoticeGate {
    private var noticedPhase: RunPhase? = null

    /** True when this phase has not been announced yet and the run has been quiet long enough. */
    fun shouldEmit(phase: RunPhase, silenceMillis: Long, noticeMillis: Long): Boolean {
        if (silenceMillis < noticeMillis.coerceAtLeast(1L)) return false
        if (noticedPhase == phase) return false
        noticedPhase = phase
        return true
    }

    fun reset() {
        noticedPhase = null
    }
}

/**
 * Decides which session an event may be attributed to.
 *
 * Bridges are told to stop under `NonCancellable`, and their events reach the supervisor through
 * a buffered flow, so a terminal event from a session the user already replaced can be delivered
 * **after** the next run started. Without an owner the supervisor reads that late failure as the
 * new run's failure and continues it — which starts a second session for a task that is already
 * running, the "spinner that never ends" with two runtimes in the background.
 *
 * The rule is deliberately small:
 *
 *  - [beginRun] starts a new ownership generation and retires the previous session id;
 *  - [observeStarted] adopts the id a `SessionStarted` reported (a continuation rotates it);
 *  - [isOwned] accepts only the adopted id; anything else belongs to a session this run does
 *    not own, and is dropped;
 *  - [endRun] retires the current id so a duplicate terminal event can never run twice.
 *
 * There is no speculative "first event wins" adoption: every bridge announces `SessionStarted`
 * before it emits anything else, so an event that arrives while no session has been announced
 * is, by definition, left over from a session that was replaced.
 *
 * Ids are remembered in a bounded ring: a long task that reconnects dozens of times must not
 * grow this forever, and only recent ids can realistically be in flight.
 */
class RunSessionGuard(private val maxRetired: Int = 16) {

    private val retired = ArrayDeque<String>()

    private var current: String? = null

    private var run = 0L

    /** Starts a new run and returns its ownership generation. */
    fun beginRun(): Long = synchronized(this) {
        current?.let(::retireLocked)
        current = null
        run += 1
        run
    }

    /** Ends the run, retiring the session so its late terminal event is not replayed. */
    fun endRun() = synchronized(this) {
        current?.let(::retireLocked)
        current = null
    }

    /** Adopts the session a `SessionStarted` announced, rotating away an older one. */
    fun observeStarted(sessionId: String) {
        if (sessionId.isBlank()) return
        synchronized(this) {
            current?.let { previous -> if (previous != sessionId) retireLocked(previous) }
            retired.remove(sessionId)
            current = sessionId
        }
    }

    /**
     * True when an event carrying [sessionId] belongs to the live run.
     *
     * A blank id is accepted: the supervisor emits host-generated status lines that carry no
     * session, so they cannot be stale. Any non-blank id must be the one this run announced.
     */
    fun isOwned(sessionId: String): Boolean {
        if (sessionId.isBlank()) return true
        return synchronized(this) { current != null && current == sessionId }
    }

    /** The session currently owned, or null when the run has not announced one yet. */
    fun currentSessionId(): String? = synchronized(this) { current }

    /** Bumped by [beginRun]; lets callers tag logs with the run they belong to. */
    fun currentRunId(): Long = synchronized(this) { run }

    fun isRetired(sessionId: String): Boolean = synchronized(this) { sessionId in retired }

    private fun retireLocked(sessionId: String) {
        if (sessionId.isBlank() || sessionId in retired) return
        retired.addLast(sessionId)
        while (retired.size > maxRetired.coerceAtLeast(1)) retired.removeFirst()
    }
}
