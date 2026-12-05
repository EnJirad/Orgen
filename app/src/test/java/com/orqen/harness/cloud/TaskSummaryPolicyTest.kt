package com.orqen.harness.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The final task summary must be composed AFTER the build from what actually happened.
 * A summary written before GitHub Actions ran can never be published verbatim as the result.
 */
class TaskSummaryPolicyTest {

    private val labels = PostBuildLabels(
        heading = "[heading]",
        runLabel = { "run#${it}" },
        commitLabel = { "commit:${it}" },
        sizeLabel = { "size:${it}B" },
        verifiedLabel = { "verified:${it}" },
        failedLabel = { "failed:${it.name}" },
        repairHeading = { "repairs:${it}" },
    )

    private fun record(
        status: CloudBuildStatus = CloudBuildStatus.SUCCEEDED,
        runNumber: Int? = 42,
        headSha: String? = "abcdef1234567890",
        apkPath: String? = null,
        apkSizeBytes: Long? = 5_242_880L,
        apkSha256: String? = "0123456789abcdef0123",
        repairs: List<BuildRepairAttempt> = emptyList(),
        finishedAtMillis: Long? = 2_000L,
    ) = CloudBuildRecord(
        projectId = "p1",
        status = status,
        runNumber = runNumber,
        headSha = headSha,
        apkPath = apkPath,
        apkSizeBytes = apkSizeBytes,
        apkSha256 = apkSha256,
        repairAttempts = repairs,
        startedAtMillis = 1_000L,
        finishedAtMillis = finishedAtMillis,
    )

    private fun pending(createdAtMillis: Long = 500L) = PendingCloudCompletion(
        projectId = "p1",
        chatId = "c1",
        messageId = "m1",
        taskId = "m1",
        summaryText = "AI wrote this before the build.",
        createdAtMillis = createdAtMillis,
    )

    @Test
    fun terminalBuildAlwaysNeedsPostBuildComposition() {
        assertTrue(
            TaskSummaryPolicy.requiresPostBuildComposition(
                pending(),
                record(status = CloudBuildStatus.SUCCEEDED),
            ),
        )
        assertTrue(
            TaskSummaryPolicy.requiresPostBuildComposition(
                pending(),
                record(status = CloudBuildStatus.FAILED),
            ),
        )
    }

    @Test
    fun repairRoundsForceRecompositionEvenWhileStillRunning() {
        val repairs = listOf(BuildRepairAttempt(attempt = 1, sha = "abc", summary = "fixed gradle"))
        assertTrue(
            TaskSummaryPolicy.requiresPostBuildComposition(
                pending(),
                record(status = CloudBuildStatus.BUILDING_APK, repairs = repairs),
            ),
        )
    }

    @Test
    fun aBuildThatFinishedAfterTheSummaryWasHeldNeedsRecomposition() {
        assertTrue(
            TaskSummaryPolicy.requiresPostBuildComposition(
                pending(createdAtMillis = 500L),
                record(status = CloudBuildStatus.BUILDING_APK, finishedAtMillis = 900L),
            ),
        )
    }

    @Test
    fun aBuildThatFinishedBeforeTheSummaryWasHeldDoesNot() {
        assertFalse(
            TaskSummaryPolicy.requiresPostBuildComposition(
                pending(createdAtMillis = 5_000L),
                record(status = CloudBuildStatus.BUILDING_APK, finishedAtMillis = 900L),
            ),
        )
    }

    @Test
    fun noRecordMeansNothingToCompose() {
        assertFalse(TaskSummaryPolicy.requiresPostBuildComposition(pending(), null))
        assertNull(TaskSummaryPolicy.composePostBuildSection(null, labels))
    }

    @Test
    fun successfulBuildReportsRunCommitSizeAndVerifiedFingerprint() {
        val facts = TaskSummaryPolicy.factsFrom(record())
        val section = TaskSummaryPolicy.composePostBuildSection(facts, labels)!!

        val lines = section.lines()
        assertEquals("[heading]", lines[0])
        assertEquals("run#42 · commit:abcdef1", lines[1])
        assertEquals("size:5242880B", lines[2])
        // No APK file on disk -> not verified, so no false "verified" claim is printed.
        assertFalse(section.contains("verified:"))
    }

    @Test
    fun aFailedBuildNeverClaimsTheApkWasVerified() {
        val facts = TaskSummaryPolicy.factsFrom(record(status = CloudBuildStatus.FAILED))
        val section = TaskSummaryPolicy.composePostBuildSection(facts, labels)!!

        assertTrue(section.contains("failed:FAILED"))
        assertFalse(section.contains("verified:"))
    }

    @Test
    fun everyRepairRoundIsIncludedInTheFinalSummary() {
        val repairs = listOf(
            BuildRepairAttempt(attempt = 1, sha = "a1", summary = "Fixed unresolved reference"),
            BuildRepairAttempt(attempt = 2, sha = "a2", summary = "Fixed missing permission"),
        )
        val facts = TaskSummaryPolicy.factsFrom(
            record(repairs = repairs),
        )
        val section = TaskSummaryPolicy.composePostBuildSection(facts, labels)!!

        assertTrue(section.contains("repairs:2"))
        assertTrue(section.contains("- Fixed unresolved reference"))
        assertTrue(section.contains("- Fixed missing permission"))
    }

    @Test
    fun aRecordWithNoRunAndNoArtifactProducesNoSection() {
        val facts = PostBuildFacts(status = CloudBuildStatus.IDLE, runNumber = null, headSha = null)
        assertNull(TaskSummaryPolicy.composePostBuildSection(facts, labels))
    }
}
