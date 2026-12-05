package com.orqen.harness.ui

import com.orqen.harness.cloud.CloudBuildStatus
import com.orqen.harness.runtime.AndroidBuildPhase
import org.junit.Assert.assertEquals
import org.junit.Test

class TopBarApkIconStateTest {

    @Test
    fun newBuildImmediatelyTransitionsToBuildingEvenIfPreviousApkWasReady() {
        val state = resolveTopBarApkIconState(
            cloudBuildRunning = true,
            cloudStatus = CloudBuildStatus.PREPARING_REPOSITORY,
            latestApkVerified = true,
            androidBuildPhase = AndroidBuildPhase.SUCCEEDED,
        )
        assertEquals(TopBarApkIconVisualState.BUILDING, state)
    }

    @Test
    fun allActiveCloudAndLocalPhasesMapToBuilding() {
        val activeCloud = listOf(
            CloudBuildStatus.PREPARING_REPOSITORY,
            CloudBuildStatus.PUSHING_CHANGES,
            CloudBuildStatus.WAITING_FOR_ACTIONS,
            CloudBuildStatus.BUILDING_APK,
            CloudBuildStatus.RUNNING_TESTS,
            CloudBuildStatus.DOWNLOADING_APK,
            CloudBuildStatus.ANALYZING_ERROR,
            CloudBuildStatus.AI_FIXING,
        )
        activeCloud.forEach { status ->
            assertEquals(
                TopBarApkIconVisualState.BUILDING,
                resolveTopBarApkIconState(
                    cloudBuildRunning = false,
                    cloudStatus = status,
                    latestApkVerified = false,
                ),
            )
        }
        assertEquals(
            TopBarApkIconVisualState.BUILDING,
            resolveTopBarApkIconState(
                cloudBuildRunning = false,
                cloudStatus = CloudBuildStatus.IDLE,
                latestApkVerified = false,
                androidBuildPhase = AndroidBuildPhase.BUILDING,
            ),
        )
    }

    @Test
    fun succeededMapsToGreenAndFailedOrBlockedMapsToRed() {
        assertEquals(
            TopBarApkIconVisualState.SUCCEEDED,
            resolveTopBarApkIconState(
                cloudBuildRunning = false,
                cloudStatus = CloudBuildStatus.SUCCEEDED,
                latestApkVerified = true,
            ),
        )
        assertEquals(
            TopBarApkIconVisualState.FAILED,
            resolveTopBarApkIconState(
                cloudBuildRunning = false,
                cloudStatus = CloudBuildStatus.FAILED,
                latestApkVerified = false,
            ),
        )
        assertEquals(
            TopBarApkIconVisualState.FAILED,
            resolveTopBarApkIconState(
                cloudBuildRunning = false,
                cloudStatus = CloudBuildStatus.BLOCKED,
                latestApkVerified = false,
            ),
        )
        assertEquals(
            TopBarApkIconVisualState.IDLE,
            resolveTopBarApkIconState(
                cloudBuildRunning = false,
                cloudStatus = CloudBuildStatus.IDLE,
                latestApkVerified = false,
            ),
        )
    }

    @Test
    fun apkInstallSyncStatusDetectsNotInstalledUpToDateAndNewerBuildsAccurately() {
        // Not installed on device yet
        assertEquals(
            ApkInstallSyncStatus.NOT_INSTALLED,
            resolveApkInstallSyncStatus(
                builtApkExists = true,
                installedOnDevice = false,
                exactFingerprintMatch = false,
                builtVersionCode = 1L,
                installedVersionCode = null,
                builtVersionName = "1.0.0",
                installedVersionName = null,
                builtAtMillis = 2_000_000L,
                installedAtMillis = null,
            ),
        )

        // Exact SHA-256 match -> UP_TO_DATE
        assertEquals(
            ApkInstallSyncStatus.UP_TO_DATE,
            resolveApkInstallSyncStatus(
                builtApkExists = true,
                installedOnDevice = true,
                exactFingerprintMatch = true,
                builtVersionCode = 1L,
                installedVersionCode = 1L,
                builtVersionName = "1.0.0",
                installedVersionName = "1.0.0",
                builtAtMillis = 2_000_000L,
                installedAtMillis = 1_000_000L,
            ),
        )

        // Same versionName & versionCode, built AFTER installed app -> UPDATE_AVAILABLE (forgot to install!)
        assertEquals(
            ApkInstallSyncStatus.UPDATE_AVAILABLE,
            resolveApkInstallSyncStatus(
                builtApkExists = true,
                installedOnDevice = true,
                exactFingerprintMatch = false,
                builtVersionCode = 1L,
                installedVersionCode = 1L,
                builtVersionName = "1.0.0",
                installedVersionName = "1.0.0",
                builtAtMillis = 2_000_000L,
                installedAtMillis = 1_000_000L,
            ),
        )

        // Same versionName & versionCode, installed AFTER build finished -> UP_TO_DATE
        assertEquals(
            ApkInstallSyncStatus.UP_TO_DATE,
            resolveApkInstallSyncStatus(
                builtApkExists = true,
                installedOnDevice = true,
                exactFingerprintMatch = false,
                builtVersionCode = 1L,
                installedVersionCode = 1L,
                builtVersionName = "1.0.0",
                installedVersionName = "1.0.0",
                builtAtMillis = 1_000_000L,
                installedAtMillis = 2_000_000L,
            ),
        )

        // Higher versionCode in built APK -> UPDATE_AVAILABLE
        assertEquals(
            ApkInstallSyncStatus.UPDATE_AVAILABLE,
            resolveApkInstallSyncStatus(
                builtApkExists = true,
                installedOnDevice = true,
                exactFingerprintMatch = false,
                builtVersionCode = 2L,
                installedVersionCode = 1L,
                builtVersionName = "1.1.0",
                installedVersionName = "1.0.0",
                builtAtMillis = 1_000_000L,
                installedAtMillis = 2_000_000L,
            ),
        )

        // Missing APK file -> UNKNOWN
        assertEquals(
            ApkInstallSyncStatus.UNKNOWN,
            resolveApkInstallSyncStatus(
                builtApkExists = false,
                installedOnDevice = true,
                exactFingerprintMatch = false,
                builtVersionCode = 1L,
                installedVersionCode = 1L,
                builtVersionName = "1.0.0",
                installedVersionName = "1.0.0",
                builtAtMillis = null,
                installedAtMillis = 2_000_000L,
            ),
        )
    }

    @Test
    fun formatNumericVersionLabelReturnsCleanNumbersOnly() {
        assertEquals("1.0.48", formatNumericVersionLabel("1.0.48", 1048L))
        assertEquals("1.0.47", formatNumericVersionLabel("1.0.0+ci47", 1047L))
        assertEquals("2.1.3", formatNumericVersionLabel("v2.1.3-beta", 213L))
        assertEquals("1048", formatNumericVersionLabel(null, 1048L))
        assertEquals("—", formatNumericVersionLabel(null, null))
    }
}
