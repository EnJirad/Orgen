package com.orqen.harness.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Regression tests for the completion lifecycle.
 *
 * The bug these lock down: a finished turn reused whatever APK the project already had because
 * the worktree was clean. The AI commits and pushes by itself, so a clean tree does not mean
 * "nothing changed" — HEAD had moved and the old APK no longer contained the turn's work. The
 * chat then reported the turn as completed with a stale APK, and the GitHub Actions run for the
 * new commit was never awaited.
 */
class CloudCompletionPolicyTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val turnStartedAt = 1_000_000L

    private fun pending(createdAtMillis: Long = turnStartedAt) = PendingCloudCompletion(
        projectId = "p1",
        chatId = "c1",
        messageId = "m1",
        summaryText = "done",
        createdAtMillis = createdAtMillis,
    )

    private var apkSequence = 0

    private fun apkFile(bytes: Int = 64): File {
        // A unique name per call: TemporaryFolder.newFile() throws when the file already exists,
        // and several tests build more than one record.
        val file = tempFolder.newFile("app-${apkSequence++}.apk")
        file.writeBytes(ByteArray(bytes) { 7 })
        return file
    }

    private fun succeededRecord(
        headSha: String? = "aaaa1111",
        finishedAtMillis: Long? = turnStartedAt + 5_000L,
        apk: File? = apkFile(),
        status: CloudBuildStatus = CloudBuildStatus.SUCCEEDED,
    ) = CloudBuildRecord(
        projectId = "p1",
        chatId = "c1",
        status = status,
        headSha = headSha,
        runId = 42L,
        finishedAtMillis = finishedAtMillis,
        apkPath = apk?.absolutePath,
        apkSha256 = "deadbeef",
        apkSizeBytes = apk?.length(),
    )

    // --- the reported bug ----------------------------------------------------

    @Test
    fun rejectsApkFromAnOlderCommitEvenWhenTheWorktreeIsClean() {
        // The agent committed and pushed during the turn: HEAD moved, the tree is clean, and the
        // stored APK still belongs to the previous commit.
        val record = succeededRecord(headSha = "oldcommit", finishedAtMillis = turnStartedAt + 5_000L)

        assertFalse(
            "An APK built from another commit must never be published as this turn's result",
            CloudCompletionPolicy.canReuseApk(record, pending(), localHeadSha = "newcommit"),
        )
    }

    @Test
    fun reusesApkBuiltFromTheCurrentCommit() {
        val record = succeededRecord(headSha = "samecommit")

        assertTrue(
            CloudCompletionPolicy.canReuseApk(record, pending(), localHeadSha = "samecommit"),
        )
    }

    @Test
    fun headComparisonIgnoresCaseAndSurroundingWhitespace() {
        val record = succeededRecord(headSha = "ABCDEF12")

        assertTrue(
            CloudCompletionPolicy.canReuseApk(record, pending(), localHeadSha = "  abcdef12\n"),
        )
    }

    @Test
    fun rejectsApkFinishedBeforeTheTurnWhenNoCommitIsKnown() {
        val record = succeededRecord(headSha = null, finishedAtMillis = turnStartedAt - 1L)

        assertFalse(
            CloudCompletionPolicy.canReuseApk(record, pending(), localHeadSha = null),
        )
    }

    @Test
    fun acceptsLegacyRecordFinishedDuringTheTurnWhenNoCommitIsKnown() {
        val record = succeededRecord(headSha = null, finishedAtMillis = turnStartedAt + 1L)

        assertTrue(
            CloudCompletionPolicy.canReuseApk(record, pending(), localHeadSha = null),
        )
    }

    @Test
    fun fallsBackToTimestampsWhenOnlyTheWorktreeKnowsItsCommit() {
        val fresh = succeededRecord(headSha = null, finishedAtMillis = turnStartedAt + 1L)
        val stale = succeededRecord(headSha = null, finishedAtMillis = turnStartedAt - 1L)

        assertTrue(CloudCompletionPolicy.canReuseApk(fresh, pending(), localHeadSha = "abc"))
        assertFalse(CloudCompletionPolicy.canReuseApk(stale, pending(), localHeadSha = "abc"))
    }

    // --- basic invariants ----------------------------------------------------

    @Test
    fun rejectsUnsuccessfulRecords() {
        val record = succeededRecord(status = CloudBuildStatus.FAILED)

        assertFalse(CloudCompletionPolicy.canReuseApk(record, pending(), localHeadSha = "aaaa1111"))
    }

    @Test
    fun rejectsEmptyOrMissingApkFile() {
        val empty = apkFile(bytes = 0)
        val missing = File(tempFolder.root, "gone.apk")

        assertFalse(
            CloudCompletionPolicy.canReuseApk(
                succeededRecord(apk = empty), pending(), localHeadSha = "aaaa1111",
            ),
        )
        assertFalse(
            CloudCompletionPolicy.canReuseApk(
                succeededRecord(apk = missing), pending(), localHeadSha = "aaaa1111",
            ),
        )
        assertFalse(
            CloudCompletionPolicy.canReuseApk(
                succeededRecord(apk = null).copy(apkPath = null), pending(), localHeadSha = "aaaa1111",
            ),
        )
    }

    @Test
    fun rejectsMissingRecord() {
        assertFalse(CloudCompletionPolicy.canReuseApk(null, pending(), localHeadSha = "abc"))
    }

    @Test
    fun holdsCompletionOnlyWhenABuildIsPossible() {
        assertTrue(CloudCompletionPolicy.shouldHoldCompletion(true, true, true))
        assertFalse("build-only disabled", CloudCompletionPolicy.shouldHoldCompletion(false, true, true))
        assertFalse("not an Android project", CloudCompletionPolicy.shouldHoldCompletion(true, false, true))
        assertFalse("no repository to build", CloudCompletionPolicy.shouldHoldCompletion(true, true, false))
    }
}
