package com.orqen.harness.data

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * How far a task got, persisted so a restart continues the same step instead of replaying
 * the whole instruction.
 *
 * The order matters: [TaskResumePlanner] walks the stages forward when it decides what to do
 * after the process was reclaimed, so a task that already pushed its commit never runs the
 * model again.
 */
enum class TaskPhase(val id: String, val terminal: Boolean = false) {
    PREPARING("preparing"),
    AI_RUNNING("ai_running"),
    AI_COMPLETED("ai_completed"),
    GIT_PUSH("git_push"),
    GIT_PUSHED("git_pushed"),
    CI_RUNNING("ci_running"),
    CI_SUCCEEDED("ci_succeeded"),
    APK_DOWNLOADING("apk_downloading"),
    APK_READY("apk_ready"),
    SUMMARY("summary"),
    DONE("done", terminal = true),
    CANCELLED("cancelled", terminal = true),
    FAILED("failed", terminal = true),
    ;

    companion object {
        fun fromId(id: String?): TaskPhase = entries.firstOrNull { it.id == id } ?: PREPARING
    }
}

/**
 * One task's durable state.
 *
 * Deliberately has no field that can hold a credential: API keys, cookies, OAuth tokens and
 * authorization headers never enter this record, so nothing secret can be written to disk by
 * accident. [originalPrompt] and [partialAssistantResponse] are the user's own text.
 */
data class TaskCheckpoint(
    val taskId: String,
    val projectId: String,
    val chatId: String?,
    val providerId: String,
    val model: String,
    /** Provider-side conversation id, when the runtime exposes one, for native session resume. */
    val nativeSessionId: String? = null,
    val originalPrompt: String,
    val partialAssistantResponse: String = "",
    val phase: TaskPhase = TaskPhase.PREPARING,
    val completedSteps: List<String> = emptyList(),
    val remainingSteps: List<String> = emptyList(),
    val modifiedFiles: List<String> = emptyList(),
    val pendingToolCalls: List<String> = emptyList(),
    val gitBranch: String? = null,
    val commitSha: String? = null,
    val workflowRunId: Long? = null,
    val workflowRunAttempt: Int? = null,
    val apkReady: Boolean = false,
    val retryCount: Int = 0,
    val attempts: Int = 0,
    val startedAtMillis: Long = System.currentTimeMillis(),
    val lastCheckpointAtMillis: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("taskId", taskId)
        .put("projectId", projectId)
        .put("chatId", chatId.orEmpty())
        .put("providerId", providerId)
        .put("model", model)
        .put("nativeSessionId", nativeSessionId.orEmpty())
        .put("originalPrompt", originalPrompt)
        .put("partialAssistantResponse", partialAssistantResponse)
        .put("phase", phase.id)
        .put("completedSteps", JSONArray(completedSteps))
        .put("remainingSteps", JSONArray(remainingSteps))
        .put("modifiedFiles", JSONArray(modifiedFiles))
        .put("pendingToolCalls", JSONArray(pendingToolCalls))
        .put("gitBranch", gitBranch.orEmpty())
        .put("commitSha", commitSha.orEmpty())
        .put("workflowRunId", workflowRunId ?: -1L)
        .put("workflowRunAttempt", workflowRunAttempt ?: -1)
        .put("apkReady", apkReady)
        .put("retryCount", retryCount)
        .put("attempts", attempts)
        .put("startedAtMillis", startedAtMillis)
        .put("lastCheckpointAtMillis", lastCheckpointAtMillis)

    companion object {
        private fun JSONObject.stringList(name: String): List<String> {
            val array = optJSONArray(name) ?: return emptyList()
            return (0 until array.length()).mapNotNull { array.optString(it)?.takeIf(String::isNotBlank) }
        }

        fun fromJson(json: JSONObject): TaskCheckpoint? {
            val taskId = json.optString("taskId").takeIf(String::isNotBlank) ?: return null
            val projectId = json.optString("projectId").takeIf(String::isNotBlank) ?: return null
            return TaskCheckpoint(
                taskId = taskId,
                projectId = projectId,
                chatId = json.optString("chatId").takeIf(String::isNotBlank),
                providerId = json.optString("providerId"),
                model = json.optString("model"),
                nativeSessionId = json.optString("nativeSessionId").takeIf(String::isNotBlank),
                originalPrompt = json.optString("originalPrompt"),
                partialAssistantResponse = json.optString("partialAssistantResponse"),
                phase = TaskPhase.fromId(json.optString("phase")),
                completedSteps = json.stringList("completedSteps"),
                remainingSteps = json.stringList("remainingSteps"),
                modifiedFiles = json.stringList("modifiedFiles"),
                pendingToolCalls = json.stringList("pendingToolCalls"),
                gitBranch = json.optString("gitBranch").takeIf(String::isNotBlank),
                commitSha = json.optString("commitSha").takeIf(String::isNotBlank),
                workflowRunId = json.optLong("workflowRunId", -1L).takeIf { it > 0L },
                workflowRunAttempt = json.optInt("workflowRunAttempt", -1).takeIf { it > 0 },
                apkReady = json.optBoolean("apkReady", false),
                retryCount = json.optInt("retryCount", 0),
                attempts = json.optInt("attempts", 0),
                startedAtMillis = json.optLong("startedAtMillis", 0L),
                lastCheckpointAtMillis = json.optLong("lastCheckpointAtMillis", 0L),
            )
        }
    }
}

/** Storage behind [TaskCheckpointStore]; narrow so tests never need Android. */
interface CheckpointStorage {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun delete(key: String)
}

/**
 * Durable key/value storage on the app's private files directory.
 *
 * A checkpoint is written to a temporary file and renamed into place. `rename` is atomic on the
 * same filesystem, so a process killed mid-write leaves the previous checkpoint intact instead
 * of a truncated one — which is exactly the case this store exists for.
 */
class FileCheckpointStorage(private val directory: File) : CheckpointStorage {

    private fun fileFor(key: String): File = File(directory, "$key.json")

    private fun tempFor(key: String): File = File(directory, "$key.json.tmp")

    override fun read(key: String): String? {
        val file = fileFor(key)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()
    }

    override fun write(key: String, value: String) {
        directory.mkdirs()
        val temp = tempFor(key)
        temp.writeText(value)
        val target = fileFor(key)
        if (!temp.renameTo(target)) {
            // A rename that fails (e.g. the target exists on a picky filesystem) still must not
            // leave the old copy behind as the authority.
            target.delete()
            if (!temp.renameTo(target)) {
                target.writeText(value)
                temp.delete()
            }
        }
    }

    override fun delete(key: String) {
        fileFor(key).delete()
        tempFor(key).delete()
    }
}

/**
 * Persists one checkpoint per task, not one per chat.
 *
 * A chat can hold several tasks over its life; keying by chat would let a new task overwrite
 * the record of the one that is still running. Reads and writes are serialised on a monitor so
 * two coroutines cannot interleave a load-modify-save and lose an update.
 */
class TaskCheckpointStore(private val storage: CheckpointStorage) {

    private val lock = Any()

    fun save(checkpoint: TaskCheckpoint) {
        synchronized(lock) {
            storage.write(keyFor(checkpoint.taskId), checkpoint.toJson().toString())
            val index = readIndex().toMutableSet()
            if (index.add(checkpoint.taskId)) writeIndex(index)
        }
    }

    fun load(taskId: String): TaskCheckpoint? {
        if (taskId.isBlank()) return null
        return synchronized(lock) { readCheckpoint(taskId) }
    }

    fun clear(taskId: String) {
        synchronized(lock) {
            storage.delete(keyFor(taskId))
            val index = readIndex().toMutableSet()
            if (index.remove(taskId)) writeIndex(index)
        }
    }

    /** Every checkpoint still on disk, newest first. */
    fun loadAll(): List<TaskCheckpoint> = synchronized(lock) {
        readIndex()
            .mapNotNull { readCheckpoint(it) }
            .sortedByDescending { it.lastCheckpointAtMillis }
    }

    /**
     * The newest unfinished checkpoint for a project.
     *
     * Terminal phases are skipped: a task that finished or was cancelled must not be revived
     * when the user merely reopens the project.
     */
    fun activeForProject(projectId: String): TaskCheckpoint? = synchronized(lock) {
        readIndex()
            .mapNotNull { readCheckpoint(it) }
            .filter { it.projectId == projectId && !it.phase.terminal }
            .maxByOrNull { it.lastCheckpointAtMillis }
    }

    fun activeForChat(projectId: String, chatId: String?): TaskCheckpoint? {
        if (chatId.isNullOrBlank()) return null
        return synchronized(lock) {
            readIndex()
                .mapNotNull { readCheckpoint(it) }
                .filter { it.projectId == projectId && it.chatId == chatId && !it.phase.terminal }
                .maxByOrNull { it.lastCheckpointAtMillis }
        }
    }

    /** Drops terminal checkpoints older than [keepMillis] so the directory cannot grow forever. */
    fun prune(nowMillis: Long, keepMillis: Long) {
        synchronized(lock) {
            val survivors = mutableSetOf<String>()
            readIndex().forEach { taskId ->
                val checkpoint = readCheckpoint(taskId)
                val stale = checkpoint != null &&
                    checkpoint.phase.terminal &&
                    nowMillis - checkpoint.lastCheckpointAtMillis > keepMillis
                if (checkpoint == null || stale) {
                    storage.delete(keyFor(taskId))
                } else {
                    survivors.add(taskId)
                }
            }
            writeIndex(survivors)
        }
    }

    private fun readCheckpoint(taskId: String): TaskCheckpoint? {
        val raw = storage.read(keyFor(taskId)) ?: return null
        if (raw.isBlank()) return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        return TaskCheckpoint.fromJson(json)
    }

    private fun readIndex(): List<String> {
        val raw = storage.read(INDEX_KEY) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it)?.takeIf(String::isNotBlank) }
    }

    private fun writeIndex(ids: Set<String>) {
        storage.write(INDEX_KEY, JSONArray(ids.toList()).toString())
    }

    private fun keyFor(taskId: String): String = "task_$taskId"

    private companion object {
        const val INDEX_KEY = "task_index"
    }
}
