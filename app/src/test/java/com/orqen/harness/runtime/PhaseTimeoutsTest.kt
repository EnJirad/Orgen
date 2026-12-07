package com.orqen.harness.runtime

import com.orqen.harness.model.RunPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the per-phase silence budgets.
 *
 * The old design had one long window for everything: a dead socket looked busy for twelve
 * minutes, and a Gradle build was at risk of being killed by a timeout meant for a stuck
 * provider. These tests pin the properties that make the two distinguishable.
 */
class PhaseTimeoutsTest {

    private val policy = AutoResumePolicy()

    @Test
    fun connectTimeoutIsFarShorterThanTheIdleWindow() {
        val connect = policy.phaseSilenceLimitMillis(RunPhase.CONNECTING_PROVIDER)

        assertEquals(30_000L, connect)
        // The regression: a connection that never establishes must not look busy for 12 minutes.
        assertTrue(connect < policy.silenceLimitMillis(sessionAnnounced = true))
    }

    @Test
    fun eachPhaseHasItsOwnBudget() {
        val timeouts = PhaseTimeouts()

        assertEquals(timeouts.preparationTimeoutMillis, timeouts.limitMillis(RunPhase.PREPARING_RUNTIME))
        assertEquals(timeouts.runtimeStartupMillis, timeouts.limitMillis(RunPhase.STARTING_PROCESS))
        assertEquals(timeouts.connectTimeoutMillis, timeouts.limitMillis(RunPhase.CONNECTING_PROVIDER))
        assertEquals(timeouts.firstResponseMillis, timeouts.limitMillis(RunPhase.WAITING_FIRST_RESPONSE))
        assertEquals(timeouts.streamInactivityMillis, timeouts.limitMillis(RunPhase.STREAMING))
        assertEquals(timeouts.toolActivityGraceMillis, timeouts.limitMillis(RunPhase.EXECUTING_TOOL))
    }

    @Test
    fun waitingForTheFirstResponseIsNotAnIdleWait() {
        // SessionStarted used to be treated as connected, which opened a 12-minute window in
        // which a request that never reached the provider looked like normal work.
        val firstResponse = policy.phaseSilenceLimitMillis(RunPhase.WAITING_FIRST_RESPONSE)

        // Five minutes, not sixty seconds: a reasoning model is silent while it thinks, and
        // killing it at one minute restarted the same thought over and over.
        assertEquals(300_000L, firstResponse)
        assertTrue(firstResponse < policy.silenceLimitMillis(sessionAnnounced = true))
    }

    @Test
    fun aReasoningModelIsNotKilledWhileItThinks() {
        // The reported regression: a session that had produced nothing for 77 s was torn down,
        // although the model was simply thinking. Every such run had to be restarted, so the
        // answer never arrived.
        val timeouts = PhaseTimeouts()

        assertTrue(timeouts.firstResponseMillis >= 5 * 60_000L)
        assertTrue(timeouts.streamInactivityMillis >= 5 * 60_000L)
    }

    @Test
    fun providerBudgetsAreTunableAndNeverNarrowTheBaseline() {
        val baseline = PhaseTimeouts()

        com.orqen.harness.model.AgentKind.entries.forEach { kind ->
            val tuned = baseline.forProvider(kind)
            // A provider may widen the wait, never silently shorten it below the baseline.
            assertTrue(kind.name, tuned.firstResponseMillis >= baseline.firstResponseMillis)
            assertTrue(kind.name, tuned.streamInactivityMillis >= baseline.streamInactivityMillis)
            // Everything that is not a provider pause stays exactly as configured.
            assertEquals(kind.name, baseline.connectTimeoutMillis, tuned.connectTimeoutMillis)
            assertEquals(kind.name, baseline.runtimeStartupMillis, tuned.runtimeStartupMillis)
        }
        // DeepSeek's reasoner streams a long reasoning block before its first visible token.
        assertTrue(
            baseline.forProvider(com.orqen.harness.model.AgentKind.DEEPSEEK_HARNESS).firstResponseMillis >
                baseline.firstResponseMillis,
        )
    }

    @Test
    fun thePolicyApplyTheProviderBudgetWhenTheKindIsKnown() {
        val deepSeek = policy.phaseSilenceLimitMillis(
            RunPhase.WAITING_FIRST_RESPONSE,
            kind = com.orqen.harness.model.AgentKind.DEEPSEEK_HARNESS,
        )

        assertTrue(deepSeek > policy.phaseSilenceLimitMillis(RunPhase.WAITING_FIRST_RESPONSE))
    }

    @Test
    fun aRunningToolGetsAGenerousBudget() {
        val tool = policy.phaseSilenceLimitMillis(RunPhase.EXECUTING_TOOL)

        // Gradle, npm install and long Bash commands are silent by nature.
        assertEquals(900_000L, tool)
        assertTrue(tool > policy.phaseSilenceLimitMillis(RunPhase.STREAMING))
    }

    @Test
    fun streamingPhaseUsesTheStreamBudgetEvenWhenAToolIsReportedActive() {
        assertEquals(300_000L, policy.phaseSilenceLimitMillis(RunPhase.STREAMING, toolActive = false))
        // A tool that is still running keeps the long budget.
        assertEquals(900_000L, policy.phaseSilenceLimitMillis(RunPhase.STREAMING, toolActive = true))
    }

    @Test
    fun terminalPhasesNeverAccumulateSilence() {
        // Zero would mean "always expired"; the contract is a positive floor instead.
        assertTrue(policy.phaseSilenceLimitMillis(RunPhase.COMPLETED) >= 1L)
        assertTrue(policy.phaseSilenceLimitMillis(RunPhase.FAILED) >= 1L)
        assertTrue(PhaseTimeouts().limitMillis(RunPhase.COMPLETED) >= 1L)
    }

    @Test
    fun recoveryCycleHasaCeilingSoASpinnerAlwaysEnds() {
        val deadline = policy.recoveryCycleDeadlineMillis()

        assertTrue(deadline in 1..policy.idleTimeoutMillis)
        assertEquals(900_000L, PhaseTimeouts().recoveryCycleDeadlineMillis)
    }

    @Test
    fun anAnnouncedSessionIsJudgedByTheIdleWindow() {
        assertEquals(policy.idleTimeoutMillis, policy.silenceLimitMillis(sessionAnnounced = true))
        // A session that never announced itself is judged by the much shorter startup budget.
        assertEquals(policy.startupTimeoutMillis, policy.silenceLimitMillis(sessionAnnounced = false))
        assertTrue(policy.silenceLimitMillis(sessionAnnounced = false) < policy.silenceLimitMillis(true))
    }

    @Test
    fun phaseDescriptionsNameTheRealStep() {
        val timeouts = PhaseTimeouts()

        assertTrue(timeouts.describe(RunPhase.PREPARING_RUNTIME).contains("workspace"))
        assertTrue(timeouts.describe(RunPhase.CONNECTING_PROVIDER).contains("provider"))
        assertTrue(timeouts.describe(RunPhase.EXECUTING_TOOL).contains("tool"))
    }

    @Test
    fun onlyProviderEvidencePhasesMayClaimThinking() {
        assertFalse(RunPhase.PREPARING_RUNTIME.hasProviderEvidence)
        assertFalse(RunPhase.STARTING_PROCESS.hasProviderEvidence)
        assertFalse(RunPhase.CONNECTING_PROVIDER.hasProviderEvidence)
        assertFalse(RunPhase.WAITING_FIRST_RESPONSE.hasProviderEvidence)
        assertFalse(RunPhase.RECOVERING.hasProviderEvidence)
        assertTrue(RunPhase.STREAMING.hasProviderEvidence)
        assertTrue(RunPhase.EXECUTING_TOOL.hasProviderEvidence)
        assertTrue(RunPhase.COMPLETED.hasProviderEvidence)
    }

    @Test
    fun retryLadderStartsImmediatelyAndThenBacksOff() {
        // The first reconnect must be immediate: waiting a second before retrying is what made
        // a transient failure feel like a frozen screen.
        assertEquals(0L, RunRetryPolicy.backoffMillis(0, policy, kotlin.random.Random(1)))
        assertTrue(RunRetryPolicy.backoffMillis(1, policy, KOTLIN_RANDOM) >= 1_000L)
        assertTrue(RunRetryPolicy.backoffMillis(2, policy, KOTLIN_RANDOM) >= 2_000L)
        assertTrue(RunRetryPolicy.backoffMillis(3, policy, KOTLIN_RANDOM) >= 4_000L)
    }

    @Test
    fun retryAfterSecondsIsHonouredAndCappedByThePolicy() {
        val message = "429 Too Many Requests. Retry-After: 30"

        assertEquals(30_000L, RetryAfter.parseMillis(message))
        // A hint below the cap is used exactly as given.
        assertEquals(30_000L, RetryAfter.honoredMillis(message, policy))

        // Never above the policy cap, so a hostile header cannot park the task for an hour.
        val longHint = "rate limited, Retry-After: 3600"
        assertEquals(3_600_000L, RetryAfter.parseMillis(longHint))
        assertEquals(policy.capDelayMillis, RetryAfter.honoredMillis(longHint, policy))
    }

    @Test
    fun retryAfterWithoutAHintIsNull() {
        assertNull(RetryAfter.parseMillis("provider returned 500"))
        assertNull(RetryAfter.parseMillis(""))
        assertNull(RetryAfter.honoredMillis("stopped by user", policy))
    }

    @Test
    fun retryAfterDateInThePastMeansWaitNoLonger() {
        val past = "Retry-After: Wed, 21 Oct 2015 07:28:00 GMT"

        assertEquals(0L, RetryAfter.parseMillis(past))
    }

    private companion object {
        val KOTLIN_RANDOM = kotlin.random.Random(7)
    }
}
