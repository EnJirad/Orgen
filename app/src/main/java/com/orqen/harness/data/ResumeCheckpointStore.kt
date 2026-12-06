package com.orqen.harness.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** What kind of operation a checkpoint row describes. */
enum class CheckpointOperation(val id: String) {
    FILE_EDIT("file_edit"),
    TERMINAL_COMMAND("terminal_command"),
    MCP_TOOL_CALL("mcp_tool_call"),
    GIT_OPERATION("git_operation"),
    CLOUD_BUILD("cloud_build"),
    APK_DOWNLOAD("apk_download"),
    SWARM_TASK("swarm_task"),
    ;

    companion object {
        fun fromId(id: String?): CheckpointOperation =
            entries.firstOrNull { it.id == id } ?: TERMINAL_COMMAND
    }
}

/** Lifecycle of one operation, as far as Orqen can observe it. */
enum class CheckpointStatus(val id: String) {
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed"),
    /** Started, but the app stopped before the outcome was observed. */
    UNCERTAIN("uncertain"),
    ;

    companion object {
        fun fromId(id: String?): CheckpointStatus =
            entries.firstOrNull { it.id == id } ?: UNCERTAIN
    }
}

/**
 * One recorded operation.
 *
 * [callId] is stable for the life of the attempt, so a resumed agent can tell
 * "this already ran" from "this needs to be checked". [resultDigest] is a short,
 * non-secret summary — never a credential or full file body.
 */
data class ResumeCheckpoint(
    val callId: String = UUID.randomUUID().toString(),
    val operation: CheckpointOperation,
    val status: CheckpointStatus,
    val summary: String,
    val resultDigest: String = "",
    val startedAtMillis: Long = System.currentTimeMillis(),
    val finishedAtMillis: Long? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("callId", callId)
        .put("operation", operation.id)
        .put("status", status.id)
        .put("summary", summary)
        .put("resultDigest", resultDigest)
        .put("startedAtMillis", startedAtMillis)
        .put("finishedAtMillis", finishedAtMillis ?: -1L)

    companion object {
        fun fromJson(json: JSONObject): ResumeCheckpoint = ResumeCheckpoint(
            callId = json.optString("callId").ifBlank { UUID.randomUUID().toString() },
            operation = CheckpointOperation.fromId(json.optString("operation")),
            status = CheckpointStatus.fromId(json.optString("status")),
            summary = json.optString("summary"),
            resultDigest = json.optString("resultDigest"),
            startedAtMillis = json.optLong("startedAtMillis"),
            finishedAtMillis = json.optLong("finishedAtMillis", -1L).takeIf { it > 0L },
        )
    }
}

/**
 * Persisted operation ledger used when resuming interrupted work.
 *
 * Completed rows are authoritative: the resumed agent must not repeat them.
 * Rows still marked [CheckpointStatus.RUNNING] when the process died are
 * re-labelled [CheckpointStatus.UNCERTAIN] on load, so the agent inspects the
 * real state before acting again.
 */
class ResumeCheckpointStore(private val preferences: AppPreferences) {

    private fun keyFor(chatKey: String) = "resume_checkpoints_$chatKey"

    fun load(chatKey: String): List<ResumeCheckpoint> {
        if (chatKey.isBlank()) return emptyList()
        val raw = preferences.rawString(keyFor(chatKey))
        if (raw.isBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val rows = (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let(ResumeCheckpoint::fromJson)
        }
        return rows.map {
            if (it.status == CheckpointStatus.RUNNING) {
                it.copy(status = CheckpointStatus.UNCERTAIN, finishedAtMillis = System.currentTimeMillis())
            } else {
                it
            }
        }
    }

    fun save(chatKey: String, entries: List<ResumeCheckpoint>) {
        if (chatKey.isBlank()) return
        val capped = entries.takeLast(MAX_ENTRIES)
        preferences.putRawString(keyFor(chatKey), JSONArray(capped.map { it.toJson() }).toString())
    }

    fun record(chatKey: String, entry: ResumeCheckpoint) {
        if (chatKey.isBlank()) return
        val current = load(chatKey).filterNot { it.callId == entry.callId }
        save(chatKey, current + entry)
    }

    fun complete(
        chatKey: String,
        callId: String,
        status: CheckpointStatus,
        resultDigest: String = "",
    ) {
        if (chatKey.isBlank()) return
        val current = load(chatKey)
        val updated = current.map {
            if (it.callId == callId) {
                it.copy(
                    status = status,
                    resultDigest = resultDigest.take(MAX_DIGEST_CHARS),
                    finishedAtMillis = System.currentTimeMillis(),
                )
            } else {
                it
            }
        }
        save(chatKey, updated)
    }

    fun clear(chatKey: String) {
        if (chatKey.isNotBlank()) preferences.putRawString(keyFor(chatKey), "")
    }

    /**
     * Resume context appended to the agent prompt.
     *
     * Lists completed operations as authoritative and unfinished ones as needing
     * verification, so a resumed run does not repeat a successful side effect.
     */
    fun resumeContext(chatKey: String): String = ResumeCheckpointPrompt.build(load(chatKey))

    private companion object {
        const val MAX_ENTRIES = 200
        const val MAX_DIGEST_CHARS = 200
    }
}

/**
 * Renders the checkpoint ledger as the prompt block that tells a resumed agent what already ran.
 *
 * This is the last line of defence against a repeated side effect. Completed rows are stated as
 * authoritative so the agent does not write, deploy or send payment twice; rows whose outcome was
 * never observed are stated as needing an inspection first; failed rows are the only ones it may
 * retry.
 */
object ResumeCheckpointPrompt {

    const val MAX_PROMPT_ENTRIES = 30

    fun build(entries: List<ResumeCheckpoint>): String {
        if (entries.isEmpty()) return ""
        val completed = entries.filter { it.status == CheckpointStatus.COMPLETED }
        val uncertain = entries.filter {
            it.status == CheckpointStatus.UNCERTAIN || it.status == CheckpointStatus.RUNNING
        }
        val failed = entries.filter { it.status == CheckpointStatus.FAILED }
        if (completed.isEmpty() && uncertain.isEmpty() && failed.isEmpty()) return ""
        return buildString {
            appendLine("## Saved progress for this chat")
            if (completed.isNotEmpty()) {
                appendLine("Completed operations (authoritative — do not repeat them):")
                completed.takeLast(MAX_PROMPT_ENTRIES).forEach { entry ->
                    appendLine(
                        "- [${entry.operation.id}] ${entry.summary}" +
                            entry.resultDigest.takeIf { it.isNotBlank() }?.let { " → $it" }.orEmpty(),
                    )
                }
            }
            if (uncertain.isNotEmpty()) {
                appendLine("Operations with an unknown outcome (inspect before acting):")
                uncertain.takeLast(MAX_PROMPT_ENTRIES).forEach { entry ->
                    appendLine("- [${entry.operation.id}] ${entry.summary}")
                }
            }
            if (failed.isNotEmpty()) {
                appendLine("Failed operations (safe to retry after fixing the cause):")
                failed.takeLast(MAX_PROMPT_ENTRIES).forEach { entry ->
                    appendLine("- [${entry.operation.id}] ${entry.summary}")
                }
            }
        }.trim()
    }
}
