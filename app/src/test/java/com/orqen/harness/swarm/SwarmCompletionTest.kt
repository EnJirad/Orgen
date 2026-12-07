package com.orqen.harness.swarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for the final-completion policy and per-worker recovery.
 *
 * Both exist to stop a swarm from lying to its user: one must not call a run complete because a
 * single worker finished, and one must not leave a broken worker spinning for ever.
 */
class SwarmCompletionTest {

    private fun fullEvidence() = SwarmCompletionEvidence(
        requiredTasksCompleted = true,
        codeIntegrated = true,
        conflictsResolved = true,
        testsPassed = true,
        gitPushed = true,
        githubActionsBuildPassed = true,
        apkArtifactAvailable = true,
        producedCodeChanges = true,
    )

    @Test
    fun `a run only completes when every required step has evidence`() {
        val verdict = SwarmCompletionPolicy.verdict(fullEvidence(), hasAnySuccess = true)

        assertEquals(SwarmRunVerdict.COMPLETED, verdict)
        assertTrue(verdict.isSuccess)
    }

    @Test
    fun `one worker finishing is not the team finishing`() {
        // The classic false success: work happened, but the integration never ran.
        val evidence = fullEvidence().copy(codeIntegrated = false)

        val verdict = SwarmCompletionPolicy.verdict(evidence, hasAnySuccess = true)

        assertEquals(SwarmRunVerdict.PARTIAL_SUCCESS, verdict)
        assertFalse(verdict.isSuccess)
    }

    @Test
    fun `a missing APK artifact downgrades an otherwise complete coding run`() {
        val evidence = fullEvidence().copy(apkArtifactAvailable = false)

        assertEquals(SwarmRunVerdict.PARTIAL_SUCCESS, SwarmCompletionPolicy.verdict(evidence, hasAnySuccess = true))
    }

    @Test
    fun `a run that produced nothing usable has failed`() {
        val verdict = SwarmCompletionPolicy.verdict(
            SwarmCompletionEvidence(),
            hasAnySuccess = false,
        )

        assertEquals(SwarmRunVerdict.FAILED, verdict)
    }

    @Test
    fun `a cancellation is never reported as a failure`() {
        val verdict = SwarmCompletionPolicy.verdict(
            SwarmCompletionEvidence(),
            hasAnySuccess = true,
            cancelled = true,
        )

        assertEquals(SwarmRunVerdict.CANCELLED, verdict)
    }

    @Test
    fun `a chat-only run is not held to coding integration requirements`() {
        // A planning team cannot push code, so demanding a push would mark every plan as partial.
        val evidence = SwarmCompletionEvidence(
            requiredTasksCompleted = true,
            codeIntegrated = true,
            conflictsResolved = true,
            producedCodeChanges = false,
        )

        assertEquals(
            SwarmRunVerdict.COMPLETED,
            SwarmCompletionPolicy.verdict(evidence, hasAnySuccess = true, coding = false),
        )
        assertEquals(
            SwarmRunVerdict.PARTIAL_SUCCESS,
            SwarmCompletionPolicy.verdict(evidence, hasAnySuccess = true, coding = true),
        )
    }

    @Test
    fun `gaps name every missing step so the summary is actionable`() {
        val gaps = SwarmCompletionEvidence(requiredTasksCompleted = true).requiredGaps(coding = true)

        assertTrue(gaps.any { it.contains("integrated") })
        assertTrue(gaps.any { it.contains("pushed") })
        assertTrue(gaps.any { it.contains("APK") })
        assertTrue(gaps.any { it.contains("tests") })
    }

    @Test
    fun `a schedule alone can never prove integration happened`() {
        val graph = SwarmTaskGraph(
            tasks = listOf(SwarmTask(id = "a", title = "a"), SwarmTask(id = "b", title = "b")),
        )
        val schedule = SwarmScheduleResult(
            outcomes = listOf(
                SwarmTaskOutcome(taskId = "a", status = SwarmTaskStatus.SUCCESS),
                SwarmTaskOutcome(taskId = "b", status = SwarmTaskStatus.SUCCESS),
            ),
        )

        val evidence = SwarmCompletionPolicy.fromSchedule(schedule, graph, producedCodeChanges = true)

        assertTrue(evidence.requiredTasksCompleted)
        assertTrue(evidence.producedCodeChanges)
        assertFalse("integration is not implied by tasks finishing", evidence.codeIntegrated)
        assertFalse(evidence.gitPushed)
        assertFalse(evidence.apkArtifactAvailable)
    }

    @Test
    fun `an unfinished task leaves requiredTasksCompleted false`() {
        val graph = SwarmTaskGraph(
            tasks = listOf(SwarmTask(id = "a", title = "a"), SwarmTask(id = "b", title = "b")),
        )
        val schedule = SwarmScheduleResult(
            outcomes = listOf(
                SwarmTaskOutcome(taskId = "a", status = SwarmTaskStatus.SUCCESS),
                SwarmTaskOutcome(taskId = "b", status = SwarmTaskStatus.FAILED, error = "boom"),
            ),
        )

        val evidence = SwarmCompletionPolicy.fromSchedule(schedule, graph, producedCodeChanges = false)
        assertFalse(evidence.requiredTasksCompleted)
    }

    // --- per-worker recovery ---------------------------------------------------------------

    private fun failed(error: String?) =
        SwarmTaskOutcome(taskId = "t1", status = SwarmTaskStatus.FAILED, error = error)

    @Test
    fun `a transient connection error is retried`() {
        val plan = SwarmWorkerRecovery.decide(failed("connection reset by peer"), attempt = 1)

        assertEquals(SwarmWorkerAction.RETRY, plan.action)
        assertEquals(SwarmWorkerFailureKind.TRANSIENT, plan.failureKind)
        assertTrue(plan.failureKind.worthRetrying)
    }

    @Test
    fun `the first retry of a transient error is immediate`() {
        val plan = SwarmWorkerRecovery.decide(failed("connection reset"), attempt = 0)

        assertEquals(SwarmWorkerAction.RETRY, plan.action)
        assertEquals(0L, plan.retryDelayMillis)
    }

    @Test
    fun `a provider Retry-After always wins over the local ladder`() {
        val plan = SwarmWorkerRecovery.decide(
            failed("429 too many requests"),
            attempt = 1,
            retryAfterMillis = 30_000L,
        )

        assertEquals(SwarmWorkerAction.RETRY, plan.action)
        assertEquals(30_000L, plan.retryDelayMillis)
    }

    @Test
    fun `an expired worker is reassigned rather than retried for ever`() {
        val plan = SwarmWorkerRecovery.decide(
            failed("connection reset"),
            attempt = 3,
            maxAttempts = 3,
            hasAlternativeMember = true,
        )

        assertEquals(SwarmWorkerAction.REASSIGN, plan.action)
    }

    @Test
    fun `with no other agent available the lead is told to report a blocker`() {
        val plan = SwarmWorkerRecovery.decide(
            failed("connection reset"),
            attempt = 3,
            maxAttempts = 3,
            hasAlternativeMember = false,
        )

        assertEquals(SwarmWorkerAction.REPORT_BLOCKER, plan.action)
    }

    @Test
    fun `a rejected credential is never retried`() {
        val plan = SwarmWorkerRecovery.decide(failed("401 Unauthorized: invalid api key"), attempt = 1)

        assertEquals(SwarmWorkerFailureKind.AUTHENTICATION, plan.failureKind)
        assertEquals(SwarmWorkerAction.REPORT_BLOCKER, plan.action)
        assertFalse(plan.failureKind.worthRetrying)
    }

    @Test
    fun `a cancelled worker is abandoned instead of restarted`() {
        val plan = SwarmWorkerRecovery.decide(
            SwarmTaskOutcome(taskId = "t1", status = SwarmTaskStatus.CANCELLED),
            attempt = 1,
        )

        assertEquals(SwarmWorkerAction.ABANDON, plan.action)
    }

    @Test
    fun `failure kinds are classified from the real provider text`() {
        assertEquals(SwarmWorkerFailureKind.RATE_LIMIT, SwarmWorkerRecovery.classify("429 slow down"))
        assertEquals(SwarmWorkerFailureKind.TIMEOUT, SwarmWorkerRecovery.classify("request timed out"))
        assertEquals(SwarmWorkerFailureKind.TRANSIENT, SwarmWorkerRecovery.classify("503 service unavailable"))
        assertEquals(SwarmWorkerFailureKind.PERMANENT, SwarmWorkerRecovery.classify("400 bad request"))
        assertEquals(SwarmWorkerFailureKind.UNKNOWN, SwarmWorkerRecovery.classify(null))
    }
}
