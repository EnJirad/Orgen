package com.orqen.harness.cloud

import java.io.File

/**
 * Pure decision helpers shared by the chat completion lifecycle and the APK build manager.
 *
 * A turn that is held back for a build must always end with the APK that was produced *by that
 * turn*. Reusing an older record because the worktree happened to be clean is what made the app
 * publish a summary with a stale APK and never rebuild: the AI often commits and pushes itself,
 * so the tree is clean at the end of the turn even though HEAD moved.
 */
object CloudCompletionPolicy {

    /**
     * True only when [record] really is an installable APK for the code that is checked out now.
     *
     * [localHeadSha] is the project worktree's current `HEAD`. When both the record and the
     * worktree know their commit they must match — that is the only proof the APK contains the
     * changes the finished turn produced. When either side is unknown (git not installed yet, a
     * legacy record, a brand-new project) the decision falls back to time: an APK finished before
     * the held summary was created can never contain that turn's changes.
     */
    fun canReuseApk(
        record: CloudBuildRecord?,
        pending: PendingCloudCompletion,
        localHeadSha: String? = null,
    ): Boolean {
        if (record == null) return false
        if (record.status != CloudBuildStatus.SUCCEEDED) return false
        val path = record.apkPath?.takeIf { it.isNotBlank() } ?: return false
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) return false
        return wasBuiltFromCurrentCode(record, pending, localHeadSha)
    }

    /**
     * True when the APK recorded by [record] corresponds to the commit checked out in the
     * worktree, or — with no commit information — when it was finished after [pending] started.
     */
    fun wasBuiltFromCurrentCode(
        record: CloudBuildRecord,
        pending: PendingCloudCompletion,
        localHeadSha: String? = null,
    ): Boolean {
        val recordSha = record.headSha?.trim()?.takeIf { it.isNotEmpty() }
        val headSha = localHeadSha?.trim()?.takeIf { it.isNotEmpty() }
        if (recordSha != null && headSha != null) {
            return recordSha.equals(headSha, ignoreCase = true)
        }
        val finishedAt = record.finishedAtMillis ?: return false
        return finishedAt >= pending.createdAtMillis
    }

    /**
     * True when a finished agent turn must stay Running until GitHub Actions produced an APK.
     *
     * Without a repository nothing can be built, so the turn finishes normally (and the chat
     * explains why instead of waiting forever).
     */
    fun shouldHoldCompletion(
        buildOnlyEnabled: Boolean,
        androidProject: Boolean,
        hasRepository: Boolean,
    ): Boolean = buildOnlyEnabled && androidProject && hasRepository
}
