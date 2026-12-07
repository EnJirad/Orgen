package com.orqen.harness.runtime

import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.RunPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the run watchdog.
 *
 * These pin the bug that made the assistant unusable: a session was torn down after a short
 * pause in provider output, and the user was shown "no response for 77 s" while the model was
 * still thinking. Because auto-recovery restarted the session from the beginning, the model
 * could never finish the thought that would have produced the answer.
 *
 * The pause lengths below (77 s, 120 s, 180 s) are the ones that were observed in the report.
 */
class RunWatchdogPolicyTest {

    private val policy = AutoResumePolicy()

    /** The silence a healthy reasoning model is allowed to produce, per the report. */
    private val observedPauses = listOf(77_000L, 120_000L, 180_000L)

    @Test
    fun aThinkingModelIsNeverTreatedAsAStallWhileItsProcessIsAlive() {
        observedPauses.forEach { pause ->
            val assessment = RunWatchdogPolicy.assess(
                phase = RunPhase.WAITING_FIRST_RESPONSE,
                toolActive = false,
                silenceMillis = pause,
                policy = policy,
                processAlive = true,
            )

            assertFalse("a ${pause}ms pause must not stall a live session", assessment.isStall)
        }
    }

    @Test
    fun aThinkingModelStillReportsThatItIsWorking() {
        // The user must see "still working", never an error or a timeout, while the model thinks.
        val assessment = RunWatchdogPolicy.assess(
            phase = RunPhase.WAITING_FIRST_RESPONSE,
            toolActive = false,
            silenceMillis = 120_000L,
            policy = policy,
            processAlive = true,
        )

        assertTrue(assessment.isThinking)
        assertEquals(SilenceOutcome.THINKING, assessment.outcome)
    }

    @Test
    fun aLiveSessionIsGivenTheLongCeilingBeforeAnythingIsBroken() {
        val atLimit = RunWatchdogPolicy.assess(
            phase = RunPhase.WAITING_FIRST_RESPONSE,
            toolActive = false,
            silenceMillis = policy.liveProcessCeilingMillis,
            policy = policy,
            processAlive = true,
        )

        assertEquals(SilenceOutcome.STALL, atLimit.outcome)
        assertTrue(atLimit.gatedByLiveProcess)
    }

    @Test
    fun aDeadProcessIsStalledAtThePhaseBudgetNotTheCeiling() {
        // A dead child is proof nothing is happening, so waiting the full live ceiling would only
        // delay a recovery the run already needs.
        val atPhaseBudget = RunWatchdogPolicy.assess(
            phase = RunPhase.WAITING_FIRST_RESPONSE,
            toolActive = false,
            silenceMillis = 300_000L,
            policy = policy,
            processAlive = false,
        )

        assertEquals(SilenceOutcome.STALL, atPhaseBudget.outcome)
        assertFalse(atPhaseBudget.gatedByLiveProcess)
    }

    @Test
    fun aDeadProcessBelowItsBudgetIsOnlyAWarningNotAKill() {
        val early = RunWatchdogPolicy.assess(
            phase = RunPhase.CONNECTING_PROVIDER,
            toolActive = false,
            silenceMillis = 10_000L,
            policy = policy,
            processAlive = false,
        )

        assertEquals(SilenceOutcome.HEALTHY, early.outcome)
    }

    @Test
    fun aReasoningProviderGetsAWiderFirstResponseWindowThanTheDefault() {
        val default = RunWatchdogPolicy.assess(
            phase = RunPhase.WAITING_FIRST_RESPONSE,
            toolActive = false,
            silenceMillis = 320_000L,
            policy = policy,
            processAlive = false,
        )
        val deepSeek = RunWatchdogPolicy.assess(
            phase = RunPhase.WAITING_FIRST_RESPONSE,
            toolActive = false,
            silenceMillis = 320_000L,
            policy = policy,
            processAlive = false,
            kind = AgentKind.DEEPSEEK_HARNESS,
        )

        assertEquals(SilenceOutcome.STALL, default.outcome)
        // The same pause is still inside DeepSeek's wider first-response budget.
        assertFalse(deepSeek.isStall)
    }

    @Test
    fun aRunningToolIsNeverKilledForABusyProvider() {
        // Gradle and npm are silent by nature; the tool budget is the one that applies.
        val assessment = RunWatchdogPolicy.assess(
            phase = RunPhase.EXECUTING_TOOL,
            toolActive = true,
            silenceMillis = 400_000L,
            policy = policy,
            processAlive = true,
        )

        assertFalse(assessment.isStall)
    }

    @Test
    fun terminalPhasesAreNotWatched() {
        listOf(RunPhase.COMPLETED, RunPhase.FAILED).forEach { phase ->
            val assessment = RunWatchdogPolicy.assess(
                phase = phase,
                toolActive = false,
                silenceMillis = 10_000_000L,
                policy = policy,
                processAlive = false,
            )

            assertEquals(phase.name, SilenceOutcome.HEALTHY, assessment.outcome)
        }
    }

    @Test
    fun aStreamThatStopsMidAnswerIsContinuedNotRestartedAsAnError() {
        // A dropped stream is transient: the same task continues with the text it already has.
        val decision = RunRetryPolicy.decide(
            attempt = 0,
            reason = "stream interrupted: connection reset by peer",
            policy = policy,
            totalAttempts = 0,
            random = kotlin.random.Random(3),
        )

        assertTrue(decision is ResumeDecision.Retry)
        assertEquals(RunFailureKind.TRANSIENT, (decision as ResumeDecision.Retry).kind)
        // The first reconnect is immediate, so a blip is invisible to the user.
        assertEquals(0L, decision.delayMillis)
    }

    @Test
    fun aStalledSessionIsRecoverableRatherThanFatal() {
        val decision = RunRetryPolicy.decide(
            attempt = 1,
            reason = STALLED_RUN_REASON,
            policy = policy,
            totalAttempts = 1,
            random = kotlin.random.Random(3),
        )

        assertTrue(decision is ResumeDecision.Retry)
        assertEquals(RunFailureKind.TRANSIENT, (decision as ResumeDecision.Retry).kind)
    }

    @Test
    fun aRejectedCredentialIsReportedInsteadOfLoopedForever() {
        // Recovery must not spin on a key that cannot work: the user needs the real cause.
        val decision = RunRetryPolicy.decide(
            attempt = 0,
            reason = "HTTP 401 Unauthorized: invalid api key",
            policy = policy,
        )

        assertTrue(decision is ResumeDecision.Stop)
        assertEquals(RunFailureKind.AUTHENTICATION, (decision as ResumeDecision.Stop).kind)
    }

    @Test
    fun aRateLimitIsRetriedOnlyAfterTheProviderAllowssIt() {
        val decision = RunRetryPolicy.decide(
            attempt = 0,
            reason = "HTTP 429 too many requests",
            policy = policy,
            retryAfterMillis = 20_000L,
        )

        val retry = decision as ResumeDecision.Retry
        assertEquals(RunFailureKind.TRANSIENT, retry.kind)
        assertTrue("the provider's hint must be honoured", retry.delayMillis >= 20_000L)
    }
}
