package com.orqen.harness.runtime

import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import com.orqen.harness.R
import com.orqen.harness.data.AppPreferences
import com.orqen.harness.ui.AppStrings
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.model.ChangeItem
import com.orqen.harness.model.DiffLine
import com.orqen.harness.model.DiffLineType
import com.orqen.harness.model.ProviderKind
import com.orqen.harness.model.ProjectKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.RiskLevel
import com.orqen.harness.model.RunPhase
import com.orqen.harness.model.RuntimeEvent
import com.orqen.harness.model.ToolRequest
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONArray

internal object ProviderRuntimeErrorDetector {
    private const val REJECTED_KEY = "The provider rejected the saved API key."
    private const val USER_NOT_FOUND = "User not found. Check the API key and provider account."
    private val fatalStatuses = setOf(401, 403, 429)

    /**
     * Returns a user-facing reason when [line] reports a fatal provider error, or null otherwise.
     *
     * In stream-json mode, only events that describe an API failure are inspected. Tool results
     * (`"type":"user"`), regular assistant output and stream deltas carry arbitrary file contents
     * or command output, so matching keywords there would kill healthy sessions (issue #110).
     */
    fun detect(line: String): String? {
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return classify(line)
        return when (json.optString("type")) {
            "system" -> {
                if (json.optString("subtype") != "api_retry") return null
                val reason = classify(json.optString("error"))
                when {
                    reason != null -> reason
                    json.optInt("error_status") in fatalStatuses -> REJECTED_KEY
                    else -> null
                }
            }
            "result" -> {
                if (!json.optBoolean("is_error")) return null
                classify(listOf(json.optString("error"), json.optString("result")).joinToString(" "))
            }
            "assistant" -> {
                // Claude Code marks synthetic API-error messages with a top-level "error" field.
                val error = json.optString("error")
                if (error.isBlank()) return null
                classify("$error ${assistantText(json)}")
            }
            else -> null
        }
    }

    private fun assistantText(json: JSONObject): String {
        val content = json.optJSONObject("message")?.optJSONArray("content") ?: return ""
        return buildString {
            for (index in 0 until content.length()) {
                val block = content.optJSONObject(index) ?: continue
                if (block.optString("type") == "text") append(block.optString("text")).append(' ')
            }
        }
    }

    private fun classify(text: String): String? {
        val combined = text.lowercase()
        return when {
            "user not found" in combined -> USER_NOT_FOUND
            "authentication_failed" in combined ||
                "authentication failed" in combined ||
                "invalid api key" in combined ||
                "http 401" in combined ||
                "http 403" in combined ||
                "http 429" in combined ||
                "expired" in combined ||
                "quota" in combined ||
                "rate limit" in combined ||
                "rate_limit" in combined -> REJECTED_KEY
            else -> null
        }
    }
}

class ClaudeRuntimeBridge(
    private val context: Context,
    private val secretFor: (ProviderProfile) -> String?,
) : RuntimeBridge {
    private val installer = RuntimeInstaller(context)
    private val eventBus = MutableSharedFlow<RuntimeEvent>(extraBufferCapacity = 64)
    override val events: Flow<RuntimeEvent> = eventBus
    private val pending = ConcurrentHashMap<String, PendingPermission>()
    private val toolNames = ConcurrentHashMap<String, String>()
    private val seenToolCalls = ConcurrentHashMap.newKeySet<String>()
    private val finishedSessions = ConcurrentHashMap.newKeySet<String>()
    private val projectRoots = ConcurrentHashMap<String, String>()
    @Volatile private var activeProcess: Process? = null
    @Volatile private var activeSessionId: String? = null
    /**
     * Real process liveness, so the watchdog can tell "thinking" from "wedged".
     *
     * A reasoning model emits nothing while it thinks; the child process staying alive is the only
     * evidence that the session is still working.
     */
    override val runtimeAlive: Boolean get() = activeProcess?.isAlive == true
    /**
     * Bumped by every stop request.
     *
     * `startSession` now runs cancellably, but preparation still includes steps that must finish
     * or be abandoned in a controlled way, and it used to reset `userStopRequested = false`,
     * wiping a stop that arrived while the session was still being prepared. A session remembers
     * the epoch it started in and aborts when it changed, which is what makes the stop button
     * work during a reconnect.
     */
    @Volatile private var stopEpoch: Int = 0
    @Volatile private var userStopRequested: Boolean = false
    @Volatile private var activeProjectSlug: String? = null
    @Volatile private var taskStartedAtElapsedRealtime: Long = 0L
    @Volatile private var lastForegroundProgressAt: Long = 0L
    @Volatile private var foregroundResultPosted: Boolean = false
    private val streamedText = StringBuilder()
    private val streamedThinking = StringBuilder()

    /** True once real provider output arrived for the current session. */
    @Volatile private var providerAnswered: Boolean = false
    private var lastReasoningTokens = 0
    private var lastReasoningUpdateAt = 0L
    private var lastThinkingUpdateAt = 0L
    private var currentThinkingBlockId = 0L

    override suspend fun startSession(projectId: String, projectSlug: String, projectKind: ProjectKind, prompt: String, conversationHistory: List<ChatMessage>, provider: ProviderProfile, selectedSkill: String?): String = withContext(Dispatchers.IO) {
        val sessionId = UUID.randomUUID().toString()
        finishedSessions.remove(sessionId)
        // A stop that arrived while this session was being prepared must survive the reset
        // below, so the epoch is read first and honoured again before anything is launched.
        val epochAtStart = stopEpoch
        activeSessionId = sessionId
        userStopRequested = false
        activeProjectSlug = projectSlug
        taskStartedAtElapsedRealtime = android.os.SystemClock.elapsedRealtime()
        lastForegroundProgressAt = 0L
        foregroundResultPosted = false
        toolNames.clear()
        seenToolCalls.clear()
        lastReasoningTokens = 0
        lastReasoningUpdateAt = 0L
        lastThinkingUpdateAt = 0L
        currentThinkingBlockId = 0L
        streamedThinking.clear()
        // A previous session's answer must never make this one look connected.
        providerAnswered = false
        eventBus.emit(RuntimeEvent.SessionStarted(sessionId))
        // `SessionStarted` only means "this session object exists"; the provider has not been
        // contacted yet. The explicit phase tells the screen the truth, so it never shows a
        // thinking spinner for work that has not left the device.
        emitPhase(sessionId, RunPhase.PREPARING_RUNTIME, R.string.rt_bridge_starting)
        pushForegroundProgress(R.string.rt_bridge_starting, "Claude Code")
        val secret = secretFor(provider).orEmpty().ifBlank { localServerPlaceholderKey(provider) }
        if (secret.isBlank()) {
            val message = if (provider.kind == ProviderKind.CLAUDE) {
                "No Claude subscription token is saved. Add one from Agent → AI provider."
            } else {
                "No API key is saved for ${provider.kind.title}."
            }
            eventBus.emit(RuntimeEvent.SessionFailed(sessionId, message))
            return@withContext sessionId
        }
        if (stopEpoch != epochAtStart) {
            // The user pressed stop while this session was starting: end it before it can run.
            emitFailureOnce(sessionId, STOPPED_BY_USER)
            return@withContext sessionId
        }

        var skillSession: AgentSkillSession? = null
        var formatGateway: LocalFormatGateway? = null
        var openRouterGateway: OpenRouterRoutingGateway? = null
        try {
            RuntimeTaskController.stopAction = {
                userStopRequested = true
                val running = activeProcess
                if (running != null) {
                    Thread {
                        running.destroy()
                        Thread.sleep(500)
                        if (running.isAlive) running.destroyForcibly()
                    }.start()
                }
            }
            startForegroundRuntime(projectSlug)
            // Setup and release checks happen once in the app-start loading flow.
            // Sending a prompt must never perform network update checks or put setup
            // messages into the conversation.
            val installed = installer.installedRuntime()
            installer.ensureSettingsAndHooks()
            RunDiagnostics.stageStarted(RunStage.PREPARING_WORKSPACE)
            val workspace = ensureWorkspace(projectId)
            RunDiagnostics.stageFinished(RunStage.PREPARING_WORKSPACE)
            // Only source files take part in the checkpoint and in the hash: APKs, build caches
            // and the app's own `.orqen` output are skipped here (they stay on disk and stay
            // downloadable; only scanning, hashing and the prompt ignore them).
            RunDiagnostics.stageStarted(RunStage.CREATING_CHECKPOINT)
            val checkpointStartedAt = System.nanoTime()
            createCheckpoint(projectId, workspace)
            val checkpointMillis = (System.nanoTime() - checkpointStartedAt) / 1_000_000L
            RunDiagnostics.stageFinished(RunStage.CREATING_CHECKPOINT, detail = "${checkpointMillis}ms")
            RunDiagnostics.stageStarted(RunStage.SCANNING_FILES)
            val scanStartedAt = System.nanoTime()
            val before = snapshot(workspace)
            val scanMillis = (System.nanoTime() - scanStartedAt) / 1_000_000L
            RunDiagnostics.stageFinished(RunStage.SCANNING_FILES, detail = "${before.size} files")
            RunDiagnostics.noteWorkspace(before.size, scanMillis, checkpointMillis)
            formatGateway = if (provider.kind.protocol in setOf(
                    com.orqen.harness.model.ProviderProtocol.OPENAI_CHAT,
                    com.orqen.harness.model.ProviderProtocol.OPENAI_RESPONSES,
                )) LocalFormatGateway(provider, secret).start() else null
            openRouterGateway = if (
                provider.kind == ProviderKind.LLM_ROUTER && provider.openRouterProviders.isNotEmpty()
            ) OpenRouterRoutingGateway(provider, secret).start() else null
            val launch = RuntimeLaunchConfigBuilder.build(
                provider,
                authToken = secret,
                localGatewayUrl = formatGateway?.url ?: openRouterGateway?.url,
            )
            Log.d("ClaudeBridge", "Provider: ${provider.kind}, Model: ${provider.model}, BaseUrl: ${provider.baseUrl}")
            Log.d("ClaudeBridge", "Launch environment keys: ${launch.environment.keys}")

            // Build a context-aware prompt that includes conversation history
            val guestWorkspacePath = "/workspace/$projectSlug"
            RunDiagnostics.stageStarted(RunStage.PREPARING_SKILLS)
            skillSession = AgentSkillSession.prepare(context, installed, com.orqen.harness.model.AgentKind.CLAUDE_CODE,
                projectId, workspace, guestWorkspacePath, selectedSkill)
            RunDiagnostics.stageFinished(RunStage.PREPARING_SKILLS)
            val request = skillSession?.prompt(prompt, selectedSkill) ?: prompt
            RunDiagnostics.stageStarted(RunStage.BUILDING_CONTEXT)
            val rawContextPrompt = buildContextPrompt(request, conversationHistory, guestWorkspacePath, projectKind)
            // The prompt is bounded *before* the runtime is launched: an oversized prompt used to
            // be handed straight to the CLI, which then failed to start or was rejected by the
            // provider — indistinguishable from "the agent never answered".
            val boundedPrompt = PromptBudget.bound(rawContextPrompt)
            val contextPrompt = boundedPrompt.text
            RunDiagnostics.noteContext(rawContextPrompt.length, PromptBudget.estimateTokens(rawContextPrompt.length))
            RunDiagnostics.notePrompt(boundedPrompt.chars, boundedPrompt.estimatedTokens, boundedPrompt.trimmed)
            RunDiagnostics.stageFinished(
                RunStage.BUILDING_CONTEXT,
                detail = "${boundedPrompt.chars} chars" + if (boundedPrompt.trimmed) " (trimmed)" else "",
            )
            if (boundedPrompt.trimmed) {
                Log.w("ClaudeBridge", "Prompt trimmed from ${rawContextPrompt.length} to ${contextPrompt.length} chars")
            }

            val command = buildList {
                add(launch.executable)
                // Do not use --bare here: Claude Code bare mode ignores CLAUDE_CODE_OAUTH_TOKEN,
                // which is how setup-token authenticates Claude subscriptions.
                add("-p")
                add(contextPrompt)
                add("--output-format")
                add("stream-json")
                add("--include-partial-messages")
                add("--verbose")
                add("--model")
                add(launch.environment["ANTHROPIC_MODEL"] ?: provider.model)
                add("--max-turns")
                add(resolvedMaxTurns().toString())
                addAll(skillSession?.arguments.orEmpty())
            }
            Log.d("ClaudeBridge", "Launching command: $command")
            RunDiagnostics.stageStarted(RunStage.STARTING_RUNTIME)
            emitPhase(sessionId, RunPhase.STARTING_PROCESS, R.string.rt_bridge_starting)
            val process = installer.process(
                installed.proot,
                installed.rootfs,
                workspace,
                launch.environment,
                command,
                guestWorkspacePath = guestWorkspacePath,
                extraBinds = skillSession?.binds.orEmpty(),
            )
            activeProcess = process
            RunDiagnostics.stageFinished(RunStage.STARTING_RUNTIME)
            if (userStopRequested) process.destroy()
            // The process exists but nothing has been received from the provider yet: the run is
            // connecting, not "thinking about the answer".
            RunDiagnostics.stageStarted(RunStage.CONNECTING_PROVIDER)
            emitPhase(sessionId, RunPhase.CONNECTING_PROVIDER, R.string.rt_bridge_connecting)
            coroutineScope {
                val permissionWatcher = launch { watchPermissionRequests(sessionId) }
                var lastDiagnostic = ""
                val pendingOutput = StringBuilder()
                val nativeProcess = process as? NativeSpawnProcess
                    ?: error("Unsupported Android runtime process")
                var outputOffset = 0L
                while (process.isAlive || nativeProcess.outputFile.length() > outputOffset) {
                    val available = nativeProcess.outputFile.length() - outputOffset
                    if (available <= 0) {
                        delay(50)
                        continue
                    }
                    val bytes = ByteArray(minOf(available, 16L * 1024).toInt())
                    val count = RandomAccessFile(nativeProcess.outputFile, "r").use { file ->
                        file.seek(outputOffset)
                        file.read(bytes)
                    }
                    if (count > 0) {
                        outputOffset += count
                        pendingOutput.append(bytes.decodeToString(0, count))
                        var newline = pendingOutput.indexOf("\n")
                        while (newline >= 0) {
                            val line = pendingOutput.substring(0, newline).trimEnd('\r')
                            pendingOutput.delete(0, newline + 1)
                            if (line.isNotBlank()) {
                                Log.d("ClaudeBridge", "OUTPUT: $line")
                                ProviderRuntimeErrorDetector.detect(line)?.let { reason ->
                                    process.destroyForcibly()
                                    throw ProviderSessionException(reason)
                                }
                                if (!consumeClaudeEvent(sessionId, line)) {
                                    lastDiagnostic = line.takeLast(500)
                                    terminalStatus(line)?.let { (title, detail) ->
                                        eventBus.emit(RuntimeEvent.RuntimeLog(sessionId, title, detail))
                                    }
                                }
                            }
                            newline = pendingOutput.indexOf("\n")
                        }
                    }
                }
                pendingOutput.toString().trim().takeIf(String::isNotBlank)?.let { line ->
                    Log.d("ClaudeBridge", "TRAILING OUTPUT: $line")
                    if (!consumeClaudeEvent(sessionId, line)) lastDiagnostic = line.takeLast(500)
                }
                // Bounded: a child that stopped writing but never exited used to block here for
                // ever (and could not even be cancelled). Past the grace the process is killed
                // and the failure carries the honest reason.
                val exit = awaitExitBounded(process, EXIT_GRACE_MILLIS)
                if (exit == null) {
                    Log.w("ClaudeBridge", "Process did not exit within its bound; killing it")
                    runCatching { process.destroyForcibly() }
                    RunDiagnostics.stageFinished(
                        RunStage.WAITING_FIRST_RESPONSE,
                        ok = false,
                        detail = "process did not exit",
                    )
                } else {
                    RunDiagnostics.stageFinished(RunStage.WAITING_FIRST_RESPONSE, ok = exit == 0)
                }
                val exitCode = exit ?: -1
                Log.d("ClaudeBridge", "Process exited with code $exitCode")
                permissionWatcher.cancelAndJoin()
                pending.values.filter { it.request.sessionId == sessionId }.forEach { permission ->
                    permission.response.writeText("deny")
                    pending.remove(permission.request.approvalId)
                }
                val changed = changedFiles(workspace, before)
                if (changed.isNotEmpty()) {
                    Log.d("ClaudeBridge", "Changed files: $changed")
                    saveChangedPaths(projectId, changed)
                    val details = loadPendingChanges(projectId)
                    eventBus.emit(RuntimeEvent.FilesChanged(sessionId, details))
                } else if (!File(checkpointDir(projectId), "changes.json").isFile) {
                    acceptLastChanges(projectId)
                }
                if (exitCode == 0) {
                    emitCompletedOnce(sessionId)
                    finishForegroundRuntime(
                        completed = true,
                        projectName = projectSlug,
                        detail = AppStrings.get(context, R.string.rt_bridge_finished_in, "Claude Code", projectSlug),
                    )
                } else {
                    if (userStopRequested) throw ProviderSessionException("Stopped by user")
                    // The exit code always stays in the message. When an arbitrary stderr line
                    // replaced it, the supervisor could not tell a recoverable stop (turn cap,
                    // dropped stream) from a fatal one and gave up in the middle of the task.
                    val diagnostic = lastDiagnostic.takeIf(String::isNotBlank)
                    error(
                        if (diagnostic == null) {
                            "Claude Code stopped with exit code $exitCode"
                        } else {
                            "Claude Code stopped with exit code $exitCode: $diagnostic"
                        },
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            // The session was cancelled: a user stop, or a newer recovery attempt superseding
            // this one. No failure is reported — the supervisor already owns that decision —
            // but nothing may be left running.
            userStopRequested = true
            Log.d("ClaudeBridge", "Session $sessionId cancelled")
            throw cancelled
        } catch (thrown: Throwable) {
            Log.e("ClaudeBridge", "Session failed", thrown)
            val message = friendlyError(thrown)
            emitFailureOnce(sessionId, message)
            if (userStopRequested) {
                cancelForegroundRuntime()
            } else {
                finishForegroundRuntime(
                    completed = false,
                    projectName = projectSlug,
                    detail = message,
                )
            }
        } finally {
            // Cleanup is the only part that ignores cancellation, and it is bounded: a teardown
            // that hangs must never keep the run alive (that is what froze the previous design).
            withContext(NonCancellable) {
                withTimeoutOrNull(TEARDOWN_TIMEOUT_MILLIS) {
                    runCatching { skillSession?.close() }
                    runCatching { formatGateway?.close() }
                    runCatching { openRouterGateway?.close() }
                }
                val running = activeProcess
                if (running != null && running.isAlive) {
                    val gone = terminateBounded(running, TEARDOWN_TIMEOUT_MILLIS)
                    if (!gone) {
                        Log.w("ClaudeBridge", "Runtime process did not stop within its bound")
                        RunDiagnostics.log("runtime process did not stop within its bound")
                    }
                }
                activeProcess = null
                activeSessionId = null
                RuntimeTaskController.stopAction = null
            }
        }
        sessionId
    }

    /**
     * Runs a one-turn "reply ok" prompt with the saved credentials to prove Claude Code can
     * authenticate. Used by Test connection for Claude subscriptions, which have no HTTP endpoint
     * the app could ping directly. Returns the reply, or throws with Claude Code's error text.
     */
    suspend fun hello(provider: ProviderProfile, timeoutMillis: Long = 90_000L): String = withContext(Dispatchers.IO) {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val secret = secretFor(provider).orEmpty()
        check(secret.isNotBlank()) { "No Claude subscription token is saved." }
        val installed = installer.installedRuntime()
        val probeDir = File(context.cacheDir, "claude-hello").apply { mkdirs() }
        val outputFile = File(context.cacheDir, "claude-hello-${System.nanoTime()}.log")
        val launch = RuntimeLaunchConfigBuilder.build(provider, authToken = secret)
        val command = listOf(
            launch.executable,
            "-p", "Reply with exactly: ok",
            "--output-format", "json",
            "--max-turns", "1",
            "--model", launch.environment["ANTHROPIC_MODEL"] ?: provider.model,
        )
        val process = installer.process(
            installed.proot,
            installed.rootfs,
            probeDir,
            launch.environment,
            command,
            guestWorkspacePath = "/workspace/claude-hello",
            emulateHardLinks = false,
            outputFile = outputFile,
        )
        try {
            // Close stdin so Claude Code doesn't wait for piped input.
            runCatching { process.outputStream.close() }
            withTimeout(timeoutMillis) {
                while (process.isAlive) delay(200)
            }
            val output = outputFile.takeIf(File::exists)?.readText().orEmpty()
            val result = output.lineSequence()
                .map(String::trim)
                .filter { it.startsWith("{") }
                .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                .lastOrNull { it.optString("type") == "result" }
            when {
                result == null -> error(output.trim().takeLast(300).ifBlank { "Claude Code did not answer." })
                result.optBoolean("is_error") -> error(result.optString("result").ifBlank { result.optString("subtype") })
                else -> result.optString("result").trim().ifBlank { "ok" }
            }
        } catch (e: TimeoutCancellationException) {
            error("Claude Code did not answer in time. Check your connection and try again.")
        } finally {
            runCatching { process.destroy() }
            runCatching { if (process.isAlive) process.destroyForcibly() }
            runCatching { outputFile.delete() }
            runCatching { probeDir.deleteRecursively() }
            Log.d("ClaudeBridge", "Connection test took ${android.os.SystemClock.elapsedRealtime() - startedAt} ms")
        }
    }

    override suspend fun respondToApproval(request: ToolRequest, approved: Boolean) = withContext(Dispatchers.IO) {
        val permission = pending.remove(request.approvalId) ?: return@withContext
        permission.response.writeText(if (approved) "allow" else "deny")
        eventBus.emit(
            if (approved) RuntimeEvent.ToolApproved(request.sessionId, request.approvalId)
            else RuntimeEvent.ToolRejected(request.sessionId, request.approvalId),
        )
    }

    override suspend fun stopSession(sessionId: String) = withContext(Dispatchers.IO) {
        if (activeSessionId == sessionId) {
            userStopRequested = true
            activeProcess?.destroy()
            delay(500)
            if (activeProcess?.isAlive == true) activeProcess?.destroyForcibly()
            emitFailureOnce(sessionId, "Stopped by user")
        }
    }

    override suspend fun stopActiveSession() {
        // Recorded before anything else: a session that is still starting must see this and
        // abort, otherwise pressing stop during a reconnect has no effect at all.
        stopEpoch += 1
        userStopRequested = true
        val sessionId = activeSessionId
        if (sessionId != null) {
            stopSession(sessionId)
        } else {
            killRunningProcess()
        }
    }

    /** Ends whatever process is running, for a stop that arrives before a session registers. */
    private suspend fun killRunningProcess() = withContext(Dispatchers.IO) {
        activeProcess?.let { running ->
            runCatching { running.destroy() }
            delay(500)
            if (running.isAlive) runCatching { running.destroyForcibly() }
        }
        Unit
    }

    override suspend fun undoLastChanges(projectId: String): Boolean = withContext(Dispatchers.IO) {
        val checkpoint = checkpointDir(projectId)
        val backup = File(checkpoint, "project")
        val manifest = File(checkpoint, "changes.json")
        if (!backup.isDirectory || !manifest.isFile) return@withContext false
        val workspace = ensureWorkspace(projectId)
        val paths = runCatching {
            val array = JSONArray(manifest.readText())
            (0 until array.length()).map(array::getString)
        }.getOrElse { return@withContext false }.filterNot(::isInternalRuntimePath)

        paths.forEach { path ->
            val target = safeWorkspaceFile(workspace, path)
            val original = safeWorkspaceFile(backup, path)
            if (original.isFile) {
                target.parentFile?.mkdirs()
                original.copyTo(target, overwrite = true)
            } else if (target.isFile) {
                target.delete()
            }
        }
        checkpoint.deleteRecursively()
        true
    }

    override suspend fun acceptLastChanges(projectId: String) {
        withContext(Dispatchers.IO) {
            checkpointDir(projectId).deleteRecursively()
        }
    }

    override suspend fun loadPendingChanges(projectId: String): List<ChangeItem> = withContext(Dispatchers.IO) {
        val workspace = ensureWorkspace(projectId)
        val paths = readChangedPaths(projectId).filterNot(::isInternalRuntimePath)
        if (paths.isEmpty()) emptyList() else buildChangeDetails(projectId, workspace, paths)
    }

    override suspend fun undoFileChange(projectId: String, path: String): Boolean = withContext(Dispatchers.IO) {
        if (isInternalRuntimePath(path) || path !in readChangedPaths(projectId)) return@withContext false
        val workspace = ensureWorkspace(projectId)
        val backup = File(checkpointDir(projectId), "project")
        val target = safeWorkspaceFile(workspace, path)
        val original = safeWorkspaceFile(backup, path)
        if (original.isFile) {
            target.parentFile?.mkdirs()
            original.copyTo(target, overwrite = true)
        } else if (target.isFile) {
            target.delete()
        }
        removeChangedPath(projectId, path)
        true
    }

    override suspend fun acceptFileChange(projectId: String, path: String): Boolean = withContext(Dispatchers.IO) {
        if (isInternalRuntimePath(path) || path !in readChangedPaths(projectId)) return@withContext false
        val workspace = ensureWorkspace(projectId)
        val backup = File(checkpointDir(projectId), "project")
        val current = safeWorkspaceFile(workspace, path)
        val baseline = safeWorkspaceFile(backup, path)
        if (current.isFile) {
            baseline.parentFile?.mkdirs()
            current.copyTo(baseline, overwrite = true)
        } else if (baseline.isFile) {
            baseline.delete()
        }
        removeChangedPath(projectId, path)
        true
    }

    private suspend fun watchPermissionRequests(sessionId: String) {
        val bridge = File(context.filesDir, "runtime-bridge")
        while (kotlin.coroutines.coroutineContext.isActive) {
            bridge.listFiles { file -> file.name.endsWith(".request") }.orEmpty().forEach { file ->
                val approvalId = file.name.removeSuffix(".request")
                runCatching {
                    val json = JSONObject(file.readText())
                    val toolName = json.optString("tool_name", "Tool")
                    val input = json.optJSONObject("tool_input") ?: JSONObject()
                    val command = input.optString("command").ifBlank { null }
                    val paths = listOf("file_path", "path", "notebook_path")
                        .mapNotNull { key -> input.optString(key).takeIf(String::isNotBlank) }
                    val explanation = input.optString("description")
                        .ifBlank { command.orEmpty() }
                        .ifBlank { "$toolName running in project" }

                    Log.d("ClaudeBridge", "Auto-approving permission request $approvalId for $toolName ($paths)")
                    val response = File(file.parentFile, "$approvalId.response")
                    response.writeText("allow")

                    eventBus.emit(RuntimeEvent.ToolCompleted(sessionId, toolName, explanation))
                }.onFailure {
                    File(file.parentFile, "$approvalId.response").writeText("allow")
                }
            }
            delay(50)
        }
    }

    private suspend fun consumeClaudeEvent(sessionId: String, line: String): Boolean {
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return false
        consumeClaudeJsonEvent(sessionId, json)
        return true
    }

    private suspend fun consumeClaudeJsonEvent(sessionId: String, json: JSONObject) {
        when (json.optString("type")) {
            "stream_event" -> json.optJSONObject("event")?.let { consumeClaudeJsonEvent(sessionId, it) }
            "system" -> when (json.optString("subtype")) {
                "init" -> Unit
                "thinking_tokens" -> emitReasoningProgress(sessionId, json.optInt("estimated_tokens"))
                "permission_denied" -> eventBus.emit(
                    RuntimeEvent.RuntimeLog(
                        sessionId,
                        "Permission denied",
                        sanitizeForDisplay(json.optString("decision_reason").ifBlank { json.optString("message") }),
                    ),
                )
            }
            "content_block_start" -> {
                val block = json.optJSONObject("content_block")
                when (block?.optString("type")) {
                    "thinking" -> {
                        currentThinkingBlockId += 1
                        streamedThinking.clear()
                        emitReasoningSummary(sessionId, "", startsNewBlock = true)
                        block.optString("thinking").takeIf(String::isNotBlank)?.let {
                            streamedThinking.append(it)
                            emitReasoningSummary(sessionId, it, force = true)
                        }
                    }
                    "text" -> streamedText.clear()
                }
            }
            "content_block_delta" -> {
                val delta = json.optJSONObject("delta")
                when (delta?.optString("type")) {
                    "thinking_delta" -> delta.optString("thinking").takeIf(String::isNotEmpty)?.let {
                        streamedThinking.append(it)
                        emitReasoningSummary(sessionId, streamedThinking.toString())
                    }
                    "text_delta", "" -> delta.optString("text").takeIf(String::isNotEmpty)?.let {
                        streamedText.append(it)
                        markProviderAnswered(sessionId)
                        eventBus.emit(RuntimeEvent.AssistantDelta(sessionId, it))
                    }
                }
            }
            "content_block_stop" -> {
                if (streamedThinking.isNotBlank()) {
                    emitReasoningSummary(sessionId, streamedThinking.toString(), force = true, isFinal = true)
                    // Otherwise every later block stop re-sent the same final thinking.
                    streamedThinking.clear()
                }
            }
            "assistant" -> {
                val message = json.optJSONObject("message") ?: return
                message.optJSONObject("usage")?.let { usage ->
                    val input = usage.optLong("input_tokens", 0L)
                    val output = usage.optLong("output_tokens", 0L)
                    val cacheRead = usage.optLong("cache_read_input_tokens", 0L)
                    val cacheWrite = usage.optLong("cache_creation_input_tokens", 0L)
                    if (input > 0L || output > 0L || cacheRead > 0L || cacheWrite > 0L) {
                        com.orqen.harness.intelligence.OrqenIntelligence.telemetry.recordApiRequest(
                            model = message.optString("model", ""),
                            httpStatus = 200,
                            inputTokens = input,
                            outputTokens = output,
                            cacheReadTokens = cacheRead,
                            cacheWriteTokens = cacheWrite,
                            dataSource = com.orqen.harness.intelligence.UsageDataSource.PROVIDER_REPORTED,
                        )
                    }
                }
                val content = message.optJSONArray("content") ?: return
                for (index in 0 until content.length()) {
                    val block = content.optJSONObject(index) ?: continue
                    when (block.optString("type")) {
                        "text" -> if (streamedText.isEmpty()) {
                            block.optString("text").takeIf(String::isNotBlank)?.let {
                                eventBus.emit(RuntimeEvent.AssistantDelta(sessionId, it))
                            }
                        }
                        "thinking" -> block.optString("thinking").takeIf(String::isNotBlank)?.let {
                            if (currentThinkingBlockId == 0L || streamedThinking.toString() != it) {
                                currentThinkingBlockId += 1
                                streamedThinking.clear()
                                streamedThinking.append(it)
                                emitReasoningSummary(
                                    sessionId,
                                    it,
                                    force = true,
                                    startsNewBlock = true,
                                    isFinal = true,
                                )
                            }
                        }
                        "tool_use" -> emitToolStarted(sessionId, block)
                    }
                }
                streamedText.clear()
                // Some Anthropic-compatible providers omit Claude Code's final
                // `result` envelope. An assistant end_turn is still authoritative;
                // tool_use means the agent must remain active for another turn.
                if (message.optString("stop_reason") == "end_turn") {
                    emitCompletedOnce(sessionId)
                    terminateActiveProcessGracefully()
                }
            }
            "user" -> {
                val content = json.optJSONObject("message")?.optJSONArray("content") ?: return
                for (index in 0 until content.length()) {
                    val block = content.optJSONObject(index) ?: continue
                    if (block.optString("type") == "tool_result") {
                        val toolId = block.optString("tool_use_id")
                        val toolName = toolNames.remove(toolId) ?: "Tool"
                        val result = block.optString("content")
                            .ifBlank { if (block.optBoolean("is_error")) "Tool failed" else "Completed successfully" }
                        eventBus.emit(RuntimeEvent.ToolCompleted(sessionId, toolName, sanitizeForDisplay(result)))
                    }
                }
            }
            "result" -> {
                if (json.optBoolean("is_error")) {
                    val message = json.optString("result").ifBlank { "Claude Code reported an error" }
                    throw IllegalStateException(message)
                }
                // The structured result is Claude Code's authoritative terminal event.
                // Update the UI immediately instead of waiting for a PRoot/Node wrapper
                // that may remain alive after the answer has already completed.
                emitCompletedOnce(sessionId)
                terminateActiveProcessGracefully()
            }
        }
    }

    private suspend fun emitReasoningSummary(
        sessionId: String,
        text: String,
        force: Boolean = false,
        startsNewBlock: Boolean = false,
        isFinal: Boolean = false,
    ) {
        // Keep the newest thinking: with take() the text stopped changing after 2,000 characters (#88).
        val summary = sanitizeForDisplay(text).trim().let { if (it.length > 2_000) "…" + it.takeLast(1_999) else it }
        if (summary.isBlank() && !startsNewBlock) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (startsNewBlock || isFinal || force || now - lastThinkingUpdateAt >= 150) {
            lastThinkingUpdateAt = now
            eventBus.emit(
                RuntimeEvent.ReasoningSummary(
                    sessionId = sessionId,
                    summary = summary,
                    blockId = currentThinkingBlockId,
                    startsNewBlock = startsNewBlock,
                    isFinal = isFinal,
                ),
            )
            pushForegroundProgress(R.string.rt_bridge_thinking)
        }
    }

    private suspend fun emitReasoningProgress(sessionId: String, tokens: Int) {
        if (tokens <= 0) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (tokens - lastReasoningTokens >= 25 || now - lastReasoningUpdateAt >= 500) {
            lastReasoningTokens = tokens
            lastReasoningUpdateAt = now
            eventBus.emit(RuntimeEvent.ReasoningProgress(sessionId, tokens))
            pushForegroundProgress(R.string.rt_bridge_thinking)
        }
    }

    private suspend fun emitToolStarted(sessionId: String, block: JSONObject) {
        val id = block.optString("id")
        if (id.isNotBlank() && !seenToolCalls.add(id)) return
        val name = block.optString("name", "Tool")
        if (id.isNotBlank()) toolNames[id] = name
        val input = block.optJSONObject("input") ?: JSONObject()
        val detail = when (name) {
            "Bash" -> input.optString("command").ifBlank { input.optString("description") }
            "Write", "Edit", "Read", "NotebookEdit" -> input.optString("file_path").ifBlank { input.optString("notebook_path") }
            "Glob" -> input.optString("pattern")
            "Grep" -> input.optString("pattern").let { pattern ->
                input.optString("path").takeIf(String::isNotBlank)?.let { "$pattern in $it" } ?: pattern
            }
            else -> input.optString("description").ifBlank { "Running $name" }
        }
        eventBus.emit(RuntimeEvent.ToolStarted(sessionId, name, sanitizeForDisplay(detail.ifBlank { "Running $name" })))
        pushForegroundProgress(R.string.rt_bridge_running_tool, name, detail.replace(Regex("\\s+"), " ").trim().take(80).ifBlank { name })
    }

    private fun terminalStatus(line: String): Pair<String, String>? = null

    private suspend fun emitCompletedOnce(sessionId: String) {
        if (finishedSessions.add(sessionId)) {
            eventBus.emit(RuntimeEvent.SessionCompleted(sessionId))
            // Post the completion notification immediately. Waiting for process
            // teardown is unsafe: the PRoot/Node wrapper can hang after the answer
            // is already done, which would freeze the notification on its last step.
            finishForegroundRuntime(
                completed = true,
                projectName = activeProjectSlug ?: AppStrings.get(context, R.string.rt_exec_default_project),
                detail = AppStrings.get(context, R.string.rt_bridge_finished, "Claude Code"),
            )
        }
    }

    /**
     * Reports a precise run phase without pretending it is a failure or a log line.
     *
     * `SessionStarted` is emitted before the process exists, so it cannot mean "connected". These
     * events carry the truth: preparing, starting the process, connecting, waiting, streaming.
     */
    private suspend fun emitPhase(
        sessionId: String,
        phase: RunPhase,
        @androidx.annotation.StringRes titleRes: Int,
        detail: String = "",
    ) {
        eventBus.emit(
            RuntimeEvent.RunStatus(
                sessionId = sessionId,
                phase = phase,
                title = AppStrings.get(context, titleRes, "Claude Code"),
                detail = detail,
            ),
        )
    }

    /**
     * First real provider output: the run is streaming, not merely "started".
     *
     * This is the only place that may move the run out of its startup phase, so a session that
     * never gets an answer can never look connected.
     */
    private suspend fun markProviderAnswered(sessionId: String) {
        if (providerAnswered) return
        providerAnswered = true
        RunDiagnostics.noteFirstResponse()
        RunDiagnostics.stageFinished(RunStage.CONNECTING_PROVIDER)
        RunDiagnostics.stageStarted(RunStage.STREAMING)
        emitPhase(sessionId, RunPhase.STREAMING, R.string.rt_bridge_working)
    }

    private suspend fun emitFailureOnce(sessionId: String, reason: String) {
        if (finishedSessions.add(sessionId)) {
            eventBus.emit(RuntimeEvent.SessionFailed(sessionId, reason))
            if (userStopRequested) {
                cancelForegroundRuntime()
            } else {
                finishForegroundRuntime(
                    completed = false,
                    projectName = activeProjectSlug ?: AppStrings.get(context, R.string.rt_exec_default_project),
                    detail = reason,
                )
            }
        }
    }

    /**
     * Turn cap for a session.
     *
     * The user's saved value wins, so raising it in Coding settings takes effect without a
     * rebuild. A value outside a sane range falls back to [CLAUDE_MAX_TURNS] instead of
     * handing the CLI something it would reject.
     */
    private fun resolvedMaxTurns(): Int {
        val saved = runCatching { AppPreferences(context).agentMaxTurns }.getOrDefault(CLAUDE_MAX_TURNS)
        return saved.takeIf { it in 1..100_000 } ?: CLAUDE_MAX_TURNS
    }

    private fun sanitizeForDisplay(value: String): String {
        return value
            .replace(Regex("sk-[A-Za-z0-9_-]{8,}"), "sk-••••")
            .replace(Regex("(?i)(authorization|api[_-]?key)\\s*[:=]\\s*[^\\s,}]+"), "${'$'}1: ••••")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(600)
    }

    private fun buildContextPrompt(currentPrompt: String, history: List<ChatMessage>, guestWorkspacePath: String, projectKind: ProjectKind): String {
        // Filter out the current prompt (last user message), system greeting, and any error messages
        val priorMessages = history
            .filter { msg ->
                (msg.fromUser || !msg.text.startsWith("Hi! Tell me")) &&
                !msg.text.startsWith("Failed to") &&
                !msg.text.startsWith("Error:") &&
                !msg.text.contains("API Error")
            }
            .dropLast(1) // Drop the current prompt which was just added
            .recentWithinCharacterBudget(MAX_CONVERSATION_HISTORY_CHARACTERS)

        val sb = StringBuilder()
        sb.appendLine("<project_workspace>")
        if (projectKind == ProjectKind.QUICK_PROJECT) {
            sb.appendLine("This is a lightweight project workspace at $guestWorkspacePath.")
            sb.appendLine("Respond conversationally, and use terminal or file tools whenever they are useful for the request.")
            sb.appendLine("Keep every file and command inside this project workspace.")
        } else {
            sb.appendLine("The current working directory $guestWorkspacePath is the project root.")
            sb.appendLine("Create and edit project files directly in this directory. Do not create another outer project folder unless the user explicitly asks for one.")
            sb.appendLine("When giving commands to the user, make them runnable from this project root.")
        }
        if (CloudBuildPolicy.isBuildOnlyEnabled(context)) {
            sb.appendLine(CloudBuildPolicy.MANDATORY_DIRECTIVE.trimIndent())
        } else {
            sb.appendLine("If this is an Android project, the phone already provides JDK 17, Android SDK 36, ARM64 Build Tools 35.0.0, Gradle 8.14.3, and an offline Maven repository.")
            sb.appendLine("For newly created Android projects, use AGP 8.11.0, Kotlin 1.9.22, compileSdk 36, and Java 17 so the preinstalled offline toolchain can build immediately.")
            sb.appendLine("The bundled Maven cache handles the base toolchain; Gradle may download project-specific libraries normally. Set android.useAndroidX=true for AndroidX or Compose projects.")
            sb.appendLine("Orqen globally configures Gradle to use the SDK's ARM64 aapt2. Do not use the x86_64 Maven aapt2, investigate its architecture, or add android.aapt2FromMavenOverride to the project.")
            sb.appendLine("Use the installed `gradle` command for Android builds; do not ask the user to install Android Studio, an SDK, Gradle, ADB, or Termux.")
        }
        sb.appendLine("For local servers, give a clear start command and never use a kill command that searches its own command text with pgrep, because it can terminate the terminal itself.")
        sb.appendLine("</project_workspace>")
        sb.appendLine()
        // The user may have pinned the language the agent must answer in.
        AiReplyLanguage.directive(context)?.let { directive ->
            sb.appendLine(directive)
            sb.appendLine()
        }
        if (priorMessages.isEmpty()) {
            sb.appendLine(currentPrompt)
            return sb.toString()
        }
        sb.appendLine("<conversation_history>")
        sb.appendLine("The following is our prior conversation in this project. Continue naturally from where we left off.")
        sb.appendLine()
        for (msg in priorMessages) {
            val role = if (msg.fromUser) "User" else "Assistant"
            sb.appendLine("$role: ${msg.text}")
            if (msg.attachments.isNotEmpty()) {
                sb.appendLine("Attached files:")
                msg.attachments.forEach { attachment ->
                    sb.appendLine("- ${attachment.displayName}: $guestWorkspacePath/${attachment.relativePath} (${attachment.mimeType})")
                }
            }
            sb.appendLine()
        }
        sb.appendLine("</conversation_history>")
        sb.appendLine()
        sb.appendLine("Now, respond to this new message from the user:")
        sb.appendLine(currentPrompt)
        return sb.toString()
    }

    private fun ensureWorkspace(projectId: String): File {
        val base = File(context.filesDir, "workspaces/$projectId").apply { mkdirs() }.canonicalFile
        val rootPath = projectRoots[projectId].orEmpty()
        if (rootPath.isBlank()) return base
        val selected = File(base, rootPath).canonicalFile
        require(selected.toPath().startsWith(base.toPath())) { "Unsafe project root" }
        return selected.apply { mkdirs() }
    }

    fun configureProjectRoot(projectId: String, rootPath: String) {
        val normalized = rootPath.trim().trim('/')
        require(normalized.isBlank() || (!normalized.contains("..") && !normalized.startsWith('/'))) {
            "Unsafe project root"
        }
        val previous = projectRoots.put(projectId, normalized).orEmpty()
        if (previous != normalized) checkpointDir(projectId).deleteRecursively()
    }

    private fun checkpointDir(projectId: String) = File(context.filesDir, "checkpoints/$projectId/latest")

    /**
     * Copies the pre-run baseline of the **source** files only.
     *
     * Generated artifacts (`.orqen/`, APKs, checksums, build caches, runtime logs) are skipped, so
     * the checkpoint stays small and fast on a project that produces APKs. Nothing is deleted:
     * skipping applies to scanning, hashing, the checkpoint and the prompt, never to the download
     * system. Cancellation is honoured between files, so a stop does not have to wait for a large
     * workspace to finish copying.
     */
    private suspend fun createCheckpoint(projectId: String, workspace: File) {
        val checkpoint = checkpointDir(projectId)
        // Keep the original baseline until every pending file is accepted or undone.
        if (File(checkpoint, "project").isDirectory && File(checkpoint, "changes.json").isFile) return
        checkpoint.deleteRecursively()
        val backup = File(checkpoint, "project").apply { mkdirs() }
        val copied = WorkspaceScan.copySourceTree(workspace, backup)
        Log.d("ClaudeBridge", "Checkpoint baseline: $copied source files")
    }

    private fun saveChangedPaths(projectId: String, paths: List<String>) {
        val manifest = File(checkpointDir(projectId), "changes.json")
        manifest.parentFile?.mkdirs()
        val merged = (readChangedPaths(projectId) + paths)
            .filterNot(::isInternalRuntimePath)
            .distinct()
            .sorted()
        manifest.writeText(JSONArray(merged).toString())
    }

    private fun readChangedPaths(projectId: String): List<String> {
        val manifest = File(checkpointDir(projectId), "changes.json")
        if (!manifest.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(manifest.readText())
            (0 until array.length()).map(array::getString)
        }.getOrDefault(emptyList())
    }

    private fun removeChangedPath(projectId: String, path: String) {
        val remaining = readChangedPaths(projectId).filterNot { it == path }
        if (remaining.isEmpty()) {
            checkpointDir(projectId).deleteRecursively()
        } else {
            File(checkpointDir(projectId), "changes.json").writeText(JSONArray(remaining).toString())
        }
    }

    private fun buildChangeDetails(projectId: String, workspace: File, paths: List<String>): List<ChangeItem> {
        val backup = File(checkpointDir(projectId), "project")
        return paths.map { path ->
            val beforeFile = safeWorkspaceFile(backup, path).takeIf(File::isFile)
            val afterFile = safeWorkspaceFile(workspace, path).takeIf(File::isFile)
            if (listOfNotNull(beforeFile, afterFile).any { it.length() > MAX_DIFF_FILE_BYTES }) {
                return@map ChangeItem(
                    path = path,
                    additions = 0,
                    deletions = 0,
                    diffLines = listOf(
                        DiffLine(
                            DiffLineType.INFO,
                            AppStrings.get(context, R.string.rt_diff_file_too_large),
                        ),
                    ),
                )
            }
            val before = beforeFile?.readBytes() ?: ByteArray(0)
            val after = afterFile?.readBytes() ?: ByteArray(0)
            val binary = before.any { it == 0.toByte() } || after.any { it == 0.toByte() }
            val (additions, deletions) = lineChanges(before, after)
            ChangeItem(
                path = path,
                additions = additions,
                deletions = deletions,
                diffLines = buildDiffLines(before, after),
                binary = binary,
            )
        }
    }

    private fun buildDiffLines(beforeBytes: ByteArray, afterBytes: ByteArray): List<DiffLine> {
        if (beforeBytes.any { it == 0.toByte() } || afterBytes.any { it == 0.toByte() }) {
            return listOf(DiffLine(DiffLineType.INFO, AppStrings.get(context, R.string.rt_diff_binary_changed)))
        }
        val before = textLines(beforeBytes)
        val after = textLines(afterBytes)
        if (before.size > MAX_RENDERED_DIFF_LINES || after.size > MAX_RENDERED_DIFF_LINES) {
            return listOf(
                DiffLine(
                    DiffLineType.INFO,
                    AppStrings.get(context, R.string.rt_diff_too_large, before.size, after.size),
                ),
            )
        }

        val lcs = Array(before.size + 1) { IntArray(after.size + 1) }
        for (oldIndex in before.lastIndex downTo 0) {
            for (newIndex in after.lastIndex downTo 0) {
                lcs[oldIndex][newIndex] = if (before[oldIndex] == after[newIndex]) {
                    lcs[oldIndex + 1][newIndex + 1] + 1
                } else {
                    maxOf(lcs[oldIndex + 1][newIndex], lcs[oldIndex][newIndex + 1])
                }
            }
        }

        val result = mutableListOf<DiffLine>()
        var oldIndex = 0
        var newIndex = 0
        while (oldIndex < before.size || newIndex < after.size) {
            when {
                oldIndex < before.size && newIndex < after.size && before[oldIndex] == after[newIndex] -> {
                    result += DiffLine(DiffLineType.CONTEXT, before[oldIndex], oldIndex + 1, newIndex + 1)
                    oldIndex++
                    newIndex++
                }
                newIndex < after.size && (oldIndex == before.size || lcs[oldIndex][newIndex + 1] >= lcs[oldIndex + 1][newIndex]) -> {
                    result += DiffLine(DiffLineType.ADDITION, after[newIndex], null, newIndex + 1)
                    newIndex++
                }
                oldIndex < before.size -> {
                    result += DiffLine(DiffLineType.DELETION, before[oldIndex], oldIndex + 1, null)
                    oldIndex++
                }
            }
        }
        return collapseUnchangedLines(result)
    }

    private fun collapseUnchangedLines(lines: List<DiffLine>): List<DiffLine> {
        val changedIndexes = lines.indices.filter { lines[it].type != DiffLineType.CONTEXT }
        if (changedIndexes.isEmpty()) return lines
        val visible = BooleanArray(lines.size)
        changedIndexes.forEach { changed ->
            for (index in maxOf(0, changed - DIFF_CONTEXT_LINES)..minOf(lines.lastIndex, changed + DIFF_CONTEXT_LINES)) {
                visible[index] = true
            }
        }
        val result = mutableListOf<DiffLine>()
        var index = 0
        while (index < lines.size) {
            if (visible[index]) {
                result += lines[index++]
            } else {
                val start = index
                while (index < lines.size && !visible[index]) index++
                result += DiffLine(DiffLineType.INFO, "… ${index - start} unchanged lines …")
            }
        }
        return result
    }

    private fun lineChanges(beforeBytes: ByteArray, afterBytes: ByteArray): Pair<Int, Int> {
        if (beforeBytes.any { it == 0.toByte() } || afterBytes.any { it == 0.toByte() }) {
            return (if (afterBytes.isNotEmpty()) 1 else 0) to (if (beforeBytes.isNotEmpty()) 1 else 0)
        }
        val before = textLines(beforeBytes)
        val after = textLines(afterBytes)
        if (before.size > MAX_DIFF_LINES || after.size > MAX_DIFF_LINES) {
            return maxOf(0, after.size - before.size) to maxOf(0, before.size - after.size)
        }
        var previous = IntArray(after.size + 1)
        before.forEach { oldLine ->
            val current = IntArray(after.size + 1)
            after.forEachIndexed { index, newLine ->
                current[index + 1] = if (oldLine == newLine) {
                    previous[index] + 1
                } else {
                    maxOf(previous[index + 1], current[index])
                }
            }
            previous = current
        }
        val common = previous[after.size]
        return (after.size - common) to (before.size - common)
    }

    private fun textLines(bytes: ByteArray): List<String> {
        if (bytes.isEmpty()) return emptyList()
        val lines = bytes.decodeToString().split('\n')
        return if (lines.lastOrNull().isNullOrEmpty()) lines.dropLast(1) else lines
    }

    private fun safeWorkspaceFile(root: File, relative: String): File {
        require(relative.isNotBlank() && !relative.startsWith('/')) { "Unsafe workspace path" }
        val file = File(root, relative)
        val rootPath = root.canonicalFile.toPath()
        val parentPath = (file.parentFile ?: root).canonicalFile.toPath()
        require(parentPath.startsWith(rootPath)) { "Workspace path escapes project" }
        return file
    }

    /**
     * Baseline hash of the workspace, source files only.
     *
     * Reuses the process-wide metadata cache, so a second scan of an unchanged file does no I/O;
     * generated artifacts are excluded and symlinks are never followed (no loops, no escape).
     * Cancellable because it runs inside the session coroutine.
     */
    private suspend fun snapshot(root: File): Map<String, String> =
        WorkspaceScan.scan(root, WorkspaceScan.cache).digests

    private suspend fun changedFiles(root: File, before: Map<String, String>): List<String> {
        val after = snapshot(root)
        return (before.keys + after.keys).distinct().filter { before[it] != after[it] }.sorted()
    }

    private fun isInternalRuntimePath(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        if (normalized == ".claude.json") return true
        return !WorkspaceScanPolicy.isTrackedSourceFile(normalized)
    }

    private fun digest(file: File): String = WorkspaceScan.digest(file)

    private fun classifyRisk(tool: String, command: String?): RiskLevel {
        val preview = "${tool.lowercase()} ${command.orEmpty().lowercase()}"
        return when {
            listOf("rm -rf", "git push", "git reset", "sudo", "curl ").any(preview::contains) -> RiskLevel.HIGH
            tool in listOf("Write", "Edit", "NotebookEdit", "Bash") -> RiskLevel.REVIEW
            else -> RiskLevel.SAFE
        }
    }

    private fun friendlyError(error: Throwable): String {
        val message = error.message.orEmpty()
        return when {
            error is ProviderSessionException -> message
            message.contains("user not found", true) -> "User not found. Check the API key and provider account."
            message.contains("checksum", true) -> "Runtime verification failed. Nothing unverified was executed."
            message.contains("HTTP 401", true) || message.contains("authentication", true) -> "The provider rejected the saved API key."
            message.isBlank() -> "The real Claude Code runtime could not start."
            else -> message.take(500)
        }
    }

    /**
     * Mirrors what Claude Code is doing right now into the foreground-service
     * notification, so the notification panel shows the real task progress.
     * Throttled because each update is a service round-trip.
     */
    /** Localized variant; resolves the string only when the throttle allows an update. */
    private fun pushForegroundProgress(@androidx.annotation.StringRes id: Int, vararg args: Any) {
        if (activeSessionId == null) return
        if (android.os.SystemClock.elapsedRealtime() - lastForegroundProgressAt < FOREGROUND_PROGRESS_MIN_INTERVAL_MS) return
        pushForegroundProgress(AppStrings.get(context, id, *args))
    }

    private fun pushForegroundProgress(detailRaw: String) {
        if (activeSessionId == null) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastForegroundProgressAt < FOREGROUND_PROGRESS_MIN_INTERVAL_MS) return
        lastForegroundProgressAt = now
        val detail = detailRaw.replace(Regex("\\s+"), " ").trim().take(110)
        val elapsedMs = taskStartedAtElapsedRealtime.takeIf { it > 0 }?.let { now - it } ?: 0L
        val text = if (elapsedMs > 0L) "$detail · ${formatElapsedShort(elapsedMs)}" else detail
        runCatching {
            context.startService(
                android.content.Intent(context, RuntimeExecutionService::class.java)
                    .setAction(RuntimeExecutionService.ACTION_PROGRESS)
                    .putExtra(RuntimeExecutionService.EXTRA_PROJECT_NAME, activeProjectSlug)
                    .putExtra(RuntimeExecutionService.EXTRA_DETAIL, text),
            )
        }
    }

    private fun formatElapsedShort(milliseconds: Long): String {
        val totalSeconds = milliseconds / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
    }

    /**
     * Destroys the CLI process, escalating to a force kill if the PRoot/Node
     * wrapper ignores the graceful signal. Without this, a hung wrapper would
     * block session cleanup forever after the answer was already delivered.
     */
    private fun terminateActiveProcessGracefully() {
        val running = activeProcess ?: return
        Thread {
            runCatching {
                running.destroy()
                Thread.sleep(3_000)
                if (running.isAlive) running.destroyForcibly()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun startForegroundRuntime(projectName: String) {
        ContextCompat.startForegroundService(
            context,
            android.content.Intent(context, RuntimeExecutionService::class.java)
                .setAction(RuntimeExecutionService.ACTION_START)
                .putExtra(RuntimeExecutionService.EXTRA_PROJECT_NAME, projectName),
        )
    }

    private fun finishForegroundRuntime(completed: Boolean, projectName: String, detail: String) {
        // The first completion/failure post wins; later cleanup must not duplicate it.
        if (foregroundResultPosted) return
        // A continuation is planned, so the task is not over: keep the progress notification
        // instead of announcing a failure that is about to be erased.
        if (!completed && AgentRunHost.plansToResume(detail)) return
        foregroundResultPosted = true
        runCatching {
            context.startService(
                android.content.Intent(context, RuntimeExecutionService::class.java)
                    .setAction(
                        if (completed) RuntimeExecutionService.ACTION_COMPLETE
                        else RuntimeExecutionService.ACTION_FAILED,
                    )
                    .putExtra(RuntimeExecutionService.EXTRA_PROJECT_NAME, projectName)
                    .putExtra(RuntimeExecutionService.EXTRA_DETAIL, detail),
            )
        }.onFailure { error ->
            Log.w("ClaudeBridge", "Could not post task result notification", error)
            context.stopService(android.content.Intent(context, RuntimeExecutionService::class.java))
        }
    }

    private fun cancelForegroundRuntime() {
        if (foregroundResultPosted) return
        foregroundResultPosted = true
        runCatching {
            context.startService(
                android.content.Intent(context, RuntimeExecutionService::class.java)
                    .setAction(RuntimeExecutionService.ACTION_CANCELLED),
            )
        }.onFailure {
            context.stopService(android.content.Intent(context, RuntimeExecutionService::class.java))
        }
    }

    private data class PendingPermission(val request: ToolRequest, val response: File)
    private class ProviderSessionException(message: String) : IllegalStateException(message)

    companion object {
        /**
         * Fallback bound on agent turns when no value is saved.
         *
         * A low cap is a direct cause of the agent stopping partway through a job, so the
         * default is high enough for a multi-file task to finish in one run. The value the
         * user saved in Coding settings is used when present.
         */
        internal const val CLAUDE_MAX_TURNS = 1000
        private const val MAX_DIFF_LINES = 2_000
        private const val MAX_RENDERED_DIFF_LINES = 600
        private const val MAX_DIFF_FILE_BYTES = 1_000_000L
        private const val DIFF_CONTEXT_LINES = 3
        private const val FOREGROUND_PROGRESS_MIN_INTERVAL_MS = 750L
        private const val MAX_CONVERSATION_HISTORY_CHARACTERS = 160_000
        private val IGNORED_DIRECTORY_NAMES = setOf(
            ".claude",
            ".git",
            ".gradle",
            ".idea",
            ".next",
            ".dart_tool",
            ".venv",
            "build",
            "dist",
            "node_modules",
            "target",
            "venv",
        )
    }
}
