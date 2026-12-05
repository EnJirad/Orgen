package com.orqen.harness.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the central task lifecycle.
 *
 * These encode the acceptance criteria that used to be violated:
 *  - an agent session ending is NOT a completed task;
 *  - a succeeded workflow run is NOT a completed task while the artifact is still being
 *    downloaded or the final summary has not been persisted;
 *  - an active repair hides a failed build status;
 *  - COMPLETED requires a persisted summary (+ a verified APK when the task produced one).
 */
class TaskLifecycleTest {

    private fun state(signals: TaskLifecycleSignals) = TaskLifecycle.resolve(signals).state

    @Test
    fun idleWhenNothingRuns() {
        assertEquals(TaskLifecycleState.IDLE, state(TaskLifecycleSignals()))
    }

    @Test
    fun agentThinkingIsNotCodingAndNotCompleted() {
        val signals = TaskLifecycleSignals(agentRunning = true, agentThinking = true, summaryPersisted = false)
        assertEquals(TaskLifecycleState.THINKING, state(signals))
    }

    @Test
    fun agentWritingCodeMapsToCoding() {
        val signals = TaskLifecycleSignals(agentRunning = true, agentWroteCode = true)
        assertEquals(TaskLifecycleState.CODING, state(signals))
    }

    @Test
    fun thinkingIconDoesNotOpenThePopupButIsStillNeutral() {
        val appearance = ApkIconAppearance.resolve(TaskLifecycleState.THINKING)
        assertEquals(ApkIconColor.NEUTRAL, appearance.color)
        assertEquals(ApkIconMotion.BREATHING_WITH_DOTS, appearance.motion)
        assertTrue(appearance.thinkingDots)
        assertFalse("THINKING must swallow taps so the popup never opens", appearance.popupEnabled)
        assertFalse(appearance.clickable)
    }

    @Test
    fun codingAndPushingAreOrangeAndWorking() {
        listOf(TaskLifecycleState.CODING, TaskLifecycleState.PUSHING).forEach { state ->
            val appearance = ApkIconAppearance.resolve(state)
            assertEquals(ApkIconColor.ORANGE, appearance.color)
            assertEquals(ApkIconMotion.WORKING, appearance.motion)
        }
    }

    @Test
    fun buildingAndRepairingShowTheRotatingRing() {
        listOf(TaskLifecycleState.BUILDING, TaskLifecycleState.REPAIRING).forEach { state ->
            val appearance = ApkIconAppearance.resolve(state)
            assertEquals(ApkIconColor.ORANGE, appearance.color)
            assertEquals(ApkIconMotion.SPINNER, appearance.motion)
            assertTrue(appearance.spinningRing)
        }
    }

    @Test
    fun downloadingVerifyingSummarizingAreOrangeTransfers() {
        listOf(
            TaskLifecycleState.DOWNLOADING,
            TaskLifecycleState.VERIFYING,
            TaskLifecycleState.SUMMARIZING,
        ).forEach { state ->
            val appearance = ApkIconAppearance.resolve(state)
            assertEquals(ApkIconColor.ORANGE, appearance.color)
            assertEquals(ApkIconMotion.TRANSFER, appearance.motion)
        }
    }

    @Test
    fun completedIsGreenWithCheckAndFailedIsRed() {
        val completed = ApkIconAppearance.resolve(TaskLifecycleState.COMPLETED)
        assertEquals(ApkIconColor.GREEN, completed.color)
        assertTrue(completed.checkBadge)
        val failed = ApkIconAppearance.resolve(TaskLifecycleState.FAILED)
        assertEquals(ApkIconColor.RED, failed.color)
        assertEquals(ApkIconMotion.NONE, failed.motion)
    }

    @Test
    fun idleIconHasNoAnimation() {
        val appearance = ApkIconAppearance.resolve(TaskLifecycleState.IDLE)
        assertEquals(ApkIconColor.NEUTRAL, appearance.color)
        assertEquals(ApkIconMotion.NONE, appearance.motion)
        assertTrue("IDLE must still open the build popup", appearance.popupEnabled)
    }

    @Test
    fun cloudPhasesMapToTheirLifecycleStates() {
        val map = mapOf(
            CloudBuildStatus.PREPARING_REPOSITORY to TaskLifecycleState.PUSHING,
            CloudBuildStatus.PUSHING_CHANGES to TaskLifecycleState.PUSHING,
            CloudBuildStatus.WAITING_FOR_ACTIONS to TaskLifecycleState.WAITING_FOR_BUILD,
            CloudBuildStatus.BUILDING_APK to TaskLifecycleState.BUILDING,
            CloudBuildStatus.RUNNING_TESTS to TaskLifecycleState.BUILDING,
            CloudBuildStatus.DOWNLOADING_APK to TaskLifecycleState.DOWNLOADING,
            CloudBuildStatus.ANALYZING_ERROR to TaskLifecycleState.REPAIRING,
            CloudBuildStatus.AI_FIXING to TaskLifecycleState.REPAIRING,
        )
        map.forEach { (status, expected) ->
            assertEquals(
                "status $status",
                expected,
                state(TaskLifecycleSignals(cloudBuildRunning = true, cloudStatus = status)),
            )
        }
    }

    @Test
    fun aBuildStillRunningIsNeverCompletedEvenWhenTheAgentFinished() {
        val signals = TaskLifecycleSignals(
            agentRunning = false,
            cloudBuildRunning = true,
            cloudStatus = CloudBuildStatus.BUILDING_APK,
            pendingSummary = true,
            summaryPersisted = false,
            apkVerified = false,
        )
        assertEquals(TaskLifecycleState.BUILDING, state(signals))
        assertTrue(TaskLifecycle.resolve(signals).isActive)
    }

    @Test
    fun succeededRunWithHeldSummaryIsSummarizingNotCompleted() {
        val signals = TaskLifecycleSignals(
            cloudStatus = CloudBuildStatus.SUCCEEDED,
            pendingSummary = true,
            summaryPersisted = false,
            apkVerified = true,
        )
        assertEquals(TaskLifecycleState.SUMMARIZING, state(signals))
    }

    @Test
    fun completedRequiresPersistedSummaryAndVerifiedApk() {
        assertEquals(
            TaskLifecycleState.COMPLETED,
            state(
                TaskLifecycleSignals(
                    cloudStatus = CloudBuildStatus.SUCCEEDED,
                    summaryPersisted = true,
                    pendingSummary = false,
                    apkVerified = true,
                ),
            ),
        )
        // Same build, but the summary has not been written yet.
        assertEquals(
            TaskLifecycleState.SUMMARIZING,
            state(
                TaskLifecycleSignals(
                    cloudStatus = CloudBuildStatus.SUCCEEDED,
                    pendingSummary = true,
                    summaryPersisted = false,
                    apkVerified = true,
                ),
            ),
        )
    }

    @Test
    fun downloadedButUnverifiedApkIsVerifyingNotCompleted() {
        val signals = TaskLifecycleSignals(
            cloudStatus = CloudBuildStatus.SUCCEEDED,
            apkDownloaded = true,
            apkVerified = false,
            summaryPersisted = true,
        )
        assertEquals(TaskLifecycleState.VERIFYING, state(signals))
    }

    @Test
    fun downloadingArtifactAfterSuccessStaysDownloading() {
        val signals = TaskLifecycleSignals(
            cloudBuildRunning = true,
            cloudStatus = CloudBuildStatus.DOWNLOADING_APK,
            apkDownloadInProgress = true,
            summaryPersisted = true,
        )
        assertEquals(TaskLifecycleState.DOWNLOADING, state(signals))
    }

    @Test
    fun activeRepairHidesAFailedBuildStatus() {
        val signals = TaskLifecycleSignals(
            agentRunning = true,
            agentWroteCode = true,
            cloudStatus = CloudBuildStatus.AI_FIXING,
            pendingSummary = true,
            summaryPersisted = false,
        )
        assertEquals(TaskLifecycleState.REPAIRING, state(signals))
    }

    @Test
    fun terminalFailureIsRedAndOnlyWhenNothingRunsAnyMore() {
        val failed = TaskLifecycleSignals(
            cloudStatus = CloudBuildStatus.FAILED,
            summaryPersisted = true,
            unrecoverable = true,
        )
        assertEquals(TaskLifecycleState.FAILED, state(failed))
        assertTrue(TaskLifecycle.resolve(failed).isTerminal)
        assertEquals(ApkIconColor.RED, ApkIconAppearance.resolve(state(failed)).color)
    }

    @Test
    fun failedTurnWithHeldSummaryStillReportsFailure() {
        // markPendingCloudBuildFailed publishes the summary and clears the pending record, so the
        // state must be a terminal failure rather than IDLE.
        val signals = TaskLifecycleSignals(
            cloudStatus = CloudBuildStatus.BLOCKED,
            summaryPersisted = true,
        )
        assertEquals(TaskLifecycleState.FAILED, state(signals))
    }

    @Test
    fun localBuildPhasesMapToBuildingAndFailed() {
        assertEquals(
            TaskLifecycleState.BUILDING,
            state(TaskLifecycleSignals(localBuildPhase = LocalBuildPhase.BUILDING)),
        )
        assertEquals(
            TaskLifecycleState.BUILDING,
            state(TaskLifecycleSignals(localBuildPhase = LocalBuildPhase.PREPARING)),
        )
        assertEquals(
            TaskLifecycleState.FAILED,
            state(TaskLifecycleSignals(localBuildPhase = LocalBuildPhase.FAILED)),
        )
        assertEquals(
            TaskLifecycleState.COMPLETED,
            state(TaskLifecycleSignals(localBuildPhase = LocalBuildPhase.SUCCEEDED, summaryPersisted = true)),
        )
    }

    @Test
    fun popupCollapsesToLatestVersionOnlyWhenIdentityMatches() {
        assertEquals(
            TopBarApkPopupContent.APK_UP_TO_DATE,
            resolveTopBarApkPopupContent(
                state = TaskLifecycleState.COMPLETED,
                hasRecord = true,
                hasApk = true,
                identityMatches = true,
            ),
        )
        assertFalse(
            TopBarApkPopupContent.APK_UP_TO_DATE.showsInstallAction,
        )
        assertEquals(
            TopBarApkPopupContent.APK_AVAILABLE,
            resolveTopBarApkPopupContent(
                state = TaskLifecycleState.COMPLETED,
                hasRecord = true,
                hasApk = true,
                identityMatches = false,
            ),
        )
        assertTrue(TopBarApkPopupContent.APK_AVAILABLE.showsInstallAction)
    }

    @Test
    fun popupShowsProgressWhileTheBuildIsActiveEvenIfAnOlderApkMatches() {
        assertEquals(
            TopBarApkPopupContent.BUILDING,
            resolveTopBarApkPopupContent(
                state = TaskLifecycleState.BUILDING,
                hasRecord = true,
                hasApk = true,
                identityMatches = true,
            ),
        )
    }

    @Test
    fun popupIsEmptyBeforeAnyBuild() {
        assertEquals(
            TopBarApkPopupContent.EMPTY,
            resolveTopBarApkPopupContent(
                state = TaskLifecycleState.IDLE,
                hasRecord = false,
                hasApk = false,
                identityMatches = false,
            ),
        )
    }

    @Test
    fun apkIdentityRequiresEveryFieldToAgree() {
        val installed = ApkIdentity(
            packageName = "com.example.app",
            versionCode = 12L,
            versionName = "1.2",
            certificateSha256 = "aa11",
            fingerprintSha256 = "ff99",
        )
        assertTrue(apkIdentityMatches(installed, installed.copy()))

        // A different signing certificate can never be the same version.
        assertFalse(apkIdentityMatches(installed, installed.copy(certificateSha256 = "bb22")))
        // A different fingerprint (same versions, different bytes) is a new build.
        assertFalse(apkIdentityMatches(installed, installed.copy(fingerprintSha256 = "ee88")))
        // A newer version code is not the installed one.
        assertFalse(apkIdentityMatches(installed, installed.copy(versionCode = 13L)))
        // A different package name is a different app entirely.
        assertFalse(apkIdentityMatches(installed, installed.copy(packageName = "com.other.app")))
        // A different version name with the same code is still a different build.
        assertFalse(apkIdentityMatches(installed, installed.copy(versionName = "1.3")))
    }

    @Test
    fun apkIdentityNeverMatchesWhenDataIsMissing() {
        assertFalse(apkIdentityMatches(null, ApkIdentity(packageName = "a", versionCode = 1L)))
        assertFalse(apkIdentityMatches(ApkIdentity(packageName = "a", versionCode = 1L), null))
        assertFalse(
            apkIdentityMatches(
                ApkIdentity(packageName = null, versionCode = null),
                ApkIdentity(packageName = null, versionCode = null),
            ),
        )
    }
}
