package com.orqen.harness.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tests for the APK comparison helpers used by the Top App Bar APK Build Manager.
 *
 * The lifecycle / icon behaviour itself is covered by
 * `com.orqen.harness.cloud.TaskLifecycleTest`; this file covers the "is the installed APK the
 * newest one" decision, which must never be based on a build timestamp alone.
 */
class TopBarApkIconStateTest {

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

        // Same versionName & versionCode, but different bytes -> a real new build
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
