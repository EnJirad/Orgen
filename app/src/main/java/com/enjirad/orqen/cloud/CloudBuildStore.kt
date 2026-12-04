package com.enjirad.orqen.cloud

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

    /** Clears cloud state for a project (repository link and build record). */
    fun clearProject(projectId: String) {
        removeRepository(projectId)
        removeRecord(projectId)
    }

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
        val json = JSONObject(raw)
        CloudBuildRecord(
            projectId = json.getString("projectId"),
            chatId = json.optString("chatId").takeIf(String::isNotBlank),
            status = runCatching { CloudBuildStatus.valueOf(json.optString("status")) }
                .getOrDefault(CloudBuildStatus.IDLE),
            message = json.optString("message").takeIf(String::isNotBlank),
            messageKey = CloudMessageKey.fromName(json.optString("messageKey").takeIf(String::isNotBlank)),
            messageArgs = json.optJSONArray("messageArgs")?.let { array ->
                (0 until array.length()).mapNotNull { index -> array.optString(index).takeIf(String::isNotBlank) }
            }.orEmpty(),
            repositoryFullName = json.optString("repositoryFullName").takeIf(String::isNotBlank),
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
            lastError = json.optString("lastError").takeIf(String::isNotBlank),
            logTail = json.optString("logTail"),
            logFile = json.optString("logFile").takeIf(String::isNotBlank),
            repairAttempts = json.optJSONArray("repairAttempts")?.let { array ->
                (0 until array.length()).mapNotNull { index ->
                    runCatching { parseRepairAttempt(array.getJSONObject(index)) }.getOrNull()
                }
            }.orEmpty(),
            updatedAtMillis = json.optLong("updatedAtMillis", 0L),
        )
    }.getOrNull()

    private fun parseRepairAttempt(json: JSONObject): BuildRepairAttempt = BuildRepairAttempt(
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

    private fun CloudBuildRecord.toJson(): JSONObject = JSONObject().apply {
        put("projectId", projectId)
        put("chatId", chatId.orEmpty())
        put("status", status.name)
        put("message", message.orEmpty())
        put("messageKey", messageKey?.name.orEmpty())
        put("messageArgs", JSONArray().apply { messageArgs.forEach(::put) })
        put("repositoryFullName", repositoryFullName.orEmpty())
        put("runId", runId ?: 0L)
        put("workflowId", workflowId ?: 0L)
        put("headSha", headSha.orEmpty())
        put("runNumber", runNumber ?: 0)
        put("runHtmlUrl", runHtmlUrl.orEmpty())
        put("startedAtMillis", startedAtMillis ?: 0L)
        put("finishedAtMillis", finishedAtMillis ?: 0L)
        put("apkPath", apkPath.orEmpty())
        put("apkSha256", apkSha256.orEmpty())
        put("apkSizeBytes", apkSizeBytes ?: 0L)
        put("apkPackageName", apkPackageName.orEmpty())
        put("apkVersionName", apkVersionName.orEmpty())
        put("attempt", attempt)
        put("lastError", lastError.orEmpty())
        put("logTail", logTail)
        put("logFile", logFile.orEmpty())
        put("updatedAtMillis", updatedAtMillis)
        put("repairAttempts", JSONArray().apply {
            repairAttempts.forEach { attempt ->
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

    companion object {
        private const val REPOSITORY_PREFIX = "repository:"
        private const val RECORD_PREFIX = "record:"
        private const val BUILD_ONLY_KEY = "settings:github_actions_build_only"

        fun create(context: Context): CloudBuildStore =
            CloudBuildStore(SharedPreferencesCloudBuildStorage(context))
    }
}
