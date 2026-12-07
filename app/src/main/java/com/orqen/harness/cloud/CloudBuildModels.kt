package com.orqen.harness.cloud

/**
 * High-level state of a cloud (GitHub Actions) build for one project.
 *
 * Every transition is persisted by [CloudBuildStore] so the project workspace can
 * show the last known state after an app restart, network loss or process death.
 */
enum class CloudBuildStatus {
    IDLE,
    PREPARING_REPOSITORY,
    PUSHING_CHANGES,
    WAITING_FOR_ACTIONS,
    BUILDING_APK,
    RUNNING_TESTS,
    DOWNLOADING_APK,
    SUCCEEDED,
    FAILED,
    ANALYZING_ERROR,
    AI_FIXING,
    BLOCKED,
    ;

    val isTerminal: Boolean get() = this == SUCCEEDED || this == FAILED || this == BLOCKED

    val isActive: Boolean
        get() = this == PREPARING_REPOSITORY || this == PUSHING_CHANGES ||
            this == WAITING_FOR_ACTIONS || this == BUILDING_APK ||
            this == RUNNING_TESTS || this == DOWNLOADING_APK ||
            this == ANALYZING_ERROR || this == AI_FIXING
}

/** Where a project is published. One project maps to exactly one GitHub repository. */
data class ProjectRepository(
    val projectId: String,
    val fullName: String,
    val htmlUrl: String,
    val cloneUrl: String,
    val defaultBranch: String = DEFAULT_BRANCH,
    val private: Boolean = true,
    /** Commit SHA Orqen pushed (or observed) last; used to correlate workflow runs. */
    val lastPushedSha: String? = null,
    val workflowFile: String = AndroidWorkflowTemplate.WORKFLOW_PATH,
    val createdAtMillis: Long = System.currentTimeMillis(),
) {
    val owner: String get() = fullName.substringBefore('/')

    companion object {
        const val DEFAULT_BRANCH = "main"
    }
}

/** A single AI repair round performed after a failed Actions run. */
data class BuildRepairAttempt(
    val attempt: Int,
    val sha: String?,
    val summary: String,
    val diagnostics: List<BuildDiagnostic> = emptyList(),
    val atMillis: Long = System.currentTimeMillis(),
)

/**
 * Persisted cloud build record for a project. This is the single source of truth
 * for the workspace build card, the chat delivery card and crash recovery.
 */
data class CloudBuildRecord(
    val projectId: String,
    val chatId: String? = null,
    /** Stable Task ID preserved across Build → Analyze → Auto-Fix → Rebuild. */
    val taskId: String? = null,
    /** Stable ChatMessage ID this build result is bound to when published inline in chat. */
    val messageId: String? = null,
    val status: CloudBuildStatus = CloudBuildStatus.IDLE,
    val message: String? = null,
    /** Language-independent identity of [message]; null for legacy or free-form messages. */
    val messageKey: CloudMessageKey? = null,
    val messageArgs: List<String> = emptyList(),
    val repositoryFullName: String? = null,
    val branch: String? = null,
    val runId: Long? = null,
    val workflowId: Long? = null,
    val headSha: String? = null,
    val runNumber: Int? = null,
    val runHtmlUrl: String? = null,
    val startedAtMillis: Long? = null,
    val finishedAtMillis: Long? = null,
    val apkPath: String? = null,
    val apkSha256: String? = null,
    val apkSizeBytes: Long? = null,
    val apkPackageName: String? = null,
    val apkVersionName: String? = null,
    val attempt: Int = 0,
    val retryBudget: Int = CloudBuildConfig.DEFAULT_MAX_REPAIR_ATTEMPTS,
    val blockedReason: UnrecoverableBuildReason? = null,
    val notifiedRunId: Long? = null,
    val lastError: String? = null,
    val logTail: String = "",
    val logFile: String? = null,
    val repairAttempts: List<BuildRepairAttempt> = emptyList(),
    /** Timestamp of the last persisted transition; used for stale-state recovery. */
    val updatedAtMillis: Long = System.currentTimeMillis(),
    /** When GitHub Actions was last polled, successful or not. */
    val lastPollAtMillis: Long = 0L,
    /** When the GitHub Actions status was last read successfully. */
    val lastSuccessfulSyncAtMillis: Long = 0L,
    /**
     * Why the last status sync failed. Non-null means the card is showing the last
     * known state rather than a freshly confirmed one, so the UI must say so instead
     * of rendering a spinner forever.
     */
    val syncError: String? = null,
    /** Consecutive failed syncs, reset as soon as one poll succeeds. */
    val syncRetryCount: Int = 0,
) {
    val isRecoverableInterrupted: Boolean
        get() = status.isActive && updatedAtMillis > 0L

    /** True when GitHub could not be reached on the most recent poll. */
    val syncIsStale: Boolean get() = !syncError.isNullOrBlank()

    /** The APK recorded for this build still exists on disk. */
    val apkFileExists: Boolean
        get() = !apkPath.isNullOrBlank() && java.io.File(apkPath).let { it.isFile && it.length() > 0L }
}

/**
 * Held AI completion summary waiting for its Cloud Build APK to succeed before
 * publishing the unified ChatMessage + CloudBuildChatResultCard and sending
 * the single completion notification. Persisted across app restarts & chat switches.
 */
data class PendingCloudCompletion(
    val projectId: String,
    val chatId: String,
    val messageId: String,
    val taskId: String = messageId,
    val summaryText: String,
    val turnTelemetryJson: String? = null,
    val workReportJson: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val buildStatus: CloudBuildStatus = CloudBuildStatus.PREPARING_REPOSITORY,
    val retryBudget: Int = CloudBuildConfig.DEFAULT_MAX_REPAIR_ATTEMPTS,
    val attemptsUsed: Int = 0,
    val blockedReason: UnrecoverableBuildReason? = null,
    val fixedIssuesSummary: List<String> = emptyList(),
    val failureMessage: String? = null,
    val published: Boolean = false,
    val notificationSent: Boolean = false,
)

/** One compiler/build diagnostic extracted from a GitHub Actions log. */
data class BuildDiagnostic(
    val message: String,
    val file: String? = null,
    val line: Int? = null,
    val column: Int? = null,
    val severity: String = "error",
) {
    /** Stable identity used to detect repeated identical failures. */
    val signature: String
        get() = listOf(file.orEmpty(), line?.toString().orEmpty(), message.trim().take(240))
            .joinToString("|")
            .lowercase()
}

data class GitHubRepositoryInfo(
    val fullName: String,
    val htmlUrl: String,
    val cloneUrl: String,
    val defaultBranch: String,
    val private: Boolean,
    val ownerLogin: String,
    /** True when the authenticated account may push (GitHub `permissions.push`). */
    val canPush: Boolean = false,
)

data class GitHubWorkflowRun(
    val id: Long,
    val workflowId: Long,
    val runNumber: Int,
    val headSha: String,
    val status: String,
    val conclusion: String?,
    val htmlUrl: String,
    val createdAt: String? = null,
    val runStartedAt: String? = null,
    val workflowName: String? = null,
    val event: String? = null,
    /** GitHub's `run_attempt`: 1 for the first try, incremented by each re-run. */
    val runAttempt: Int = 1,
) {
    val completed: Boolean get() = status.equals("completed", ignoreCase = true)
    val succeeded: Boolean get() = completed && conclusion.equals("success", ignoreCase = true)
    val inProgress: Boolean get() = status.equals("in_progress", ignoreCase = true)
    val queued: Boolean get() = status.equals("queued", ignoreCase = true) ||
        status.equals("requested", ignoreCase = true) ||
        status.equals("waiting", ignoreCase = true) ||
        status.equals("pending", ignoreCase = true)
    val waitingToStart: Boolean get() = inProgress || queued

    /** Detail shown when a run ended without success, so the UI can name the real conclusion. */
    val conclusionLabel: String
        get() = conclusion?.takeIf(String::isNotBlank) ?: status

    /** True when the run's conclusion is a failure the AI may be able to fix from the logs. */
    val failureIsActionable: Boolean
        get() = completed && !succeeded && !conclusion.equals("cancelled", ignoreCase = true) &&
            !conclusion.equals("skipped", ignoreCase = true)
}

data class GitHubJobStep(
    val name: String,
    val status: String,
    val conclusion: String?,
)

data class GitHubWorkflowJob(
    val id: Long,
    val name: String,
    val status: String,
    val conclusion: String?,
    val startedAt: String? = null,
    val completedAt: String? = null,
    val steps: List<GitHubJobStep> = emptyList(),
) {
    val failed: Boolean get() = conclusion != null &&
        !conclusion.equals("success", ignoreCase = true) &&
        !conclusion.equals("skipped", ignoreCase = true) &&
        !conclusion.equals("neutral", ignoreCase = true)
}

data class GitHubArtifact(
    val id: Long,
    val name: String,
    val sizeInBytes: Long,
    val archiveDownloadUrl: String,
    val expired: Boolean = false,
)

/** Snapshot pushed to the UI while a cloud build runs. */
data class CloudBuildProgress(
    val projectId: String,
    val status: CloudBuildStatus,
    val message: String? = null,
    val messageKey: CloudMessageKey? = null,
    val messageArgs: List<String> = emptyList(),
    val runId: Long? = null,
    val headSha: String? = null,
    val runNumber: Int? = null,
    val runHtmlUrl: String? = null,
    val attempt: Int = 0,
    val logTail: String = "",
    val record: CloudBuildRecord? = null,
)

/** Thrown when a GitHub REST call fails; carries the HTTP status for recovery decisions. */
class GitHubApiException(
    val statusCode: Int,
    val apiMessage: String,
    val rateLimited: Boolean = false,
) : Exception("GitHub API $statusCode: $apiMessage") {
    val unauthorized: Boolean get() = statusCode == 401
    val forbidden: Boolean get() = statusCode == 403
    val notFound: Boolean get() = statusCode == 404
    val conflict: Boolean get() = statusCode == 422 || statusCode == 409
}

/** Result of publishing the project to GitHub. */
data class PublishOutcome(
    val commitSha: String,
    val pushed: Boolean,
    val nothingToCommit: Boolean,
    val repository: ProjectRepository,
)

/** APK downloaded and verified from a successful GitHub Actions run. */
data class DownloadedApk(
    val file: java.io.File,
    val sha256: String,
    val sizeBytes: Long,
    val packageName: String? = null,
    val versionName: String? = null,
    val metadataFile: java.io.File? = null,
)

/** Why an automated repair loop has to stop and ask the human. */
enum class UnrecoverableBuildReason {
    GITHUB_AUTHENTICATION,
    MISSING_PERMISSIONS,
    EXHAUSTED_QUOTA,
    MISSING_SECRETS,
    GITHUB_SERVICE_UNAVAILABLE,
    NETWORK_UNAVAILABLE,
    BUILD_TIMEOUT,
    NON_ACTIONABLE_FAILURE,
    REPEATED_FAILURE,
    MAX_ATTEMPTS,
    CANCELLED,
    ;

    val messageKey: String
        get() = when (this) {
            GITHUB_AUTHENTICATION -> "cloud_unrecoverable_auth"
            MISSING_PERMISSIONS -> "cloud_unrecoverable_permissions"
            EXHAUSTED_QUOTA -> "cloud_unrecoverable_quota"
            MISSING_SECRETS -> "cloud_unrecoverable_secrets"
            GITHUB_SERVICE_UNAVAILABLE -> "cloud_unrecoverable_service"
            NETWORK_UNAVAILABLE -> "cloud_unrecoverable_network"
            BUILD_TIMEOUT -> "cloud_unrecoverable_timeout"
            NON_ACTIONABLE_FAILURE -> "cloud_unrecoverable_not_actionable"
            REPEATED_FAILURE -> "cloud_unrecoverable_repeated"
            MAX_ATTEMPTS -> "cloud_unrecoverable_max_attempts"
            CANCELLED -> "cloud_cancelled"
        }
}
