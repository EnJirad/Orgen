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
}
