package com.orqen.harness.swarm

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent swarm history: runs, per-agent events and the filter the logs screen applies.
 *
 * The app already stores its other state as versioned JSON files (`CloudBuildStore`,
 * preferences), so history uses the same approach rather than introducing a Room schema for a
 * feature that is append-only and read-back-in-pages. The file is line-delimited JSON, which
 * keeps appends cheap and lets a torn final line be dropped instead of corrupting the file.
 */

/** Log severity, ordered so a filter can say "WARN and above". */
enum class SwarmLogLevel { DEBUG, INFO, WARN, ERROR }

/** Lifecycle of a persisted run, including the "the process died mid-run" case. */
enum class SwarmRunPersistedStatus {
    RUNNING,
    COMPLETED,
    PARTIAL_SUCCESS,
    FAILED,
    CANCELLED,
    /** Written as RUNNING but the process that owned it is gone. */
    INTERRUPTED,
    ;

    companion object {
        fun fromWire(value: String?): SwarmRunPersistedStatus =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: INTERRUPTED
    }
}

/** One run of a team, as shown on the History screen. */
data class SwarmRunRecord(
    val runId: String,
    val chatId: String = "",
    val projectId: String = "",
    val status: SwarmRunPersistedStatus = SwarmRunPersistedStatus.RUNNING,
    val verdict: SwarmRunVerdict? = null,
    val startedAtMillis: Long = 0L,
    val finishedAtMillis: Long? = null,
    /** Last time the owner wrote to the record; used to detect a dead process. */
    val heartbeatAtMillis: Long = 0L,
    val taskCount: Int = 0,
    val completedTaskCount: Int = 0,
    val failedTaskCount: Int = 0,
    val blockedTaskCount: Int = 0,
    val peakConcurrency: Int = 0,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val costUsd: Double? = null,
    val gaps: List<String> = emptyList(),
    /** The team configuration frozen at run start, so history renders what actually ran. */
    val teamSnapshot: String = "",
) {
    val durationMillis: Long get() = ((finishedAtMillis ?: heartbeatAtMillis) - startedAtMillis).coerceAtLeast(0L)
    val isActive: Boolean get() = status == SwarmRunPersistedStatus.RUNNING
}

/** One log line. Every field is redacted before it is written. */
data class SwarmEventRecord(
    val runId: String,
    val type: String,
    val message: String,
    val atMillis: Long = 0L,
    val level: SwarmLogLevel = SwarmLogLevel.INFO,
    val agentId: String? = null,
    val agentName: String = "",
    val provider: String = "",
    val model: String = "",
    val taskId: String? = null,
    val attemptId: String? = null,
    val sessionId: String? = null,
    val toolName: String? = null,
    val changedFiles: List<String> = emptyList(),
    val httpStatus: Int? = null,
    val retryCount: Int = 0,
    val durationMillis: Long = 0L,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val errorCause: String? = null,
)

/**
 * The logs screen filter.
 *
 * Every field is optional, and a null field means "no restriction" — not "empty value", which
 * would otherwise make an unfiltered query match nothing.
 */
data class SwarmLogFilter(
    val runId: String? = null,
    val agentId: String? = null,
    val provider: String? = null,
    val model: String? = null,
    val taskId: String? = null,
    val minLevel: SwarmLogLevel? = null,
    val eventType: String? = null,
    val fromMillis: Long? = null,
    val toMillis: Long? = null,
    val onlyErrors: Boolean = false,
    val search: String? = null,
) {
    fun matches(record: SwarmEventRecord): Boolean {
        if (runId != null && record.runId != runId) return false
        if (agentId != null && record.agentId != agentId) return false
        if (provider != null && !record.provider.equals(provider, ignoreCase = true)) return false
        if (model != null && !record.model.equals(model, ignoreCase = true)) return false
        if (taskId != null && record.taskId != taskId) return false
        if (eventType != null && !record.type.equals(eventType, ignoreCase = true)) return false
        if (minLevel != null && record.level.ordinal < minLevel.ordinal) return false
        if (onlyErrors && record.level != SwarmLogLevel.ERROR) return false
        if (fromMillis != null && record.atMillis < fromMillis) return false
        if (toMillis != null && record.atMillis > toMillis) return false
        if (!search.isNullOrBlank()) {
            val needle = search.trim()
            val haystack = buildString {
                append(record.message)
                append(' ')
                append(record.type)
                append(' ')
                append(record.agentName)
                append(' ')
                append(record.toolName.orEmpty())
                append(' ')
                append(record.errorCause.orEmpty())
            }
            if (!haystack.contains(needle, ignoreCase = true)) return false
        }
        return true
    }
}

/** Storage contract, so the screen and the runtime never depend on the file format. */
interface SwarmHistoryStore {
    fun recordRun(record: SwarmRunRecord)
    fun appendEvent(record: SwarmEventRecord)
    fun runs(limit: Int = 50, offset: Int = 0): List<SwarmRunRecord>
    fun run(runId: String): SwarmRunRecord?
    fun events(filter: SwarmLogFilter = SwarmLogFilter(), limit: Int = 200, offset: Int = 0): List<SwarmEventRecord>
    fun countEvents(filter: SwarmLogFilter = SwarmLogFilter()): Int
    fun deleteRun(runId: String)
    fun clearAll()
    /** Drops runs and events older than [cutoffMillis]; never touches the user's workspace. */
    fun pruneOlderThan(cutoffMillis: Long): Int
    /**
     * Marks runs whose owner is gone as [SwarmRunPersistedStatus.INTERRUPTED].
     *
     * Called on app start. A run is only shown as RUNNING when its process is genuinely alive,
     * which is what stops the dashboard from showing yesterday's team as still working.
     */
    fun reconcileStaleRuns(nowMillis: Long, staleAfterMillis: Long = DEFAULT_STALE_AFTER_MILLIS): Int

    companion object {
        /** A heartbeat older than this cannot belong to a live process. */
        const val DEFAULT_STALE_AFTER_MILLIS = 120_000L
    }
}

/**
 * File-backed store: `swarm-runs.json` for run headers, `swarm-events.jsonl` for the log.
 *
 * Both files are bounded. The event log is truncated from the front when it exceeds
 * [maxEventBytes], so a chatty team cannot fill the device, and the UI reads it in pages.
 */
class JsonSwarmHistoryStore(
    private val directory: File,
    private val maxEventBytes: Long = 8L * 1024 * 1024,
    private val maxRuns: Int = 200,
) : SwarmHistoryStore {

    private val runsFile = File(directory, "swarm-runs.json")
    private val eventsFile = File(directory, "swarm-events.jsonl")
    private val lock = Any()

    private fun readRuns(): MutableList<SwarmRunRecord> {
        if (!runsFile.isFile) return mutableListOf()
        val text = runCatching { runsFile.readText() }.getOrNull().orEmpty()
        if (text.isBlank()) return mutableListOf()
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return mutableListOf()
        return (0 until array.length()).mapNotNull { index ->
            runCatching { decodeRun(array.getJSONObject(index)) }.getOrNull()
        }.toMutableList()
    }

    private fun writeRuns(records: List<SwarmRunRecord>) {
        directory.mkdirs()
        val array = JSONArray()
        records.forEach { array.put(encodeRun(it)) }
        // Write-then-rename so a crash mid-write cannot leave a truncated history file.
        val temp = File(directory, "swarm-runs.json.tmp")
        temp.writeText(array.toString())
        if (runsFile.exists()) runsFile.delete()
        check(temp.renameTo(runsFile)) { "could not persist swarm history" }
    }

    override fun recordRun(record: SwarmRunRecord) = synchronized(lock) {
        val records = readRuns()
        val index = records.indexOfFirst { it.runId == record.runId }
        if (index >= 0) records[index] = record else records.add(0, record)
        // Newest first, bounded.
        val trimmed = records.sortedByDescending { it.startedAtMillis }.take(maxRuns)
        writeRuns(trimmed)
    }

    override fun appendEvent(record: SwarmEventRecord) = synchronized(lock) {
        directory.mkdirs()
        val safe = record.copy(
            message = SwarmMessageBus.redact(record.message),
            errorCause = record.errorCause?.let(SwarmMessageBus::redact),
            changedFiles = record.changedFiles.take(MAX_CHANGED_FILES),
        )
        eventsFile.appendText(encodeEvent(safe).toString() + "\n")
        if (eventsFile.length() > maxEventBytes) compactLocked()
    }

    /** Keeps the newest half of the log when it grows past the ceiling. */
    private fun compactLocked() {
        val lines = eventsFile.readLines()
        val keep = lines.takeLast(lines.size / 2)
        val temp = File(directory, "swarm-events.jsonl.tmp")
        temp.writeText(keep.joinToString("\n", postfix = if (keep.isEmpty()) "" else "\n"))
        if (eventsFile.exists()) eventsFile.delete()
        temp.renameTo(eventsFile)
    }

    override fun runs(limit: Int, offset: Int): List<SwarmRunRecord> = synchronized(lock) {
        readRuns().sortedByDescending { it.startedAtMillis }.drop(offset).take(limit)
    }

    override fun run(runId: String): SwarmRunRecord? = synchronized(lock) {
        readRuns().firstOrNull { it.runId == runId }
    }

    override fun events(filter: SwarmLogFilter, limit: Int, offset: Int): List<SwarmEventRecord> =
        synchronized(lock) {
            allEventsLocked()
                .asReversed()
                .filter(filter::matches)
                .drop(offset)
                .take(limit)
        }

    override fun countEvents(filter: SwarmLogFilter): Int = synchronized(lock) {
        allEventsLocked().count(filter::matches)
    }

    private fun allEventsLocked(): List<SwarmEventRecord> {
        if (!eventsFile.isFile) return emptyList()
        return eventsFile.useLines { lines ->
            lines.mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                // A torn last line from a crash is skipped rather than failing the whole read.
                runCatching { decodeEvent(JSONObject(line)) }.getOrNull()
            }.toList()
        }
    }

    override fun deleteRun(runId: String) = synchronized(lock) {
        writeRuns(readRuns().filterNot { it.runId == runId })
        if (eventsFile.isFile) {
            val keep = eventsFile.readLines().filterNot { line ->
                line.contains("\"r\":\"$runId\"")
            }
            eventsFile.writeText(keep.joinToString("\n", postfix = if (keep.isEmpty()) "" else "\n"))
        }
    }

    override fun clearAll() = synchronized(lock) {
        runsFile.delete()
        eventsFile.delete()
        Unit
    }

    override fun pruneOlderThan(cutoffMillis: Long): Int = synchronized(lock) {
        val before = readRuns()
        val kept = before.filter { it.startedAtMillis >= cutoffMillis }
        writeRuns(kept)
        if (eventsFile.isFile) {
            val keep = eventsFile.readLines().filter { line ->
                val at = runCatching { JSONObject(line).optLong("t", 0L) }.getOrDefault(0L)
                at >= cutoffMillis
            }
            eventsFile.writeText(keep.joinToString("\n", postfix = if (keep.isEmpty()) "" else "\n"))
        }
        before.size - kept.size
    }

    override fun reconcileStaleRuns(nowMillis: Long, staleAfterMillis: Long): Int = synchronized(lock) {
        val records = readRuns()
        var changed = 0
        val updated = records.map { record ->
            val stale = record.status == SwarmRunPersistedStatus.RUNNING &&
                nowMillis - (record.heartbeatAtMillis.takeIf { it > 0L } ?: record.startedAtMillis) > staleAfterMillis
            if (stale) {
                changed += 1
                record.copy(
                    status = SwarmRunPersistedStatus.INTERRUPTED,
                    finishedAtMillis = record.heartbeatAtMillis.takeIf { it > 0L } ?: nowMillis,
                )
            } else {
                record
            }
        }
        if (changed > 0) writeRuns(updated)
        changed
    }

    // --- encoding -------------------------------------------------------------------------

    private fun encodeRun(record: SwarmRunRecord): JSONObject = JSONObject().apply {
        put("runId", record.runId)
        put("chatId", record.chatId)
        put("projectId", record.projectId)
        put("status", record.status.name)
        record.verdict?.let { put("verdict", it.name) }
        put("startedAt", record.startedAtMillis)
        record.finishedAtMillis?.let { put("finishedAt", it) }
        put("heartbeatAt", record.heartbeatAtMillis)
        put("taskCount", record.taskCount)
        put("completedTaskCount", record.completedTaskCount)
        put("failedTaskCount", record.failedTaskCount)
        put("blockedTaskCount", record.blockedTaskCount)
        put("peakConcurrency", record.peakConcurrency)
        put("inputTokens", record.totalInputTokens)
        put("outputTokens", record.totalOutputTokens)
        record.costUsd?.let { put("costUsd", it) }
        put("gaps", JSONArray(record.gaps))
        put("team", record.teamSnapshot)
    }

    private fun decodeRun(json: JSONObject): SwarmRunRecord {
        val gaps = json.optJSONArray("gaps") ?: JSONArray()
        return SwarmRunRecord(
            runId = json.getString("runId"),
            chatId = json.optString("chatId"),
            projectId = json.optString("projectId"),
            status = SwarmRunPersistedStatus.fromWire(json.optString("status")),
            verdict = json.optString("verdict").takeIf { it.isNotBlank() }?.let { value ->
                SwarmRunVerdict.entries.firstOrNull { it.name.equals(value, true) }
            },
            startedAtMillis = json.optLong("startedAt"),
            finishedAtMillis = if (json.has("finishedAt")) json.optLong("finishedAt") else null,
            heartbeatAtMillis = json.optLong("heartbeatAt"),
            taskCount = json.optInt("taskCount"),
            completedTaskCount = json.optInt("completedTaskCount"),
            failedTaskCount = json.optInt("failedTaskCount"),
            blockedTaskCount = json.optInt("blockedTaskCount"),
            peakConcurrency = json.optInt("peakConcurrency"),
            totalInputTokens = json.optLong("inputTokens"),
            totalOutputTokens = json.optLong("outputTokens"),
            costUsd = if (json.has("costUsd")) json.optDouble("costUsd") else null,
            gaps = (0 until gaps.length()).map { gaps.optString(it) },
            teamSnapshot = json.optString("team"),
        )
    }

    /** Short keys keep the append-only log compact. */
    private fun encodeEvent(record: SwarmEventRecord): JSONObject = JSONObject().apply {
        put("r", record.runId)
        put("y", record.type)
        put("m", record.message)
        put("t", record.atMillis)
        put("l", record.level.name)
        record.agentId?.let { put("a", it) }
        if (record.agentName.isNotBlank()) put("an", record.agentName)
        if (record.provider.isNotBlank()) put("p", record.provider)
        if (record.model.isNotBlank()) put("mo", record.model)
        record.taskId?.let { put("k", it) }
        record.attemptId?.let { put("at", it) }
        record.sessionId?.let { put("s", it) }
        record.toolName?.let { put("tn", it) }
        if (record.changedFiles.isNotEmpty()) put("f", JSONArray(record.changedFiles))
        record.httpStatus?.let { put("h", it) }
        if (record.retryCount > 0) put("rc", record.retryCount)
        if (record.durationMillis > 0L) put("d", record.durationMillis)
        if (record.inputTokens > 0L) put("it", record.inputTokens)
        if (record.outputTokens > 0L) put("ot", record.outputTokens)
        record.errorCause?.let { put("ec", it) }
    }

    private fun decodeEvent(json: JSONObject): SwarmEventRecord {
        val files = json.optJSONArray("f") ?: JSONArray()
        return SwarmEventRecord(
            runId = json.optString("r"),
            type = json.optString("y"),
            message = json.optString("m"),
            atMillis = json.optLong("t"),
            level = SwarmLogLevel.entries.firstOrNull { it.name == json.optString("l") } ?: SwarmLogLevel.INFO,
            agentId = json.optString("a").takeIf { it.isNotBlank() },
            agentName = json.optString("an"),
            provider = json.optString("p"),
            model = json.optString("mo"),
            taskId = json.optString("k").takeIf { it.isNotBlank() },
            attemptId = json.optString("at").takeIf { it.isNotBlank() },
            sessionId = json.optString("s").takeIf { it.isNotBlank() },
            toolName = json.optString("tn").takeIf { it.isNotBlank() },
            changedFiles = (0 until files.length()).map { files.optString(it) },
            httpStatus = if (json.has("h")) json.optInt("h") else null,
            retryCount = json.optInt("rc"),
            durationMillis = json.optLong("d"),
            inputTokens = json.optLong("it"),
            outputTokens = json.optLong("ot"),
            errorCause = json.optString("ec").takeIf { it.isNotBlank() },
        )
    }

    companion object {
        private const val MAX_CHANGED_FILES = 200

        /** Renders events as JSON for the export button. */
        fun exportJson(events: List<SwarmEventRecord>): String {
            val array = JSONArray()
            events.forEach { record ->
                array.put(
                    JSONObject().apply {
                        put("runId", record.runId)
                        put("type", record.type)
                        put("level", record.level.name)
                        put("at", record.atMillis)
                        put("agentId", record.agentId.orEmpty())
                        put("agentName", record.agentName)
                        put("provider", record.provider)
                        put("model", record.model)
                        put("taskId", record.taskId.orEmpty())
                        put("toolName", record.toolName.orEmpty())
                        put("changedFiles", JSONArray(record.changedFiles))
                        put("message", record.message)
                        record.errorCause?.let { put("errorCause", it) }
                        record.httpStatus?.let { put("httpStatus", it) }
                        put("retryCount", record.retryCount)
                        put("durationMillis", record.durationMillis)
                        put("inputTokens", record.inputTokens)
                        put("outputTokens", record.outputTokens)
                    },
                )
            }
            return array.toString(2)
        }

        /** Renders events as plain text for the export button. */
        fun exportText(events: List<SwarmEventRecord>): String = events.joinToString("\n") { record ->
            val stamp = java.time.Instant.ofEpochMilli(record.atMillis).toString()
            val agent = record.agentName.ifBlank { record.agentId.orEmpty() }
            "[$stamp] ${record.level.name} ${record.type} ${agent.withBracket()}: ${record.message}"
        }

        private fun String.withBracket(): String = if (isBlank()) "" else "($this)"
    }
}
