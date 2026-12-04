package com.orqen.harness.runtime

import android.app.Application
import com.orqen.harness.data.ApiKeyVault
import com.orqen.harness.data.AppPreferences
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.model.ProjectKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.RuntimeEvent
import com.orqen.harness.model.ToolRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/**
 * Process-scoped owner of the coding-agent bridges and of the coroutine that drives a session.
 *
 * Before this existed the bridges and the session lived in the screen's view model, so closing
 * the app (or the system reclaiming the activity) cancelled the run: the agent CLI kept writing
 * to a pipe nobody was draining and the whole task died with the screen.
 *
 * Everything here is tied to the application process instead. As long as the process is alive —
 * which [RuntimeExecutionService] guarantees by running as a foreground service with
 * `stopWithTask="false"` — the session keeps streaming, keeps answering approvals and keeps
 * recording its changes. A screen that comes back simply re-attaches to [events].
 */
object AgentRunHost {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Events from every bridge, merged into one stream for the UI.
     *
     * `DROP_OLDEST` is the right overflow policy: the UI rebuilds a live answer from the newest
     * deltas and the transcript is persisted by the screen; blocking the producer (which would
     * stall the agent's stdout pipe) is never acceptable here.
     */
    private val eventBus = MutableSharedFlow<RuntimeEvent>(
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val events: SharedFlow<RuntimeEvent> = eventBus

    /** Guards [install] against being reported twice when the process is reused. */
    @Volatile private var installed = false

    private lateinit var preferences: AppPreferences

    /** Chat that the running session belongs to; the Antigravity bridge keys history by chat. */
    @Volatile var activeChatId: String? = null

    @Volatile var runningKind: AgentKind? = null
        private set

    val isRunning: Boolean get() = runningKind != null

    /** True while a screen is collecting [events]; outcomes are only stashed when it is not. */
    @Volatile private var clientAttached = false

    /** Answer text accumulated for the current run, so it survives the screen being destroyed. */
    @Volatile private var liveText: String = ""

    private val textLock = Any()

    /** Result of a run that finished while no screen was listening. */
    data class RunOutcome(
        val projectId: String,
        val chatId: String?,
        val text: String,
        val failed: Boolean,
        val atMillis: Long = System.currentTimeMillis(),
    )

    /** What the UI needs to rebuild an in-flight run after the activity is recreated. */
    data class LiveRun(
        val projectId: String,
        val chatId: String?,
        val text: String,
        val running: Boolean,
    )

    @Volatile private var pendingOutcome: RunOutcome? = null
    @Volatile private var runProjectId: String = ""

    fun attachClient() {
        clientAttached = true
    }

    fun detachClient() {
        clientAttached = false
    }

    /** The run in flight right now, or null when nothing is running. */
    fun currentRun(): LiveRun? {
        if (runningKind == null) return null
        val text = synchronized(textLock) { liveText }
        return LiveRun(projectId = runProjectId, chatId = activeChatId, text = text, running = true)
    }

    /**
     * Forgets the answer text accumulated so far.
     *
     * The screen commits a partial answer into the transcript whenever a tool call interrupts
     * it; without this the host would still hold that text and replay it as a duplicate when
     * the screen re-attaches.
     */
    fun clearLiveText() {
        synchronized(textLock) { liveText = "" }
    }

    /** Consumes (once) the answer of a run that completed while the app was in the background. */
    fun takeOutcome(projectId: String): RunOutcome? = synchronized(textLock) {
        val outcome = pendingOutcome?.takeIf { it.projectId == projectId } ?: return null
        pendingOutcome = null
        outcome
    }

    // Concrete types on purpose: callers use the bridges' own APIs (project roots, hello,
    // conversation ids), not only the RuntimeBridge contract.
    lateinit var claude: ClaudeRuntimeBridge
        private set
    lateinit var deepSeek: DshRuntimeBridge
        private set
    lateinit var antigravity: AntigravityRuntimeBridge
        private set
    lateinit var aiPass: com.orqen.harness.aipass.AiPassRuntimeBridge
        private set
    lateinit var registry: AgentRegistry
        private set

    /**
     * Builds the bridges once per process and starts forwarding their events.
     *
     * Safe to call from every entry point: the first call wins, later ones are no-ops.
     */
    fun install(application: Application) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            preferences = AppPreferences(application)
            val vault = ApiKeyVault(application)
            val secretFor: (ProviderProfile) -> String? = { profile -> vault.get(profile.kind.name) }

            claude = ClaudeRuntimeBridge(application, secretFor)
            deepSeek = DshRuntimeBridge(application, secretFor)
            antigravity = AntigravityRuntimeBridge(
                context = application,
                // Read from storage, not from a screen: the run must outlive any activity.
                model = { preferences.antigravityModel },
                effort = { preferences.antigravityEffort },
                conversationId = { projectId ->
                    activeChatId?.let { chatId ->
                        preferences.loadAgentConversation(AgentKind.ANTIGRAVITY, projectId, chatId)
                    }
                },
                saveConversationId = { projectId, id ->
                    activeChatId?.let { chatId ->
                        preferences.saveAgentConversation(AgentKind.ANTIGRAVITY, projectId, chatId, id)
                    }
                },
            )
            aiPass = com.orqen.harness.aipass.AiPassRuntimeBridge(
                context = application,
                preferences = preferences,
                vault = vault,
                bridgeForExecutor = { kind ->
                    when (com.orqen.harness.aipass.AiPassProviderConfig.sanitizeExecutorAgent(kind)) {
                        AgentKind.DEEPSEEK_HARNESS -> deepSeek
                        AgentKind.ANTIGRAVITY -> antigravity
                        else -> claude
                    }
                },
                activeSessionKey = { "$runProjectId/${activeChatId.orEmpty()}" },
            )
            registry = AgentRegistry.builtIns(claude, deepSeek, antigravity, aiPass)

            listOf(claude, deepSeek, antigravity, aiPass).forEach { bridge ->
                scope.launch {
                    bridge.events.collect { event ->
                        record(event)
                        eventBus.emit(event)
                    }
                }
            }
            installed = true
        }
    }

    /**
     * Mirrors the run into process memory.
     *
     * Deltas are accumulated because a completed session only reports its id: if the screen was
     * gone while the answer streamed, this text is the only copy left of it.
     */
    private fun record(event: RuntimeEvent) {
        when (event) {
            is RuntimeEvent.AssistantDelta ->
                synchronized(textLock) { liveText += event.text }
            is RuntimeEvent.SessionCompleted -> {
                runningKind = null
                val text = synchronized(textLock) {
                    val answer = liveText
                    liveText = ""
                    answer
                }
                if (!clientAttached && text.isNotBlank()) {
                    pendingOutcome = RunOutcome(runProjectId, activeChatId, text, failed = false)
                }
            }
            is RuntimeEvent.SessionFailed -> {
                runningKind = null
                val text = synchronized(textLock) {
                    val answer = liveText
                    liveText = ""
                    answer
                }
                if (!clientAttached) {
                    pendingOutcome = RunOutcome(runProjectId, activeChatId, text, failed = true)
                }
            }
            else -> Unit
        }
    }

    /**
     * Starts a session on the process scope, so it is not cancelled when the screen goes away.
     *
     * Returns false when the host was never installed, letting the caller fall back instead of
     * silently doing nothing.
     */
    fun startSession(
        kind: AgentKind,
        chatId: String?,
        projectId: String,
        projectSlug: String,
        projectKind: ProjectKind,
        prompt: String,
        conversationHistory: List<ChatMessage>,
        provider: ProviderProfile,
        selectedSkill: String?,
        onFailure: (Throwable) -> Unit = {},
    ): Boolean {
        if (!installed) return false
        activeChatId = chatId
        runProjectId = projectId
        synchronized(textLock) { liveText = "" }
        pendingOutcome = null
        runningKind = kind
        scope.launch {
            try {
                registry.require(kind).runtime.startSession(
                    projectId = projectId,
                    projectSlug = projectSlug,
                    projectKind = projectKind,
                    prompt = prompt,
                    conversationHistory = conversationHistory,
                    provider = provider,
                    selectedSkill = selectedSkill,
                )
            } catch (error: Throwable) {
                // A cancelled session just means the user stopped it; nothing to report.
                if (error !is kotlinx.coroutines.CancellationException) onFailure(error)
            }
        }
        return true
    }

    fun markStopped() {
        runningKind = null
    }

    /** Answers a pending tool approval from the process scope so it still works when detached. */
    fun respondToApproval(request: ToolRequest, approved: Boolean) {
        if (!installed) return
        scope.launch { runCatching { registry.require(kindOf(request)).runtime.respondToApproval(request, approved) } }
    }

    /**
     * Stops whatever is running, without needing a screen.
     *
     * The foreground notification's Stop action uses this: it must keep working after the
     * activity is gone, so it cannot capture a view model.
     */
    fun stopRunning() {
        val kind = runningKind ?: return
        stop(kind)
    }

    fun stop(kind: AgentKind) {
        if (!installed) return
        scope.launch {
            runCatching { registry.require(kind).runtime.stopActiveSession() }
            markStopped()
        }
    }

    /** The approval request carries no agent kind, so fall back to the running one. */
    private fun kindOf(@Suppress("UNUSED_PARAMETER") request: ToolRequest): AgentKind =
        runningKind ?: AgentKind.CLAUDE_CODE
}
