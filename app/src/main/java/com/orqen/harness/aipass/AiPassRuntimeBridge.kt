package com.orqen.harness.aipass

import android.content.Context
import com.orqen.harness.data.ApiKeyVault
import com.orqen.harness.data.AppPreferences
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ChangeItem
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.model.ProjectKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.RuntimeEvent
import com.orqen.harness.model.ToolRequest
import com.orqen.harness.runtime.RuntimeBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Native [RuntimeBridge] for the AiPASS composite provider.
 *
 * Activated ONLY when the user selects [AgentKind.AIPASS]. Uses [AiPassCoordinator]
 * as the internal Planner–Executor engine and dispatches work orders to the selected
 * existing Orqen [RuntimeBridge] (Claude Code, DeepSeek Harness, or Antigravity)
 * without modifying any single-agent provider's standalone behavior.
 */
class AiPassRuntimeBridge(
    private val context: Context,
    private val preferences: AppPreferences,
    private val vault: ApiKeyVault,
    private val bridgeForExecutor: (AgentKind) -> RuntimeBridge,
    private val activeSessionKey: () -> String,
    private val transport: AiPassTransport = AiPassBridgeAdapter(),
) : RuntimeBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val eventBus = MutableSharedFlow<RuntimeEvent>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: Flow<RuntimeEvent> = eventBus

    @Volatile private var activeJob: Job? = null
    @Volatile private var activeExecutorBridge: RuntimeBridge? = null
    @Volatile private var activeExecutorSessionId: String? = null

    override suspend fun startSession(
        projectId: String,
        projectSlug: String,
        projectKind: ProjectKind,
        prompt: String,
        conversationHistory: List<ChatMessage>,
        provider: ProviderProfile,
        selectedSkill: String?,
    ): String {
        val sessionId = "aipass-${UUID.randomUUID()}"
        val sessionKey = activeSessionKey().ifBlank { projectId }
        val config = preferences.loadAiPassSessionSnapshot(sessionKey)?.config
            ?: preferences.loadAiPassConfig()
        val safeConfig = config.sanitized()
        preferences.saveAiPassSessionSnapshot(AiPassSessionSnapshot(sessionKey, safeConfig))

        val executorAgent = safeConfig.safeExecutorAgent
        val executorBridge = bridgeForExecutor(executorAgent)
        activeExecutorBridge = executorBridge

        val projectRoot = resolveProjectRoot(projectSlug)
        val aiPassSecret = vault.get(AiPassProviderConfig.VAULT_KEY).orEmpty()

        // Normal Mode: AiPASS orchestration is off. The selected Executor runs exactly like any
        // ordinary single-agent provider, so choosing AiPASS never changes the normal path.
        if (safeConfig.executionMode == AiPassExecutionMode.NORMAL) {
            activeJob?.cancel()
            activeJob = null
            return executorBridge.startSession(
                projectId = projectId,
                projectSlug = projectSlug,
                projectKind = projectKind,
                prompt = prompt,
                conversationHistory = conversationHistory,
                provider = executorProfileFor(safeConfig),
                selectedSkill = selectedSkill,
            )
        }

        val rateLimiter = AiPassRateLimiter.fromConfig(safeConfig)
        val conversationContext = buildConversationContext(conversationHistory)
        var streamedChars = 0

        activeJob?.cancel()
        activeJob = scope.launch {
            eventBus.emit(RuntimeEvent.SessionStarted(sessionId))
            val coordinator = AiPassCoordinator(
                planner = AiPassPlanner(transport),
                telemetrySessionKey = sessionKey,
            )
            val adapter = object : ExecutorProviderAdapter {
                override val executorAgent: AgentKind = executorAgent

                override suspend fun execute(workOrder: StructuredWorkOrder, prompt: String): ExecutionEvidence {
                    return dispatchToExecutorBridge(
                        parentSessionId = sessionId,
                        executorBridge = executorBridge,
                        projectId = projectId,
                        projectSlug = projectSlug,
                        projectKind = projectKind,
                        config = safeConfig,
                        workOrder = workOrder,
                        executorPrompt = prompt,
                    )
                }
            }

            try {
                val result = coordinator.run(
                    sessionId = sessionId,
                    userRequest = prompt,
                    projectRoot = projectRoot,
                    config = safeConfig,
                    aiPassSecret = aiPassSecret,
                    executor = adapter,
                    conversationContext = conversationContext,
                    rateLimiter = rateLimiter,
                    onDelta = { delta ->
                        if (delta.isNotEmpty()) {
                            streamedChars += delta.length
                            eventBus.tryEmit(RuntimeEvent.AssistantDelta(sessionId, delta))
                        }
                    },
                    onStage = { stage, detail ->
                        val title = when (stage) {
                            AiPassStage.ANALYZING -> "Analyzing"
                            AiPassStage.PLANNING -> "Planning"
                            AiPassStage.EXECUTING -> "Executing (${safeConfig.executorDisplayLabel})"
                            AiPassStage.REVIEWING -> "Reviewing"
                            AiPassStage.COMPLETED -> "Completed"
                            AiPassStage.FAILED -> "AiPASS Error"
                        }
                        val isManualWebMode =
                            safeConfig.sessionMode == AiPassSessionMode.MANUAL_WORK_ORDER_EXCHANGE ||
                                (safeConfig.endpointUrl.isBlank() && aiPassSecret.isBlank())
                        val effectiveDetail = if (isManualWebMode && (stage == AiPassStage.PLANNING || stage == AiPassStage.REVIEWING)) {
                            "$detail · Open AiPASS Web to copy the Work Order and paste AiPASS's reply into the bottom dock."
                        } else {
                            detail
                        }
                        eventBus.emit(RuntimeEvent.ToolStarted(sessionId, title, effectiveDetail))
                    },
                )
                if (result.succeeded) {
                    // Direct mode already streamed the answer, so it is never repeated in full.
                    if (result.finalResponse.isNotBlank() && streamedChars == 0) {
                        eventBus.emit(RuntimeEvent.AssistantDelta(sessionId, result.finalResponse))
                    }
                    eventBus.emit(RuntimeEvent.SessionCompleted(sessionId))
                } else {
                    eventBus.emit(
                        RuntimeEvent.SessionFailed(
                            sessionId,
                            result.errorMessage ?: "AiPASS workflow failed.",
                        ),
                    )
                }
            } catch (err: kotlinx.coroutines.CancellationException) {
                eventBus.emit(RuntimeEvent.SessionFailed(sessionId, "Stopped by user"))
                throw err
            } catch (err: Exception) {
                eventBus.emit(RuntimeEvent.SessionFailed(sessionId, err.message ?: "AiPASS coordinator error"))
            }
        }
        return sessionId
    }

    private suspend fun dispatchToExecutorBridge(
        parentSessionId: String,
        executorBridge: RuntimeBridge,
        projectId: String,
        projectSlug: String,
        projectKind: ProjectKind,
        config: AiPassProviderConfig,
        workOrder: StructuredWorkOrder,
        executorPrompt: String,
    ): ExecutionEvidence {
        val executorProfile = executorProfileFor(config)

        val modifiedFiles = mutableListOf<String>()
        val commandResults = mutableListOf<CommandEvidence>()
        val summaryBuilder = StringBuilder()
        var failureReason: String? = null
        val done = CompletableDeferred<ExecutionStatus>()

        val subSessionIdRef = CompletableDeferred<String>()
        val collector = scope.launch {
            val expectedId = subSessionIdRef.await()
            executorBridge.events.collect { ev ->
                if (ev.sessionId != expectedId) return@collect
                when (ev) {
                    is RuntimeEvent.AssistantDelta -> summaryBuilder.append(ev.text)
                    is RuntimeEvent.ToolStarted -> {
                        eventBus.emit(RuntimeEvent.ToolProgress(parentSessionId, ev.toolName, ev.detail))
                    }
                    is RuntimeEvent.ToolCompleted -> {
                        commandResults += CommandEvidence(command = ev.toolName, exitCode = 0, outputExcerpt = ev.summary)
                        eventBus.emit(RuntimeEvent.ToolCompleted(parentSessionId, ev.toolName, ev.summary))
                    }
                    is RuntimeEvent.ToolRequested -> {
                        // Preserve existing permission & approval security rules!
                        eventBus.emit(RuntimeEvent.ToolRequested(parentSessionId, ev.request))
                    }
                    is RuntimeEvent.FilesChanged -> {
                        modifiedFiles += ev.paths
                        eventBus.emit(RuntimeEvent.FilesChanged(parentSessionId, ev.changes))
                    }
                    is RuntimeEvent.SessionCompleted -> {
                        done.complete(ExecutionStatus.COMPLETED)
                    }
                    is RuntimeEvent.SessionFailed -> {
                        failureReason = ev.reason
                        done.complete(ExecutionStatus.FAILED)
                    }
                    else -> Unit
                }
            }
        }

        return try {
            val subId = executorBridge.startSession(
                projectId = projectId,
                projectSlug = projectSlug,
                projectKind = projectKind,
                prompt = executorPrompt,
                conversationHistory = emptyList(), // Isolated executor context: no planner history!
                provider = executorProfile,
                selectedSkill = null,
            )
            activeExecutorSessionId = subId
            subSessionIdRef.complete(subId)
            val status = done.await()
            val summaryText = summaryBuilder.toString().trim()
            val blockers = summaryText.lineSequence()
                .filter { it.trim().startsWith("BLOCKER:", ignoreCase = true) }
                .map { it.trim().removePrefix("BLOCKER:").trim() }
                .filter(String::isNotBlank)
                .toList()
            ExecutionEvidence(
                taskId = workOrder.taskId,
                status = if (blockers.isNotEmpty() && status == ExecutionStatus.COMPLETED) ExecutionStatus.BLOCKED else status,
                modifiedFiles = modifiedFiles.distinct(),
                commandResults = commandResults,
                errorDetails = failureReason,
                blockers = blockers,
                executorSummary = summaryText,
            )
        } finally {
            collector.cancel()
            activeExecutorSessionId = null
        }
    }

    override suspend fun respondToApproval(request: ToolRequest, approved: Boolean) {
        activeExecutorBridge?.respondToApproval(request, approved)
    }

    override suspend fun stopSession(sessionId: String) {
        activeExecutorSessionId?.let { subId -> activeExecutorBridge?.stopSession(subId) }
        activeJob?.cancel()
        activeJob = null
    }

    override suspend fun stopActiveSession() {
        activeExecutorBridge?.stopActiveSession()
        activeJob?.cancel()
        activeJob = null
    }

    override suspend fun undoLastChanges(projectId: String): Boolean =
        currentExecutorBridge().undoLastChanges(projectId)

    override suspend fun acceptLastChanges(projectId: String) {
        currentExecutorBridge().acceptLastChanges(projectId)
    }

    override suspend fun loadPendingChanges(projectId: String): List<ChangeItem> =
        currentExecutorBridge().loadPendingChanges(projectId)

    override suspend fun undoFileChange(projectId: String, path: String): Boolean =
        currentExecutorBridge().undoFileChange(projectId, path)

    override suspend fun acceptFileChange(projectId: String, path: String): Boolean =
        currentExecutorBridge().acceptFileChange(projectId, path)

    private fun currentExecutorBridge(): RuntimeBridge =
        activeExecutorBridge ?: bridgeForExecutor(preferences.loadAiPassConfig().safeExecutorAgent)

    /** Resolves the Executor's provider profile without touching that provider's own settings. */
    private fun executorProfileFor(config: AiPassProviderConfig): ProviderProfile {
        val executorKind = config.executorProviderKind
        val savedProfile = preferences.loadProvider(vault, config.safeExecutorAgent)
        return if (savedProfile.kind == executorKind) {
            savedProfile.copy(model = config.executorModel.ifBlank { savedProfile.model })
        } else {
            ProviderProfile(
                kind = executorKind,
                baseUrl = executorKind.defaultBaseUrl,
                model = config.executorModel.ifBlank { executorKind.defaultModel },
                hasSecret = vault.contains(executorKind.name),
            )
        }
    }

    /**
     * Compacts the visible conversation into planner context. Only recent turns are sent, each
     * truncated, so the Brain sees continuity without the whole transcript.
     */
    private fun buildConversationContext(history: List<ChatMessage>): String {
        if (history.isEmpty()) return ""
        return history.takeLast(MAX_CONTEXT_TURNS)
            .joinToString(separator = "\n\n") { message ->
                val speaker = if (message.fromUser) "User" else "Assistant"
                "$speaker: ${message.text.trim().take(MAX_CONTEXT_CHARS_PER_TURN)}"
            }
            .trim()
    }

    private fun resolveProjectRoot(projectSlug: String): File? {
        val dir = File(context.filesDir, "workspaces/$projectSlug")
        return if (dir.isDirectory) dir else null
    }

    private companion object {
        const val MAX_CONTEXT_TURNS = 8
        const val MAX_CONTEXT_CHARS_PER_TURN = 700
    }
}
