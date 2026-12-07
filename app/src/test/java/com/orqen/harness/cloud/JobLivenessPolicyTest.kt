package com.orqen.harness.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression cover for a build job that stays "active" without doing anything.
 *
 * `syncLatestCloudBuild()` and `resumePendingCloudCompletion()` both returned early
 * whenever `cloudBuildJob.isActive` was true, so one leaked job left the held
 * completion with no owner and the Build Manager spinning forever.
 */
class JobLivenessPolicyTest {

    private val now = 10_000_000L

    @Test
    fun `an inactive job is never stalled`() {
        assertFalse(JobLivenessPolicy.isStalled(active = false, lastProgressAtMillis = now - 86_400_000L, nowMillis = now))
        assertTrue(JobLivenessPolicy.canTakeOver(active = false, lastProgressAtMillis = 0L, nowMillis = now))
    }

    @Test
    fun `a job that is still advancing is left alone`() {
        assertFalse(JobLivenessPolicy.isStalled(active = true, lastProgressAtMillis = now - 5_000L, nowMillis = now))
        assertFalse(JobLivenessPolicy.canTakeOver(active = true, lastProgressAtMillis = now - 5_000L, nowMillis = now))
    }

    @Test
    fun `a job frozen past the stall window can be taken over`() {
        val frozen = now - JobLivenessPolicy.DEFAULT_STALL_MILLIS - 1L

        assertTrue(JobLivenessPolicy.isStalled(active = true, lastProgressAtMillis = frozen, nowMillis = now))
        assertTrue(JobLivenessPolicy.canTakeOver(active = true, lastProgressAtMillis = frozen, nowMillis = now))
    }

    @Test
    fun `exactly at the stall boundary counts as stalled`() {
        val boundary = now - JobLivenessPolicy.DEFAULT_STALL_MILLIS

        assertTrue(JobLivenessPolicy.isStalled(active = true, lastProgressAtMillis = boundary, nowMillis = now))
        assertFalse(JobLivenessPolicy.isStalled(active = true, lastProgressAtMillis = boundary + 1L, nowMillis = now))
    }

    @Test
    fun `an unknown progress timestamp is not treated as a stall`() {
        // A job that has not persisted anything yet must be given its own timeout
        // instead of being killed the moment it starts.
        assertFalse(JobLivenessPolicy.isStalled(active = true, lastProgressAtMillis = 0L, nowMillis = now))
        assertFalse(JobLivenessPolicy.canTakeOver(active = true, lastProgressAtMillis = 0L, nowMillis = now))
    }

    @Test
    fun `a clock that moved backwards is not an infinite stall`() {
        assertFalse(JobLivenessPolicy.isStalled(active = true, lastProgressAtMillis = now + 60_000L, nowMillis = now))
    }

    @Test
    fun `a non-positive stall window disables the check`() {
        assertFalse(JobLivenessPolicy.isStalled(active = true, lastProgressAtMillis = 1L, nowMillis = now, stallMillis = 0L))
    }
}
