package com.orqen.harness.runtime

import com.orqen.harness.model.RecoveryStage
import com.orqen.harness.model.RunPhase

/**
 * Stages of the path from "the user pressed send" to "a token came back".
 *
 * Every stage reports both its start and its end with a real duration, so a run that appears to
 * hang can be attributed to one concrete step instead of "the AI is thinking". The list is
 * intentionally the same for every bridge: a shared vocabulary is what makes the numbers
 * comparable across Claude Code, DeepSeek Harness and Antigravity.
 */
enum class RunStage(val id: String) {
    REQUEST_RECEIVED("request_received"),
    PERSISTING_CHAT("persisting_chat"),
    PREPARING_WORKSPACE("preparing_workspace"),
    CREATING_CHECKPOINT("creating_checkpoint"),
    SCANNING_FILES("scanning_files"),
    BUILDING_CONTEXT("building_context"),
    PREPARING_SKILLS("preparing_skills"),
    INITIALIZING_MCP("initializing_mcp"),
    STARTING_RUNTIME("starting_runtime"),
    CONNECTING_PROVIDER("connecting_provider"),
    WAITING_FIRST_RESPONSE("waiting_first_response"),
    STREAMING("streaming"),
    EXECUTING_TOOL("executing_tool"),
}

/** One measured stage: when it began, how long it took, and how it ended. */
data class StageTiming(
    val stage: RunStage,
    val startedAtMillis: Long,
    val durationMillis: Long,
    val ok: Boolean,
    val detail: String = "",
)

/**
 * Redacted description of the last runtime failure.
 *
 * Fields are deliberately coarse: a class name, a root-cause summary, an HTTP status, an exit
 * code. Nothing here may ever carry an API key, an Authorization header or a cookie, so the
 * screen can show it in full without leaking a credential.
 */
data class RuntimeErrorDetails(
    val exceptionClass: String = "",
    val rootCause: String = "",
    val provider: String = "",
    val httpStatus: Int? = null,
    val runtimeExitCode: Int? = null,
    val sessionId: String = "",
    val attemptId: Long = 0L,
    val lastSuccessfulEvent: String = "",
    val lastToolActivity: String = "",
    val networkOnline: Boolean = true,
    val recoveryStage: String = RecoveryStage.IDLE.id,
    val atMillis: Long = 0L,
)

/** Everything the Runtime Diagnostics page shows, captured atomically. */
data class RuntimeDiagnosticsSnapshot(
    val runId: Long = 0L,
    val agent: String = "",
    val provider: String = "",
    val model: String = "",
    val sessionId: String = "",
    val phase: RunPhase = RunPhase.PREPARING_RUNTIME,
    val recoveryStage: RecoveryStage = RecoveryStage.IDLE,
    val recoveryAttempt: Int = 0,
    val recoveryMaxAttempts: Int = 0,
    val stageTimings: List<StageTiming> = emptyList(),
    val inFlightStage: RunStage? = null,
    val inFlightMillis: Long = 0L,
    val lastError: RuntimeErrorDetails? = null,
    val workspaceFileCount: Int = 0,
    val workspaceSnapshotMillis: Long = 0L,
    val checkpointMillis: Long = 0L,
    val contextChars: Int = 0,
    val contextEstimatedTokens: Int = 0,
    val promptChars: Int = 0,
    val promptEstimatedTokens: Int = 0,
    val promptTrimmed: Boolean = false,
    val mcpInitMillis: Long = 0L,
    val mcpWarnings: List<String> = emptyList(),
    val firstResponseLatencyMillis: Long? = null,
    val lastRuntimeError: String = "",
    val logs: List<String> = emptyList(),
    val updatedAtMillis: Long = 0L,
) {
    /** The stage that consumed the most time, i.e. the first place to look when a run is slow. */
    fun slowestStage(): StageTiming? = stageTimings.maxByOrNull { it.durationMillis }

    fun format(): String = buildString {
        appendLine("run=$runId agent=$agent provider=$provider model=$model")
        appendLine("phase=${phase.id} session=${sessionId.ifBlank { "-" }}")
        appendLine("recovery=${recoveryStage.id} attempt=$recoveryAttempt/$recoveryMaxAttempts")
        appendLine("workspace files=$workspaceFileCount snapshot=${workspaceSnapshotMillis}ms checkpoint=${checkpointMillis}ms")
        appendLine("context chars=$contextChars tokens≈$contextEstimatedTokens prompt chars=$promptChars tokens≈$promptEstimatedTokens trimmed=$promptTrimmed")
        appendLine("mcp init=${mcpInitMillis}ms warnings=${mcpWarnings.size}")
        appendLine("first response=${firstResponseLatencyMillis?.let { "${it}ms" } ?: "not received"}")
        appendLine("stage in flight=${inFlightStage?.id ?: "-"} ${inFlightMillis}ms")
        stageTimings.forEach { timing ->
            appendLine("  ${timing.stage.id} ${timing.durationMillis}ms ok=${timing.ok} ${timing.detail}")
        }
        lastError?.let { error ->
            appendLine("last error class=${error.exceptionClass} root=${error.rootCause}")
            appendLine("  provider=${error.provider} http=${error.httpStatus ?: "-"} exit=${error.runtimeExitCode ?: "-"}")
            appendLine("  attempt=${error.attemptId} online=${error.networkOnline} recovery=${error.recoveryStage}")
        }
    }
}

/**
 * Process-wide recorder for run startup and recovery diagnostics.
 *
 * Deliberately not per-session: the UI, the supervisor and three bridges all need to look at the
 * same numbers, and the point of the page is to describe *the last run* even after it ended.
 * All access is synchronized; the hot path is a handful of map writes per stage.
 */
object RunDiagnostics {

    private const val MAX_TIMINGS = 64
    private const val MAX_LOGS = 60

    /**
     * Monotonic clock.
     *
     * `System.nanoTime` rather than `SystemClock.elapsedRealtime` so this object stays usable
     * from plain JVM unit tests, which have no Android framework.
     */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000L }

    private val lock = Any()

    private var runCounter: Long = 0L
    private var runId: Long = 0L
    private var agent: String = ""
    private var provider: String = ""
    private var model: String = ""
    private var sessionId: String = ""
    private var phase: RunPhase = RunPhase.PREPARING_RUNTIME
    private var recoveryStage: RecoveryStage = RecoveryStage.IDLE
    private var recoveryAttempt: Int = 0
    private var recoveryMaxAttempts: Int = 0
    private var timings: MutableList<StageTiming> = mutableListOf()
    private var openStages: MutableMap<RunStage, Long> = mutableMapOf()
    private var lastError: RuntimeErrorDetails? = null
    private var workspaceFileCount: Int = 0
    private var workspaceSnapshotMillis: Long = 0L
    private var checkpointMillis: Long = 0L
    private var contextChars: Int = 0
    private var contextEstimatedTokens: Int = 0
    private var promptChars: Int = 0
    private var promptEstimatedTokens: Int = 0
    private var promptTrimmed: Boolean = false
    private var mcpInitMillis: Long = 0L
    private var mcpWarnings: MutableList<String> = mutableListOf()
    private var firstResponseLatencyMillis: Long? = null
    private var lastSuccessfulEvent: String = ""
    private var lastToolActivity: String = ""
    private var logs: ArrayDeque<String> = ArrayDeque()
    private var updatedAtMillis: Long = 0L

    /** Starts a new run: clears per-run numbers but keeps the last error for the page. */
    fun beginRun(agentName: String, providerName: String = "", modelName: String = "") = synchronized(lock) {
        runCounter += 1
        runId = runCounter
        agent = agentName
        provider = providerName
        model = modelName
        sessionId = ""
        phase = RunPhase.PREPARING_RUNTIME
        recoveryStage = RecoveryStage.IDLE
        recoveryAttempt = 0
        recoveryMaxAttempts = 0
        timings = mutableListOf()
        openStages = mutableMapOf()
        workspaceFileCount = 0
        workspaceSnapshotMillis = 0L
        checkpointMillis = 0L
        contextChars = 0
        contextEstimatedTokens = 0
        promptChars = 0
        promptEstimatedTokens = 0
        promptTrimmed = false
        mcpInitMillis = 0L
        mcpWarnings = mutableListOf()
        firstResponseLatencyMillis = null
        lastSuccessfulEvent = ""
        lastToolActivity = ""
        updatedAtMillis = clock()
        log("run #$runId started for $agentName")
    }

    fun currentRunId(): Long = synchronized(lock) { runId }

    fun noteSession(id: String) = synchronized(lock) {
        sessionId = id
        updatedAtMillis = clock()
    }

    fun noteProvider(providerName: String, modelName: String) = synchronized(lock) {
        provider = providerName
        model = modelName
        updatedAtMillis = clock()
    }

    fun enterPhase(next: RunPhase) = synchronized(lock) {
        if (phase != next) {
            phase = next
            updatedAtMillis = clock()
        }
    }

    fun enterRecovery(stage: RecoveryStage, attempt: Int, maxAttempts: Int) = synchronized(lock) {
        recoveryStage = stage
        recoveryAttempt = attempt
        recoveryMaxAttempts = maxAttempts
        updatedAtMillis = clock()
    }

    /** Records the start of [stage]; [stageFinished] measures from here. */
    fun stageStarted(stage: RunStage) = synchronized(lock) {
        openStages[stage] = clock()
        updatedAtMillis = clock()
    }

    fun stageFinished(stage: RunStage, ok: Boolean = true, detail: String = "") {
        synchronized(lock) {
            val startedAt = openStages.remove(stage) ?: return@synchronized
            val now = clock()
            timings.add(StageTiming(stage, startedAt, (now - startedAt).coerceAtLeast(0L), ok, detail))
            while (timings.size > MAX_TIMINGS) timings.removeAt(0)
            updatedAtMillis = now
        }
    }

    /**
     * Runs [block] as one measured stage, and records a failure when it throws.
     *
     * Not inline: the recorder's state is private to this object, and a public inline function
     * could not read it from another module.
     */
    fun <T> track(stage: RunStage, block: () -> T): T {
        stageStarted(stage)
        return try {
            block().also { stageFinished(stage, ok = true) }
        } catch (error: Throwable) {
            stageFinished(stage, ok = false, detail = redactedMessage(error))
            throw error
        }
    }

    fun noteWorkspace(fileCount: Int, snapshotMillis: Long, checkpointMillis: Long) = synchronized(lock) {
        workspaceFileCount = fileCount
        workspaceSnapshotMillis = snapshotMillis
        // `this.` is required: the parameter shadows the property, so the bare name would try to
        // reassign the parameter and fail to compile.
        this.checkpointMillis = checkpointMillis
        updatedAtMillis = clock()
    }

    fun noteContext(chars: Int, estimatedTokens: Int) = synchronized(lock) {
        contextChars = chars
        contextEstimatedTokens = estimatedTokens
        updatedAtMillis = clock()
    }

    fun notePrompt(chars: Int, estimatedTokens: Int, trimmed: Boolean) = synchronized(lock) {
        promptChars = chars
        promptEstimatedTokens = estimatedTokens
        promptTrimmed = trimmed
        updatedAtMillis = clock()
    }

    fun noteMcp(durationMillis: Long, warnings: List<String>) = synchronized(lock) {
        mcpInitMillis = durationMillis
        mcpWarnings = warnings.toMutableList()
        updatedAtMillis = clock()
    }

    /** Called the first time real provider output arrives, so the latency is a measured value. */
    fun noteFirstResponse() = synchronized(lock) {
        if (firstResponseLatencyMillis == null) {
            val started = openStages[RunStage.WAITING_FIRST_RESPONSE]
                ?: openStages[RunStage.CONNECTING_PROVIDER]
            firstResponseLatencyMillis = started?.let { (clock() - it).coerceAtLeast(0L) } ?: 0L
        }
        updatedAtMillis = clock()
    }

    fun noteEvent(description: String) = synchronized(lock) {
        lastSuccessfulEvent = description
        updatedAtMillis = clock()
    }

    fun noteToolActivity(description: String) = synchronized(lock) {
        lastToolActivity = description
        updatedAtMillis = clock()
    }

    fun recordError(details: RuntimeErrorDetails) = synchronized(lock) {
        lastError = details
        updatedAtMillis = clock()
        log("error ${details.exceptionClass}: ${details.rootCause}")
    }

    fun log(message: String) = synchronized(lock) {
        val stamp = clock()
        logs.addLast("[$stamp] $message")
        while (logs.size > MAX_LOGS) logs.removeFirst()
        updatedAtMillis = stamp
    }

    fun snapshot(): RuntimeDiagnosticsSnapshot = synchronized(lock) {
        val now = clock()
        val inFlight = openStages.minByOrNull { it.value }
        RuntimeDiagnosticsSnapshot(
            runId = runId,
            agent = agent,
            provider = provider,
            model = model,
            sessionId = sessionId,
            phase = phase,
            recoveryStage = recoveryStage,
            recoveryAttempt = recoveryAttempt,
            recoveryMaxAttempts = recoveryMaxAttempts,
            stageTimings = timings.toList(),
            inFlightStage = inFlight?.key,
            inFlightMillis = inFlight?.let { (now - it.value).coerceAtLeast(0L) } ?: 0L,
            lastError = lastError,
            workspaceFileCount = workspaceFileCount,
            workspaceSnapshotMillis = workspaceSnapshotMillis,
            checkpointMillis = checkpointMillis,
            contextChars = contextChars,
            contextEstimatedTokens = contextEstimatedTokens,
            promptChars = promptChars,
            promptEstimatedTokens = promptEstimatedTokens,
            promptTrimmed = promptTrimmed,
            mcpInitMillis = mcpInitMillis,
            mcpWarnings = mcpWarnings.toList(),
            firstResponseLatencyMillis = firstResponseLatencyMillis,
            lastRuntimeError = lastError?.rootCause.orEmpty(),
            logs = logs.toList(),
            updatedAtMillis = updatedAtMillis,
        )
    }

    /** Test hook: a fresh recorder state, so one test cannot inherit another's timings. */
    internal fun resetForTest() = synchronized(lock) {
        runCounter = 0
        runId = 0
        agent = ""
        provider = ""
        model = ""
        sessionId = ""
        phase = RunPhase.PREPARING_RUNTIME
        recoveryStage = RecoveryStage.IDLE
        recoveryAttempt = 0
        recoveryMaxAttempts = 0
        timings = mutableListOf()
        openStages = mutableMapOf()
        lastError = null
        workspaceFileCount = 0
        workspaceSnapshotMillis = 0L
        checkpointMillis = 0L
        contextChars = 0
        contextEstimatedTokens = 0
        promptChars = 0
        promptEstimatedTokens = 0
        promptTrimmed = false
        mcpInitMillis = 0L
        mcpWarnings = mutableListOf()
        firstResponseLatencyMillis = null
        lastSuccessfulEvent = ""
        lastToolActivity = ""
        logs = ArrayDeque()
        updatedAtMillis = 0L
    }
}

/** Credential patterns that must never reach a log line, a card or a diagnostics page. */
private val SECRET_PATTERNS = listOf(
    Regex("(?i)(sk-[A-Za-z0-9_\\-]{8,})"),
    Regex("(?i)(bearer\\s+[A-Za-z0-9._\\-]{8,})"),
    Regex("(?i)((?:api[_\\-]?key|apikey|token|authorization|password|secret)\\s*[:=]\\s*\\S+)"),
    Regex("(?i)(x-api-key\\s*[:=]\\s*\\S+)"),
    Regex("(?i)(cookie\\s*[:=]\\s*\\S+)"),
)

/**
 * Strips credentials from text that is about to be shown or logged.
 *
 * Error messages routinely echo a request URL or a header, and the diagnostics page exists to be
 * read out loud in a bug report, so redaction happens at the single point where such text is
 * captured rather than at every call site.
 */
fun redactSecrets(text: String): String {
    if (text.isBlank()) return ""
    var result = text
    SECRET_PATTERNS.forEach { pattern ->
        result = pattern.replace(result) { match ->
            // Keep the key name (`Authorization:`, `apiKey=`) so the message still reads
            // sensibly, and drop the value completely.
            val separator = match.value.indexOfFirst { it == ':' || it == '=' }
            if (separator > 0) match.value.take(separator + 1) + " [redacted]" else "[redacted]"
        }
    }
    return result.take(MAX_REDACTED_CHARS)
}

private const val MAX_REDACTED_CHARS = 600

/** A short, redacted, single-line summary of a throwable chain for logs and the UI. */
fun redactedMessage(error: Throwable): String {
    val root = generateSequence(error) { it.cause }.last()
    val builder = StringBuilder(error::class.simpleName ?: "Error")
    val text = error.message?.takeIf(String::isNotBlank)
    if (text != null) {
        builder.append(": ")
        builder.append(redactSecrets(text))
    }
    if (root !== error) {
        val rootMessage = root.message?.takeIf(String::isNotBlank)
        builder.append(" (root ")
        builder.append(root::class.simpleName ?: "Error")
        if (rootMessage != null) {
            builder.append(": ")
            builder.append(redactSecrets(rootMessage))
        }
        builder.append(')')
    }
    return builder.toString()
}

/**
 * The HTTP status a failure message mentions, if any.
 *
 * Extracted rather than inferred so an auth failure (401), a rate limit (429) and a gateway
 * outage (502) stay distinguishable in the diagnostics page.
 */
fun httpStatusOf(message: String): Int? {
    if (message.isBlank()) return null
    Regex("(?i)http\\s*(\\d{3})").find(message)?.let { return it.groupValues[1].toIntOrNull() }
    Regex("(?i)\\bstatus\\s*(?:code)?\\s*[:=]?\\s*(\\d{3})\\b").find(message)
        ?.let { return it.groupValues[1].toIntOrNull() }
    return null
}

/** The runtime exit code a failure message mentions, if any. */
fun exitCodeOf(message: String): Int? {
    if (message.isBlank()) return null
    Regex("(?i)exit\\s*code\\s*[:=]?\\s*(\\d+)").find(message)?.let { return it.groupValues[1].toIntOrNull() }
    return null
}
