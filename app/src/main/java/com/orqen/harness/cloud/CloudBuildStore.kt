package com.orqen.harness.cloud

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Minimal string storage so cloud build persistence is unit-testable. */
interface CloudBuildStorage {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    fun keys(): Set<String>
}

class SharedPreferencesCloudBuildStorage(context: Context) : CloudBuildStorage {
    private val preferences = context.getSharedPreferences("orqen_cloud_build", Context.MODE_PRIVATE)
    override fun get(key: String): String? = preferences.getString(key, null)
    override fun put(key: String, value: String) = preferences.edit().putString(key, value).commit().let { }
    override fun remove(key: String) = preferences.edit().remove(key).commit().let { }
    override fun keys(): Set<String> = preferences.all.keys
}

/**
 * Persists repository metadata, the latest build record and repair history,
 * keyed by project id so two projects can never share a repository record.
 */
class CloudBuildStore(private val storage: CloudBuildStorage) {
    fun saveRepository(repository: ProjectRepository) {
        storage.put(repositoryKey(repository.projectId), repository.toJson().toString())
    }

    fun loadRepository(projectId: String): ProjectRepository? =
        storage.get(repositoryKey(projectId))?.let(::parseRepository)

    fun repositories(): List<ProjectRepository> = storage.keys()
        .filter { it.startsWith(REPOSITORY_PREFIX) }
        .mapNotNull { key -> storage.get(key)?.let(::parseRepository) }

    fun removeRepository(projectId: String) {
        storage.remove(repositoryKey(projectId))
    }

    fun saveRecord(record: CloudBuildRecord) {
        storage.put(recordKey(record.projectId), record.toJson().toString())
    }

    fun loadRecord(projectId: String): CloudBuildRecord? =
        storage.get(recordKey(projectId))?.let(::parseRecord)

    fun records(): List<CloudBuildRecord> = storage.keys()
        .filter { it.startsWith(RECORD_PREFIX) }
        .mapNotNull { key -> storage.get(key)?.let(::parseRecord) }

    fun removeRecord(projectId: String) {
        storage.remove(recordKey(projectId))
    }

    /**
     * "GitHub Actions Build Only" is an app-wide preference: when enabled, every
     * Android APK build is executed on GitHub Actions and never by local Gradle.
     */
    var buildOnlyEnabled: Boolean
        get() = storage.get(BUILD_ONLY_KEY) == "true"
        set(value) {
            storage.put(BUILD_ONLY_KEY, value.toString())
        }

    /** Configurable automatic build-fix retry budget (clamped 1..10, default 5). */
    var retryBudget: Int
        get() = storage.get(RETRY_BUDGET_KEY)?.toIntOrNull()?.coerceIn(1, 10)
            ?: CloudBuildConfig.DEFAULT_MAX_REPAIR_ATTEMPTS
        set(value) {
            storage.put(RETRY_BUDGET_KEY, value.coerceIn(1, 10).toString())
        }

    /** Deduplication guard so a verified build run never sends more than one completion notification. */
    fun hasNotified(projectId: String, runId: Long): Boolean =
        storage.get(notifiedRunKey(projectId))?.toLongOrNull() == runId

    fun markNotified(projectId: String, runId: Long) {
        storage.put(notifiedRunKey(projectId), runId.toString())
    }

    /** Clears cloud state for a project (repository link and build record). */
    fun clearProject(projectId: String) {
        removeRepository(projectId)
        removeRecord(projectId)
        storage.keys()
            .filter { it.startsWith("$PENDING_PREFIX$projectId/") }
            .forEach(storage::remove)
    }

    fun savePendingCompletion(pending: PendingCloudCompletion) {
        storage.put(pendingKey(pending.projectId, pending.chatId), pending.toJson().toString())
    }

    fun loadPendingCompletion(projectId: String, chatId: String): PendingCloudCompletion? =
        storage.get(pendingKey(projectId, chatId))?.let(::parsePendingCompletion)

    fun clearPendingCompletion(projectId: String, chatId: String) {
        storage.remove(pendingKey(projectId, chatId))
    }

    /** Persistent idempotency guard so Orqen never dispatches the same commit SHA twice. */
    fun hasDispatched(projectId: String, sha: String): Boolean =
        storage.get(dispatchedShaKey(projectId)) == sha

    fun markDispatched(projectId: String, sha: String) {
        storage.put(dispatchedShaKey(projectId), sha)
    }

    /**
     * Claims the single Android completion notification for a finished chat turn.
     *
     * Two independent code paths can finish the same held summary (the live build job and the
     * recovery pass that runs when the app returns to the foreground), so the claim is persisted:
     * only the first caller with a new [token] receives `true`.
     *
     * Every claimed token is remembered, not just the most recent one. Keeping only the last token
     * meant an `A -> B -> A` sequence (a task, then another task, then the first task's delayed
     * recovery pass) notified the user twice for `A`.
     */
    fun claimCompletionNotification(projectId: String, chatId: String, token: String): Boolean {
        if (token.isBlank()) return false
        val key = "$COMPLETION_NOTIFIED_PREFIX$projectId/$chatId"
        val claimed = storage.get(key).orEmpty()
            .split('\n')
            .filter { it.isNotBlank() }
        if (claimed.contains(token)) return false
        // Bounded so the preference cannot grow forever in a long-lived chat.
        val updated = (claimed + token).takeLast(MAX_CLAIMED_NOTIFICATIONS)
        storage.put(key, updated.joinToString("\n"))
        return true
    }

    private fun pendingKey(projectId: String, chatId: String) = "$PENDING_PREFIX$projectId/$chatId"
    private fun notifiedRunKey(projectId: String) = "$NOTIFIED_RUN_PREFIX$projectId"
    private fun dispatchedShaKey(projectId: String) = "$DISPATCHED_SHA_PREFIX$projectId"

    private fun repositoryKey(projectId: String) = "$REPOSITORY_PREFIX$projectId"
    private fun recordKey(projectId: String) = "$RECORD_PREFIX$projectId"

    private fun parseRepository(raw: String): ProjectRepository? = runCatching {
        val json = JSONObject(raw)
        ProjectRepository(
            projectId = json.getString("projectId"),
            fullName = json.getString("fullName"),
            htmlUrl = json.optString("htmlUrl"),
            cloneUrl = json.optString("cloneUrl"),
            defaultBranch = json.optString("defaultBranch", ProjectRepository.DEFAULT_BRANCH)
                .ifBlank { ProjectRepository.DEFAULT_BRANCH },
            private = json.optBoolean("private", true),
            lastPushedSha = json.optString("lastPushedSha").takeIf(String::isNotBlank),
            workflowFile = json.optString("workflowFile", AndroidWorkflowTemplate.WORKFLOW_PATH)
                .ifBlank { AndroidWorkflowTemplate.WORKFLOW_PATH },
            createdAtMillis = json.optLong("createdAtMillis", 0L),
        )
    }.getOrNull()

    private fun ProjectRepository.toJson(): JSONObject = JSONObject().apply {
        put("projectId", projectId)
        put("fullName", fullName)
        put("htmlUrl", htmlUrl)
        put("cloneUrl", cloneUrl)
        put("defaultBranch", defaultBranch)
        put("private", private)
        put("lastPushedSha", lastPushedSha.orEmpty())
        put("workflowFile", workflowFile)
        put("createdAtMillis", createdAtMillis)
    }

    private fun parseRecord(raw: String): CloudBuildRecord? = runCatching {
        parseRecordJson(JSONObject(raw))
    }.getOrNull()

    private fun parsePendingCompletion(raw: String): PendingCloudCompletion? = runCatching {
        val json = JSONObject(raw)
        val messageId = json.getString("messageId")
        PendingCloudCompletion(
            projectId = json.getString("projectId"),
            chatId = json.getString("chatId"),
            messageId = messageId,
            taskId = json.optString("taskId").ifBlank { messageId },
            summaryText = json.optString("summaryText"),
            turnTelemetryJson = json.optString("turnTelemetryJson").takeIf(String::isNotBlank),
            workReportJson = json.optString("workReportJson").takeIf(String::isNotBlank),
            createdAtMillis = json.optLong("createdAtMillis", 0L),
            buildStatus = runCatching { CloudBuildStatus.valueOf(json.optString("buildStatus")) }
                .getOrDefault(CloudBuildStatus.PREPARING_REPOSITORY),
            retryBudget = json.optInt("retryBudget", CloudBuildConfig.DEFAULT_MAX_REPAIR_ATTEMPTS).coerceIn(1, 10),
            attemptsUsed = json.optInt("attemptsUsed", 0).coerceAtLeast(0),
            blockedReason = json.optString("blockedReason").takeIf(String::isNotBlank)?.let {
                runCatching { UnrecoverableBuildReason.valueOf(it) }.getOrNull()
            },
            fixedIssuesSummary = json.optJSONArray("fixedIssuesSummary")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf(String::isNotBlank) }
            }.orEmpty(),
            failureMessage = json.optString("failureMessage").takeIf(String::isNotBlank),
            published = json.optBoolean("published", false),
            notificationSent = json.optBoolean("notificationSent", false),
        )
    }.getOrNull()

    private fun PendingCloudCompletion.toJson(): JSONObject = JSONObject().apply {
        put("projectId", projectId)
        put("chatId", chatId)
        put("messageId", messageId)
        put("taskId", taskId)
        put("summaryText", summaryText)
        put("turnTelemetryJson", turnTelemetryJson.orEmpty())
        put("workReportJson", workReportJson.orEmpty())
        put("createdAtMillis", createdAtMillis)
        put("buildStatus", buildStatus.name)
        put("retryBudget", retryBudget)
        put("attemptsUsed", attemptsUsed)
        put("blockedReason", blockedReason?.name.orEmpty())
        put("fixedIssuesSummary", JSONArray().apply { fixedIssuesSummary.forEach(::put) })
        put("failureMessage", failureMessage.orEmpty())
        put("published", published)
        put("notificationSent", notificationSent)
    }

    private fun CloudBuildRecord.toJson(): JSONObject = encodeRecordJson(this)

    companion object {
        private const val REPOSITORY_PREFIX = "repository:"
        private const val RECORD_PREFIX = "record:"
        private const val PENDING_PREFIX = "pending:"
        private const val NOTIFIED_RUN_PREFIX = "notified_run:"
        private const val COMPLETION_NOTIFIED_PREFIX = "completion_notified:"

        /** How many finished turns per chat still get duplicate-notification protection. */
        private const val MAX_CLAIMED_NOTIFICATIONS = 32
        private const val DISPATCHED_SHA_PREFIX = "dispatched_sha:"
        private const val BUILD_ONLY_KEY = "settings:github_actions_build_only"
        private const val RETRY_BUDGET_KEY = "settings:github_actions_retry_budget"

        fun create(context: Context): CloudBuildStore =
            CloudBuildStore(SharedPreferencesCloudBuildStorage(context))

        fun encodeRecordJson(record: CloudBuildRecord): JSONObject = JSONObject().apply {
            put("projectId", record.projectId)
            put("chatId", record.chatId.orEmpty())
            put("taskId", record.taskId.orEmpty())
            put("messageId", record.messageId.orEmpty())
            put("status", record.status.name)
            put("message", record.message.orEmpty())
            put("messageKey", record.messageKey?.name.orEmpty())
            put("messageArgs", JSONArray().apply { record.messageArgs.forEach(::put) })
            put("repositoryFullName", record.repositoryFullName.orEmpty())
            put("branch", record.branch.orEmpty())
            put("runId", record.runId ?: 0L)
            put("workflowId", record.workflowId ?: 0L)
            put("headSha", record.headSha.orEmpty())
            put("runNumber", record.runNumber ?: 0)
            put("runHtmlUrl", record.runHtmlUrl.orEmpty())
            put("startedAtMillis", record.startedAtMillis ?: 0L)
            put("finishedAtMillis", record.finishedAtMillis ?: 0L)
            put("apkPath", record.apkPath.orEmpty())
            put("apkSha256", record.apkSha256.orEmpty())
            put("apkSizeBytes", record.apkSizeBytes ?: 0L)
            put("apkPackageName", record.apkPackageName.orEmpty())
            put("apkVersionName", record.apkVersionName.orEmpty())
            put("attempt", record.attempt)
            put("retryBudget", record.retryBudget)
            put("blockedReason", record.blockedReason?.name.orEmpty())
            put("notifiedRunId", record.notifiedRunId ?: 0L)
            put("lastError", record.lastError.orEmpty())
            put("logTail", record.logTail)
            put("logFile", record.logFile.orEmpty())
            put("updatedAtMillis", record.updatedAtMillis)
            put("lastPollAtMillis", record.lastPollAtMillis)
            put("lastSuccessfulSyncAtMillis", record.lastSuccessfulSyncAtMillis)
            put("syncError", record.syncError.orEmpty())
            put("syncRetryCount", record.syncRetryCount)
            put("repairAttempts", JSONArray().apply {
                record.repairAttempts.forEach { attempt ->
                    put(JSONObject().apply {
                        put("attempt", attempt.attempt)
                        put("sha", attempt.sha.orEmpty())
                        put("summary", attempt.summary)
                        put("atMillis", attempt.atMillis)
                        put("diagnostics", JSONArray().apply {
                            attempt.diagnostics.forEach { diagnostic ->
                                put(JSONObject().apply {
                                    put("message", diagnostic.message)
                                    put("file", diagnostic.file.orEmpty())
                                    put("line", diagnostic.line ?: 0)
                                    put("column", diagnostic.column ?: 0)
                                    put("severity", diagnostic.severity)
                                })
                            }
                        })
                    })
                }
            })
        }

        fun parseRecordJson(json: JSONObject): CloudBuildRecord = CloudBuildRecord(
            projectId = json.getString("projectId"),
            chatId = json.optString("chatId").takeIf(String::isNotBlank),
            taskId = json.optString("taskId").takeIf(String::isNotBlank),
            messageId = json.optString("messageId").takeIf(String::isNotBlank),
            status = runCatching { CloudBuildStatus.valueOf(json.optString("status")) }
                .getOrDefault(CloudBuildStatus.IDLE),
            message = json.optString("message").takeIf(String::isNotBlank),
            messageKey = CloudMessageKey.fromName(json.optString("messageKey").takeIf(String::isNotBlank)),
            messageArgs = json.optJSONArray("messageArgs")?.let { array ->
                (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf(String::isNotBlank) }
            }.orEmpty(),
            repositoryFullName = json.optString("repositoryFullName").takeIf(String::isNotBlank),
            branch = json.optString("branch").takeIf(String::isNotBlank),
            runId = json.optLong("runId", 0L).takeIf { it > 0L },
            workflowId = json.optLong("workflowId", 0L).takeIf { it > 0L },
            headSha = json.optString("headSha").takeIf(String::isNotBlank),
            runNumber = json.optInt("runNumber", 0).takeIf { it > 0 },
            runHtmlUrl = json.optString("runHtmlUrl").takeIf(String::isNotBlank),
            startedAtMillis = json.optLong("startedAtMillis", 0L).takeIf { it > 0L },
            finishedAtMillis = json.optLong("finishedAtMillis", 0L).takeIf { it > 0L },
            apkPath = json.optString("apkPath").takeIf(String::isNotBlank),
            apkSha256 = json.optString("apkSha256").takeIf(String::isNotBlank),
            apkSizeBytes = json.optLong("apkSizeBytes", 0L).takeIf { it > 0L },
            apkPackageName = json.optString("apkPackageName").takeIf(String::isNotBlank),
            apkVersionName = json.optString("apkVersionName").takeIf(String::isNotBlank),
            attempt = json.optInt("attempt", 0),
            retryBudget = json.optInt("retryBudget", CloudBuildConfig.DEFAULT_MAX_REPAIR_ATTEMPTS).coerceIn(1, 10),
            blockedReason = json.optString("blockedReason").takeIf(String::isNotBlank)?.let {
                runCatching { UnrecoverableBuildReason.valueOf(it) }.getOrNull()
            },
            notifiedRunId = json.optLong("notifiedRunId", 0L).takeIf { it > 0L },
            lastError = json.optString("lastError").takeIf(String::isNotBlank),
            logTail = json.optString("logTail"),
            logFile = json.optString("logFile").takeIf(String::isNotBlank),
            repairAttempts = json.optJSONArray("repairAttempts")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    runCatching { parseRepairAttemptStatic(array.getJSONObject(index)) }.getOrNull()
                }
            }.orEmpty(),
            updatedAtMillis = json.optLong("updatedAtMillis", 0L),
            lastPollAtMillis = json.optLong("lastPollAtMillis", 0L),
            lastSuccessfulSyncAtMillis = json.optLong("lastSuccessfulSyncAtMillis", 0L),
            syncError = json.optString("syncError").takeIf(String::isNotBlank),
            syncRetryCount = json.optInt("syncRetryCount", 0),
        )

        private fun parseRepairAttemptStatic(json: JSONObject): BuildRepairAttempt = BuildRepairAttempt(
            attempt = json.optInt("attempt"),
            sha = json.optString("sha").takeIf(String::isNotBlank),
            summary = json.optString("summary"),
            diagnostics = json.optJSONArray("diagnostics")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    runCatching {
                        val item = array.getJSONObject(index)
                        BuildDiagnostic(
                            message = item.optString("message"),
                            file = item.optString("file").takeIf(String::isNotBlank),
                            line = item.optInt("line", 0).takeIf { it > 0 },
                            column = item.optInt("column", 0).takeIf { it > 0 },
                            severity = item.optString("severity", "error"),
                        )
                    }.getOrNull()
                }
            }.orEmpty(),
            atMillis = json.optLong("atMillis", 0L),
        )
    }
}
