package com.orqen.harness.cloud

import java.io.File

/**
 * Facts about a build/artifact that only exist AFTER the pipeline finished.
 *
 * The AI summary is produced at the end of the agent turn, i.e. *before* GitHub Actions ran.
 * Publishing that text as the final task summary means the user reads a conclusion that was
 * written without knowing whether the build passed, how many repair rounds it needed, or
 * whether an APK was even downloaded. [PostBuildFacts] is the authoritative, post-build truth
 * that is always merged into the final summary.
 */
data class PostBuildFacts(
    val status: CloudBuildStatus = CloudBuildStatus.IDLE,
    val runNumber: Int? = null,
    val headSha: String? = null,
    val apkVersionName: String? = null,
    val apkSizeBytes: Long? = null,
    val apkVerified: Boolean = false,
    val apkSha256: String? = null,
    val repairSummaries: List<String> = emptyList(),
    val durationSeconds: Long? = null,
) {
    val succeeded: Boolean get() = status == CloudBuildStatus.SUCCEEDED && apkVerified
    val failed: Boolean
        get() = status == CloudBuildStatus.FAILED || status == CloudBuildStatus.BLOCKED

    val shortCommit: String? get() = headSha?.take(7)?.takeIf { it.isNotBlank() }
    val shortFingerprint: String? get() = apkSha256?.take(12)?.takeIf { it.isNotBlank() }
}

/**
 * Localized labels for the post-build block. The UI layer supplies them, so the composer stays
 * testable on a plain JVM while every sentence a user sees still comes from a string resource.
 */
data class PostBuildLabels(
    val heading: String,
    val runLabel: (Int) -> String,
    val commitLabel: (String) -> String,
    val sizeLabel: (Long) -> String,
    val verifiedLabel: (String) -> String,
    val failedLabel: (CloudBuildStatus) -> String,
    val repairHeading: (Int) -> String,
)

/**
 * Rules that keep "agent session finished" and "task finished" apart, and guarantee that the
 * final summary is composed from the post-build facts instead of being published verbatim.
 */
object TaskSummaryPolicy {

    /** True when the build produced facts the pre-build summary cannot possibly know. */
    fun requiresPostBuildComposition(
        pending: PendingCloudCompletion,
        record: CloudBuildRecord?,
    ): Boolean {
        if (record == null) return false
        if (record.status.isTerminal) return true
        if (record.repairAttempts.isNotEmpty()) return true
        val finishedAt = record.finishedAtMillis ?: 0L
        return finishedAt >= pending.createdAtMillis
    }

    /** Projects a persisted build record onto the post-build facts used by the summary. */
    fun factsFrom(record: CloudBuildRecord): PostBuildFacts {
        val apkFile = record.apkPath?.takeIf(String::isNotBlank)?.let(::File)
        val apkVerified = apkFile != null && apkFile.isFile && apkFile.length() > 0L &&
            record.status == CloudBuildStatus.SUCCEEDED
        val duration = record.startedAtMillis?.let { start ->
            record.finishedAtMillis?.let { finish -> ((finish - start) / 1_000L).coerceAtLeast(0L) }
        }
        return PostBuildFacts(
            status = record.status,
            runNumber = record.runNumber,
            headSha = record.headSha,
            apkVersionName = record.apkVersionName,
            apkSizeBytes = record.apkSizeBytes,
            apkVerified = apkVerified,
            apkSha256 = record.apkSha256,
            repairSummaries = record.repairAttempts.map { attempt ->
                attempt.summary.take(180)
            },
            durationSeconds = duration,
        )
    }

    /**
     * Renders the authoritative post-build block appended to the AI narrative.
     *
     * Returns null when there is nothing truthful to add (no run, no artifact, no failure), so a
     * purely conversational turn keeps its summary untouched.
     */
    fun composePostBuildSection(facts: PostBuildFacts?, labels: PostBuildLabels): String? {
        if (facts == null) return null
        val hasRun = facts.runNumber != null || facts.shortCommit != null
        if (!facts.succeeded && !facts.failed && !hasRun) return null

        val lines = mutableListOf<String>()
        lines += labels.heading
        val runParts = mutableListOf<String>()
        facts.runNumber?.let { runParts += labels.runLabel(it) }
        facts.shortCommit?.let { runParts += labels.commitLabel(it) }
        if (runParts.isNotEmpty()) lines += runParts.joinToString(" · ")
        facts.apkSizeBytes?.takeIf { it > 0L }?.let { lines += labels.sizeLabel(it) }
        if (facts.succeeded) {
            lines += labels.verifiedLabel(facts.shortFingerprint ?: "—")
        } else if (facts.failed) {
            lines += labels.failedLabel(facts.status)
        }
        if (facts.repairSummaries.isNotEmpty()) {
            lines += labels.repairHeading(facts.repairSummaries.size)
            facts.repairSummaries.forEach { lines += "- $it" }
        }
        return lines.joinToString("\n")
    }
}
