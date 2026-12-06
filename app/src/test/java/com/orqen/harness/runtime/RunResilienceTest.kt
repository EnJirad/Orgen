package com.orqen.harness.runtime

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The resume supervisor decides whether a run continues or is reported.
 *
 * These tests pin the two behaviours that matter: a temporary problem never ends the task,
 * and a problem retrying cannot fix never loops.
 */
class RunResilienceTest {

    private val policy = AutoResumePolicy(
        enabled = true,
        maxAttempts = 3,
        baseDelayMillis = 1_000L,
        capDelayMillis = 10_000L,
        waitForNetwork = true,
        maxNetworkWaitMillis = 1_000L,
    )

    // ------------------------------------------------------------- classifying

    @Test
    fun `a dropped connection is recoverable`() {
        assertEquals(RunFailureKind.TRANSIENT, RunFailureClassifier.classify("read ECONNRESET"))
        assertEquals(RunFailureKind.TRANSIENT, RunFailureClassifier.classify("socket hang up"))
        assertEquals(RunFailureKind.TRANSIENT, RunFailureClassifier.classify("The request timed out"))
    }

    @Test
    fun `a cli exit is recoverable`() {
        // The CLI exits non-zero when it hits its own turn cap, which must continue the task
        // rather than ending it.
        assertEquals(
            RunFailureKind.TRANSIENT,
            RunFailureClassifier.classify("Claude Code stopped with exit code 1"),
        )
    }

    @Test
    fun `rate limits are recoverable but a rejected key is not`() {
        assertEquals(RunFailureKind.TRANSIENT, RunFailureClassifier.classify("HTTP 429: rate limit"))
        assertEquals(RunFailureKind.AUTHENTICATION, RunFailureClassifier.classify("HTTP 401 Unauthorized"))
        assertEquals(
            RunFailureKind.AUTHENTICATION,
            RunFailureClassifier.classify("The provider rejected the saved API key."),
        )
    }

    @Test
    fun `an explicit stop is never resumed`() {
        assertEquals(RunFailureKind.USER_CANCELLED, RunFailureClassifier.classify("Stopped by user"))
        val decision = RunRetryPolicy.decide(0, "Stopped by user", policy)
        assertTrue(decision is ResumeDecision.Stop)
    }

    @Test
    fun `a broken runtime is not resumed`() {
        assertEquals(
            RunFailureKind.CONFIGURATION,
            RunFailureClassifier.classify("Runtime verification failed. Nothing unverified was executed."),
        )
        assertEquals(
            RunFailureKind.CONFIGURATION,
            RunFailureClassifier.classify("The real Claude Code runtime could not start."),
        )
    }

    @Test
    fun `an unknown reason still continues, because most stops are recoverable`() {
        assertEquals(RunFailureKind.UNKNOWN, RunFailureClassifier.classify("something odd happened"))
        assertEquals(RunFailureKind.UNKNOWN, RunFailureClassifier.classify(""))
        // An unrecognised message used to end the task outright. Continuing, with the work
        // already done handed back to the agent, is what actually finishes the job.
        assertTrue(RunRetryPolicy.decide(0, "something odd happened", policy) is ResumeDecision.Retry)
    }

    @Test
    fun `the absolute ceiling still ends a run that keeps limping`() {
        val decision = RunRetryPolicy.decide(
            attempt = 0,
            reason = "something odd happened",
            policy = policy.copy(totalAttemptLimit = 40),
            totalAttempts = 40,
        )
        assertTrue(decision is ResumeDecision.Stop)
    }

    @Test
    fun `progress buys a fresh consecutive budget`() {
        // A long but moving task is never cut off: stall eight times in a row and the task is
        // reported, but one more continuation resets the counter and it carries on.
        val long = policy.copy(maxAttempts = 8)
        assertTrue(RunRetryPolicy.decide(7, "timeout", long) is ResumeDecision.Retry)
        assertTrue(RunRetryPolicy.decide(8, "timeout", long) is ResumeDecision.Stop)
    }

    // ---------------------------------------------------------------- deciding

    @Test
    fun `a transient failure retries until the budget runs out`() {
        assertTrue(RunRetryPolicy.decide(0, "timeout", policy) is ResumeDecision.Retry)
        assertTrue(RunRetryPolicy.decide(2, "timeout", policy) is ResumeDecision.Retry)
        val exhausted = RunRetryPolicy.decide(3, "timeout", policy)
        assertTrue(exhausted is ResumeDecision.Stop)
    }

    @Test
    fun `disabling the setting stops every retry`() {
        val disabled = policy.copy(enabled = false)
        assertTrue(RunRetryPolicy.decide(0, "timeout", disabled) is ResumeDecision.Stop)
    }

    @Test
    fun `a zero budget never retries`() {
        val noBudget = policy.copy(maxAttempts = 0)
        assertTrue(RunRetryPolicy.decide(0, "timeout", noBudget) is ResumeDecision.Stop)
    }

    // ---------------------------------------------------------------- backoff

    @Test
    fun `the first retry is immediate`() {
        assertEquals(0L, RunRetryPolicy.backoffMillis(0, policy, Random(7)))
        val first = RunRetryPolicy.decide(0, "connection reset", policy) as ResumeDecision.Retry
        assertEquals(0L, first.delayMillis)
    }

    @Test
    fun `the documented ladder is used before exponential growth`() {
        val fixed = Random(7)
        assertEquals(0L, RunRetryPolicy.backoffMillis(0, policy, fixed))
        // 1s, 2s, 4s, 8s, plus at most a quarter jitter.
        assertTrue(RunRetryPolicy.backoffMillis(1, policy, fixed) in 1_000L..1_250L)
        assertTrue(RunRetryPolicy.backoffMillis(2, policy, fixed) in 2_000L..2_500L)
        assertTrue(RunRetryPolicy.backoffMillis(3, policy, fixed) in 4_000L..5_000L)
        assertTrue(RunRetryPolicy.backoffMillis(4, policy, fixed) in 8_000L..10_000L)
    }

    @Test
    fun `backoff never passes the cap`() {
        val fixed = Random(7)
        for (attempt in 0..16) {
            val delay = RunRetryPolicy.backoffMillis(attempt, policy, fixed)
            assertTrue("attempt=$attempt delay=$delay", delay in 0..policy.capDelayMillis)
        }
    }

    @Test
    fun `a provider retry-after is honored but still bounded`() {
        val decision = RunRetryPolicy.decide(
            attempt = 1,
            reason = "http 429 too many requests",
            policy = policy,
            retryAfterMillis = 6_000L,
        ) as ResumeDecision.Retry
        assertEquals(6_000L, decision.delayMillis)

        val hostile = RunRetryPolicy.decide(
            attempt = 1,
            reason = "http 429 too many requests",
            policy = policy,
            retryAfterMillis = 9_999_999L,
        ) as ResumeDecision.Retry
        assertEquals(policy.capDelayMillis, hostile.delayMillis)
    }

    @Test
    fun `jitter stays inside the cap`() {
        repeat(50) { seed ->
            val delay = RunRetryPolicy.backoffMillis(4, policy, Random(seed))
            assertTrue("seed=$seed delay=$delay", delay <= policy.capDelayMillis)
            assertTrue(delay > 0)
        }
    }

    // ------------------------------------------------------- status card

    @Test
    fun `a repeated reconnect status is not reported twice`() {
        val gate = RunStatusGate()
        assertTrue(gate.isEmpty())
        assertTrue(gate.shouldEmit("Connection lost", "connection reset"))
        // The same retry failing the same way must not add another line to the card.
        assertFalse(gate.shouldEmit("Connection lost", "connection reset"))
        assertFalse(gate.shouldEmit("Connection lost", "connection reset"))
        // A different cause is real news.
        assertTrue(gate.shouldEmit("Connection lost", "timeout"))
        assertFalse(gate.isEmpty())
    }

    @Test
    fun `a new run reports the same status again`() {
        val gate = RunStatusGate()
        assertTrue(gate.shouldEmit("Connection lost", "connection reset"))
        gate.reset()
        assertTrue(gate.isEmpty())
        assertTrue(gate.shouldEmit("Connection lost", "connection reset"))
    }

    @Test
    fun `title and detail pair decides uniqueness`() {
        val gate = RunStatusGate()
        assertTrue(gate.shouldEmit("Reconnecting", "attempt 1"))
        assertTrue(gate.shouldEmit("Reconnected", "attempt 1"))
        assertFalse(gate.shouldEmit("Reconnected", "attempt 1"))
    }

    @Test
    fun `the default policy continues a dropped run`() {
        val defaults = AutoResumePolicy()
        assertTrue(defaults.enabled)
        assertTrue(defaults.waitForNetwork)
        assertTrue(defaults.maxAttempts >= 3)
        assertFalse(RunRetryPolicy.decide(0, "connection reset", defaults) is ResumeDecision.Stop)
    }

    // ---------------------------------------------------------- session ownership

    @Test
    fun `only the announced session owns the live run`() {
        val guard = RunSessionGuard()
        guard.beginRun()
        guard.observeStarted("session-a")

        assertTrue(guard.isOwned("session-a"))
        assertFalse(guard.isOwned("session-b"))
    }

    @Test
    fun `a late event from a replaced session is refused`() {
        // The concrete freeze: run 1's socket fails *after* run 2 started. Without ownership
        // that stale failure is read as run 2's, which schedules a second resume for a task
        // that is already working.
        val guard = RunSessionGuard()
        guard.beginRun()
        guard.observeStarted("old-session")
        guard.beginRun()
        guard.observeStarted("new-session")

        assertFalse(guard.isOwned("old-session"))
        assertTrue(guard.isOwned("new-session"))
        assertTrue(guard.isRetired("old-session"))
    }

    @Test
    fun `a newer SessionStarted rotates ownership`() {
        // A continuation (retry or interjection) starts a new session without starting a new
        // run, so the announcement is what moves ownership forward.
        val guard = RunSessionGuard()
        guard.beginRun()
        guard.observeStarted("first")
        guard.observeStarted("second")

        assertFalse(guard.isOwned("first"))
        assertTrue(guard.isOwned("second"))
        assertEquals("second", guard.currentSessionId())
    }

    @Test
    fun `a duplicate terminal event is not replayed`() {
        // A bridge can report both its own failure and the CLI exit for one session. The first
        // ends the run; the duplicate must not start another retry or a second summary.
        val guard = RunSessionGuard()
        guard.beginRun()
        guard.observeStarted("session-a")
        guard.endRun()

        assertFalse(guard.isOwned("session-a"))
        assertTrue(guard.isRetired("session-a"))
        assertNull(guard.currentSessionId())
    }

    @Test
    fun `host status lines without a session are always accepted`() {
        // Status lines are emitted by the supervisor itself and carry no session id, so they
        // must never be mistaken for a stale event.
        val guard = RunSessionGuard()
        guard.beginRun()
        guard.observeStarted("session-a")

        assertTrue(guard.isOwned(""))
    }

    @Test
    fun `an event before the session is announced is not adopted`() {
        // Every bridge announces SessionStarted before anything else, so an event that arrives
        // while nothing has been announced belongs to a session that was replaced.
        val guard = RunSessionGuard()
        guard.beginRun()

        assertFalse(guard.isOwned("unannounced"))
        assertNull(guard.currentSessionId())
    }

    @Test
    fun `each run gets its own generation`() {
        val guard = RunSessionGuard()
        val first = guard.beginRun()
        val second = guard.beginRun()

        assertTrue(second > first)
        assertEquals(second, guard.currentRunId())
    }

    @Test
    fun `retired sessions are remembered only for a bounded time`() {
        // A long task reconnects many times; the memory of retired ids must not grow forever.
        val guard = RunSessionGuard(maxRetired = 2)
        guard.beginRun()
        listOf("s1", "s2", "s3").forEach { id ->
            guard.observeStarted(id)
            guard.endRun()
            guard.beginRun()
        }

        assertTrue(guard.isRetired("s3"))
        assertFalse(guard.isRetired("s1"))
    }

    // ------------------------------------------------------- startup timeout

    @Test
    fun `a session that never announced itself is broken sooner than an idle one`() {
        // A run that never produced a single event is a startup that failed, not a long tool.
        val wide = AutoResumePolicy(startupTimeoutMillis = 180_000L, idleTimeoutMillis = 720_000L)

        assertEquals(180_000L, wide.silenceLimitMillis(sessionAnnounced = false))
        assertEquals(720_000L, wide.silenceLimitMillis(sessionAnnounced = true))
    }

    @Test
    fun `startup may never outlive the idle ceiling`() {
        // A policy that lowers the idle window also lowers startup, or the shorter setting
        // would silently stop applying to the first phase of every run.
        val tight = AutoResumePolicy(startupTimeoutMillis = 900_000L, idleTimeoutMillis = 300_000L)

        assertEquals(300_000L, tight.silenceLimitMillis(sessionAnnounced = false))
    }

    @Test
    fun `a nonsensical startup budget still breaks the run`() {
        assertEquals(1L, AutoResumePolicy(startupTimeoutMillis = 0L, idleTimeoutMillis = 720_000L).silenceLimitMillis(false))
        assertEquals(1L, AutoResumePolicy(startupTimeoutMillis = -5_000L, idleTimeoutMillis = 720_000L).silenceLimitMillis(false))
    }

    @Test
    fun `the default startup bound is below the default idle bound`() {
        val defaults = AutoResumePolicy()

        assertTrue(defaults.startupTimeoutMillis > 0L)
        assertTrue(defaults.startupTimeoutMillis < defaults.idleTimeoutMillis)
        assertEquals(defaults.startupTimeoutMillis, defaults.silenceLimitMillis(sessionAnnounced = false))
    }

    // ---------------------------------------------------------- offline gate

    @Test
    fun `an offline continuation waits for the network`() {
        assertTrue(ResumeGate.shouldWaitForNetwork(policy, online = false))
    }

    @Test
    fun `an online continuation starts at once`() {
        assertFalse(ResumeGate.shouldWaitForNetwork(policy, online = true))
    }

    @Test
    fun `a policy that does not wait starts even while offline`() {
        val impatient = policy.copy(waitForNetwork = false)

        assertFalse(ResumeGate.shouldWaitForNetwork(impatient, online = false))
    }

    @Test
    fun `the network wait is always bounded`() {
        assertEquals(1_000L, ResumeGate.networkWaitBudgetMillis(policy))
        // A negative window would mean "wait for ever"; it must collapse to "do not wait".
        assertEquals(0L, ResumeGate.networkWaitBudgetMillis(policy.copy(maxNetworkWaitMillis = -1L)))
    }

    @Test
    fun `a run that goes offline and comes back continues without another wait`() {
        // The gate is a pure predicate over the current connectivity, so the offline wait ends the
        // moment the availability event arrives: no extra backoff is stacked on top of it.
        var online = false
        assertTrue("While offline the continuation must hold", ResumeGate.shouldWaitForNetwork(policy, online))
        repeat(3) {
            assertTrue(ResumeGate.shouldWaitForNetwork(policy, online))
        }

        online = true

        assertFalse(
            "The first attempt after the network returns must start immediately",
            ResumeGate.shouldWaitForNetwork(policy, online),
        )
    }

    @Test
    fun `an offline wait never consumes the retry budget on its own`() {
        // Waiting for the network is not a failed attempt: the ladder still starts at 0 ms when the
        // connection returns, so the run does not arrive already exhausted.
        val firstAfterOnline = RunRetryPolicy.decide(
            attempt = 0,
            reason = "connection reset by peer",
            policy = policy,
            totalAttempts = 1,
        )

        assertTrue(firstAfterOnline is ResumeDecision.Retry)
        assertEquals(0L, (firstAfterOnline as ResumeDecision.Retry).delayMillis)
    }

    // ------------------------------------------------------------- cancelling

    @Test
    fun `a stop that arrives between attempts ends the run instead of retrying`() {
        // The supervisor treats an explicit stop as final at every attempt, not only the first.
        listOf(0, 1, 2, 7).forEach { attempt ->
            val decision = RunRetryPolicy.decide(
                attempt = attempt,
                reason = "Stopped by user",
                policy = policy,
                totalAttempts = attempt,
            )
            assertTrue("attempt $attempt retried a user stop", decision is ResumeDecision.Stop)
            assertEquals(RunFailureKind.USER_CANCELLED, (decision as ResumeDecision.Stop).kind)
        }
    }
}
