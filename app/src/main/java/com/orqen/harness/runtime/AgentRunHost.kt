package com.orqen.harness.runtime

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.orqen.harness.R
import com.orqen.harness.data.AgentSettingsStore
import com.orqen.harness.data.ApiKeyVault
import com.orqen.harness.data.AppPreferences
import com.orqen.harness.data.ResumePromptDefaults
import com.orqen.harness.model.AgentKind
import com.orqen.harness.model.ChatMessage
import com.orqen.harness.model.ProjectKind
import com.orqen.harness.model.ProviderProfile
import com.orqen.harness.model.RuntimeEvent
import com.orqen.harness.model.ToolRequest
import com.orqen.harness.ui.AppStrings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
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
 *
 * ## Continuing instead of stopping
 *
 * A run also used to end the moment the CLI or the provider hiccuped: a dropped socket, a 429,
 * a five-minute timeout or the CLI's own turn cap were all reported as a finished task. Here the
 * supervisor classifies the failure first ([RunFailureClassifier]) and, when it is recoverable,
 * re-launches the same session with the resume prompt appended instead of reporting it. The
 * failure event is swallowed so the screen never shows a task that "stopped in the middle".
 * Only a fatal failure or an explicit user stop reaches the UI.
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
    private lateinit var settings: AgentSettingsStore
    private lateinit var appContext: Application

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

    // ------------------------------------------------------------------ resume

    /** Everything needed to re-launch the same session after a recoverable stop. */
    private data class RunRequest(
        val kind: AgentKind,
        val chatId: String?,
        val projectId: String,
        val projectSlug: String,
        val projectKind: ProjectKind,
        val prompt: String,
        val conversationHistory: List<ChatMessage>,
        val provider: ProviderProfile,
        val selectedSkill: String?,
    )

    @Volatile private var lastRequest: RunRequest? = null

    /** Session id currently in flight, reused when the retry cannot even start. */
    @Volatile private var lastSessionId: String = ""

    @Volatile private var autoResumeAttempt: Int = 0

    /** Attempts spent on this task in total, across every progress reset. */
    @Volatile private var totalResumeAttempts: Int = 0

    /** How much answer text existed when the last continuation was launched. */
    @Volatile private var progressMark: Int = 0

    @Volatile private var userStopped: Boolean = false
    @Volatile private var retryJob: Job? = null

    /**
     * Instructions the user typed while a run was already working.
     *
     * They are not a new task and they do not replace the current one: the run finishes its
     * session, then continues with these merged in, so the agent sees both what it just produced
     * and the new instruction. Guarded by [textLock] because the compose box and the run loop
     * touch it from different threads.
     */
    private val pendingSteering = ArrayDeque<String>()

    /** Rounds of "finish then continue with the interjection" allowed for one task. */
    @Volatile private var steeringRounds: Int = 0

    /** Set in [install]; reading settings lazily keeps this object free of Android startup order. */
    private var policyProvider: () -> AutoResumePolicy = { AutoResumePolicy() }
    private var resumePromptProvider: (String, String?) -> String = { _, _ -> ResumePromptDefaults.BUILT_IN }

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
     * True while the supervisor is waiting to continue a run.
     *
     * The UI uses it to keep showing a working task instead of a stopped one.
     */
    val isResuming: Boolean get() = retryJob?.isActive == true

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

    // --------------------------------------------------------------- interjection

    /**
     * Queues an instruction the user typed while the agent was working.
     *
     * The current session is never killed for this: killing it would throw away the work in
     * flight. The instruction is remembered here and applied the moment the running session
     * finishes, so the agent analyses it against what it just did and continues from there.
     */
    fun submitSteering(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        synchronized(textLock) { pendingSteering.addLast(clean) }
    }

    /** True while at least one interjection is still waiting to be applied. */
    fun hasPendingSteering(): Boolean = synchronized(textLock) { pendingSteering.isNotEmpty() }

    /** Drops interjections nobody is going to apply (user stopped the task). */
    fun clearSteering() {
        synchronized(textLock) { pendingSteering.clear() }
    }

    /** Interjections currently waiting, oldest first. */
    fun pendingSteeringItems(): List<String> = synchronized(textLock) { pendingSteering.toList() }

    /**
     * Hands the waiting interjections to whoever is about to start the next session.
     *
     * Not every run is a bridge session: a swarm keeps the chat in the running state while no
     * bridge is alive, so nothing would ever drain the queue and the instruction would vanish on
     * the hand-off to the single agent. The caller folds these into the prompt it is about to
     * send instead of dropping them.
     */
    fun drainSteeringForHandoff(): List<String> = drainSteering()

    /**
     * Told when queued interjections were really folded into a continuation.
     *
     * The UI keeps its own list to render the pending cards; without this the cards would stay on
     * screen after the instruction had already been applied.
     */
    @Volatile
    var onSteeringApplied: ((List<String>) -> Unit)? = null

    private fun drainSteering(): List<String> = synchronized(textLock) {
        if (pendingSteering.isEmpty()) {
            emptyList()
        } else {
            val drained = pendingSteering.toList()
            pendingSteering.clear()
            drained
        }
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
            appContext = application
            preferences = AppPreferences(application)
            settings = AgentSettingsStore(preferences)
            policyProvider = { settings.autoResumePolicy() }
            resumePromptProvider = { projectId, chatId ->
                val key = if (chatId.isNullOrBlank()) "" else "$projectId/$chatId"
                settings.resumePromptFor(key)
            }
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
                        // A recoverable stop is consumed here: the run continues instead of
                        // being reported as finished.
                        if (handleFailure(bridge, event)) return@collect
                        // A finished session that still has a queued interjection continues
                        // instead of ending, so the new instruction is really worked on.
                        if (handleInterjection(bridge, event)) return@collect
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
                resetRunState()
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
                resetRunState()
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

    /** Clears the replay bookkeeping once a run reached a terminal state. */
    private fun resetRunState() {
        lastRequest = null
        autoResumeAttempt = 0
        totalResumeAttempts = 0
        progressMark = 0
        userStopped = false
        steeringRounds = 0
        retryJob?.cancel()
        retryJob = null
    }

    /**
     * True when [plansToResume] would continue a run that failed for [reason].
     *
     * Bridges ask this before posting a "task failed" notification. It is a pure check over
     * the same inputs the supervisor uses, so the notification never announces a failure that
     * is about to be erased by an automatic continuation, and never stays behind for a failure
     * that really ended the task.
     */
    fun plansToResume(reason: String): Boolean {
        if (!installed || userStopped) return false
        if (runningKind == null) return false
        // Nothing to replay means the task cannot continue, so the failure must be reported.
        if (lastRequest == null) return false
        val decision = RunRetryPolicy.decide(
            attempt = autoResumeAttempt,
            reason = reason,
            policy = policyProvider(),
            totalAttempts = totalResumeAttempts,
        )
        return decision is ResumeDecision.Retry
    }

    /**
     * Decides whether a failure should be retried instead of reported.
     *
     * Returns true when the event was consumed, which keeps it away from the UI: the task is
     * still running, it is just reconnecting.
     */
    private fun handleFailure(bridge: RuntimeBridge, event: RuntimeEvent): Boolean {
        if (event !is RuntimeEvent.SessionFailed) return false
        if (!installed || userStopped) return false
        val kind = runningKind ?: return false
        // Ignore a failure reported by a bridge that is not the one driving the task.
        if (registry.require(kind).runtime !== bridge) return false
        val request = lastRequest ?: return false

        lastSessionId = event.sessionId
        val policy = policyProvider()
        // Progress resets the consecutive counter. A task that keeps producing output is long,
        // not stuck, so it must never hit the "tried too often" wall while it is still moving.
        if (autoResumeAttempt > 0 && hasProgressSinceResume()) autoResumeAttempt = 0
        val decision = RunRetryPolicy.decide(
            attempt = autoResumeAttempt,
            reason = event.reason,
            policy = policy,
            totalAttempts = totalResumeAttempts,
        )
        Log.d(TAG, "Run stopped (${RunFailureClassifier.classify(event.reason)}), decision=$decision")
        if (decision !is ResumeDecision.Retry) return false

        scheduleResume(kind, request, decision, policy)
        return true
    }

    /** True when the run produced output since the last continuation was launched. */
    private fun hasProgressSinceResume(): Boolean =
        synchronized(textLock) { liveText.length } > progressMark

    /**
     * Turns a finished session into the next leg of the same task when the user added something.
     *
     * The session really did finish — this is not a failure path. The answer it produced stays in
     * [liveText], so the continuation is handed the tail of that answer and asked to fold the new
     * instruction into it instead of starting the task again.
     *
     * Returns true when the completion was consumed and must not reach the UI.
     */
    private fun handleInterjection(bridge: RuntimeBridge, event: RuntimeEvent): Boolean {
        if (event !is RuntimeEvent.SessionCompleted) return false
        if (!installed || userStopped) return false
        val kind = runningKind ?: return false
        if (registry.require(kind).runtime !== bridge) return false
        val request = lastRequest ?: return false
        if (!hasPendingSteering()) return false
        // A bound keeps a chatty user from looping the task forever; past it the answer is
        // reported normally and any further instruction starts a new turn.
        if (steeringRounds >= MAX_STEERING_ROUNDS) {
            // The bound was reached, so these will not be applied by this run. Drop the cards
            // instead of leaving them on screen as if they were still waiting.
            val dropped = drainSteering()
            if (dropped.isNotEmpty()) onSteeringApplied?.invoke(dropped)
            return false
        }

        val instructions = drainSteering()
        if (instructions.isEmpty()) return false
        steeringRounds += 1
        // The instruction is really on its way now, so the pending card can leave the composer.
        onSteeringApplied?.invoke(instructions)
        continueWithInterjection(kind, request, instructions)
        return true
    }

    private fun continueWithInterjection(
        kind: AgentKind,
        request: RunRequest,
        instructions: List<String>,
    ) {
        retryJob?.cancel()
        retryJob = scope.launch {
            emitStatus(
                R.string.run_steering_applying,
                instructions.joinToString(" · ").take(200),
            )
            keepProcessAlive(request.projectSlug)
            // The interjection is not a recovery attempt, so the failure budget restarts: the
            // continuation must not be refused because earlier reconnects used it up.
            autoResumeAttempt = 0
            progressMark = synchronized(textLock) { liveText.length }
            try {
                lastSessionId = registry.require(kind).runtime.startSession(
                    projectId = request.projectId,
                    projectSlug = request.projectSlug,
                    projectKind = request.projectKind,
                    prompt = request.prompt + interjectionSuffix(instructions),
                    conversationHistory = request.conversationHistory,
                    provider = request.provider,
                    selectedSkill = request.selectedSkill,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.e(TAG, "Could not continue with the interjection", error)
                emitFailure(error.message ?: appContext.getString(R.string.run_resume_stopped))
            }
        }
    }

    /**
     * Builds the block that carries the user's interjection into the running task.
     *
     * It always includes the tail of the answer that was already produced: that is what lets the
     * agent connect the new instruction to the work in progress instead of restarting it.
     */
    private fun interjectionSuffix(instructions: List<String>): String = buildString {
        append("\n\n<user_interjection>")
        append('\n')
        append("The user sent this while you were already working. It is an addition to the current")
        append(" task, not a new task: fold it into the work already in progress.\n")
        instructions.forEach { instruction ->
            append("- ")
            append(instruction)
            append('\n')
        }
        val partial = synchronized(textLock) { liveText }.trim().takeLast(RESUME_PARTIAL_CHARS)
        if (partial.isNotBlank()) {
            append("\nWork already produced in this task (keep what is still correct):\n")
            append(partial)
            append('\n')
        }
        append("</user_interjection>")
    }

    /** Waits out the backoff, waits for the network if needed, then continues the session. */
    private fun scheduleResume(
        kind: AgentKind,
        request: RunRequest,
        decision: ResumeDecision.Retry,
        policy: AutoResumePolicy,
    ) {
        // The previous job is deliberately not cancelled here. A retry that fails straight away
        // reports that failure from inside its own job, so cancelling it from within would turn
        // one recoverable failure into a cancelled coroutine and hide the real reason. A stale
        // job cannot be sitting here either: a job only reaches this point while it is
        // re-launching the session, never while it is still inside its backoff delay.
        retryJob = scope.launch {
            val reason = failureLabel(decision.kind)
            emitStatus(R.string.run_resume_reconnecting, reason, reason)
            // Re-claim the foreground slot immediately. The bridge has already stopped the
            // service, so without this the app is a plain background process during the
            // backoff and the system may reclaim it, which loses the task entirely.
            keepProcessAlive(request.projectSlug)
            if (policy.waitForNetwork && !NetworkStatus.isOnline(appContext)) {
                emitStatus(R.string.run_resume_waiting_network, reason)
                NetworkStatus.awaitOnline(appContext, policy.maxNetworkWaitMillis)
            }
            // The delay is inside the coroutine, so the user can still stop the task while
            // it waits.
            delay(decision.delayMillis)
            if (userStopped) return@launch

            autoResumeAttempt = decision.attempt + 1
            totalResumeAttempts += 1
            // Snapshot the answer length before the continuation starts: anything the next
            // attempt streams counts as progress and buys the task a fresh attempt budget.
            progressMark = synchronized(textLock) { liveText.length }
            keepProcessAlive(request.projectSlug)
            emitStatus(
                R.string.run_resume_continuing,
                reason,
                autoResumeAttempt.toString(),
                policy.maxAttempts.toString(),
            )
            try {
                lastSessionId = registry.require(kind).runtime.startSession(
                    projectId = request.projectId,
                    projectSlug = request.projectSlug,
                    projectKind = request.projectKind,
                    prompt = request.prompt + resumeSuffix(request),
                    conversationHistory = request.conversationHistory,
                    provider = request.provider,
                    selectedSkill = request.selectedSkill,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // A failure the supervisor cannot replay is reported, never swallowed.
                Log.e(TAG, "Resume failed to start", error)
                val failureReason = error.message ?: appContext.getString(R.string.run_resume_stopped)
                emitFailure(failureReason)
            }
        }
    }

    /**
     * Keeps the foreground service (and with it the process) alive across the retry gap,
     * so the system does not reclaim the app while the task is only waiting.
     */
    private fun keepProcessAlive(projectSlug: String) {
        runCatching {
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, RuntimeExecutionService::class.java)
                    .setAction(RuntimeExecutionService.ACTION_START)
                    .putExtra(RuntimeExecutionService.EXTRA_PROJECT_NAME, projectSlug),
            )
        }.onFailure { error ->
            // Android 12+ can refuse a background start; the retry still runs in-process.
            Log.w(TAG, "Could not keep the foreground service alive", error)
        }
    }

    /**
     * Builds the block appended to the original prompt when a run continues.
     *
     * It carries the instructions the user chose plus the tail of the answer that was already
     * streamed before the interruption. Without that tail the agent has no idea how far it got
     * and starts the same work again; with it the resumed session picks up where it stopped.
     */
    private fun resumeSuffix(request: RunRequest): String {
        if (autoResumeAttempt <= 0) return ""
        val instructions = resumePromptProvider(request.projectId, request.chatId).trim()
        val partial = synchronized(textLock) { liveText }.trim().takeLast(RESUME_PARTIAL_CHARS)
        if (instructions.isBlank() && partial.isBlank()) return ""
        return buildString {
            append("\n\n<automatic_continuation attempt=\"")
            append(autoResumeAttempt)
            append("\">\n")
            if (instructions.isNotBlank()) {
                append(instructions)
                append('\n')
            }
            if (partial.isNotBlank()) {
                append("Where the previous attempt stopped (partial output, possibly incomplete):\n")
                append(partial)
                append('\n')
            }
            append("</automatic_continuation>")
        }
    }

    private suspend fun emitStatus(resId: Int, detail: String, vararg args: String) {
        val title = AppStrings.get(appContext, resId, *args)
        eventBus.emit(RuntimeEvent.RuntimeLog(lastSessionId, title, detail))
    }

    private fun failureLabel(kind: RunFailureKind): String = when (kind) {
        RunFailureKind.TRANSIENT -> appContext.getString(R.string.run_resume_reason_transient)
        RunFailureKind.AUTHENTICATION -> appContext.getString(R.string.run_resume_reason_auth)
        RunFailureKind.CONFIGURATION -> appContext.getString(R.string.run_resume_reason_config)
        RunFailureKind.USER_CANCELLED -> appContext.getString(R.string.run_resume_reason_cancelled)
        RunFailureKind.UNKNOWN -> appContext.getString(R.string.run_resume_reason_unknown)
    }

    /**
     * Reports a failure the supervisor could not replay.
     *
     * The bookkeeping is cleared by hand instead of through [resetRunState] on purpose: this
     * runs inside the retry job, and cancelling that job before emitting would drop the very
     * failure the user needs to see.
     */
    private suspend fun emitFailure(reason: String) {
        runningKind = null
        eventBus.emit(RuntimeEvent.SessionFailed(lastSessionId, reason))
        lastRequest = null
        autoResumeAttempt = 0
        totalResumeAttempts = 0
        progressMark = 0
        userStopped = false
        retryJob = null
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
        // A new task starts a fresh retry budget and clears the previous stop flag.
        retryJob?.cancel()
        retryJob = null
        autoResumeAttempt = 0
        totalResumeAttempts = 0
        progressMark = 0
        userStopped = false
        steeringRounds = 0
        clearSteering()
        lastSessionId = ""
        activeChatId = chatId
        runProjectId = projectId
        lastRequest = RunRequest(
            kind = kind,
            chatId = chatId,
            projectId = projectId,
            projectSlug = projectSlug,
            projectKind = projectKind,
            prompt = prompt,
            conversationHistory = conversationHistory,
            provider = provider,
            selectedSkill = selectedSkill,
        )
        synchronized(textLock) { liveText = "" }
        pendingOutcome = null
        runningKind = kind
        scope.launch {
            try {
                lastSessionId = registry.require(kind).runtime.startSession(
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
                if (error !is CancellationException) onFailure(error)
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
        userStopped = true
        clearSteering()
        retryJob?.cancel()
        retryJob = null
        lastRequest = null
        totalResumeAttempts = 0
        progressMark = 0
        val kind = runningKind ?: return
        stop(kind)
    }

    fun stop(kind: AgentKind) {
        if (!installed) return
        // An explicit stop must never be turned into an automatic continuation.
        userStopped = true
        clearSteering()
        retryJob?.cancel()
        retryJob = null
        lastRequest = null
        totalResumeAttempts = 0
        progressMark = 0
        scope.launch {
            runCatching { registry.require(kind).runtime.stopActiveSession() }
            markStopped()
        }
    }

    /** The approval request carries no agent kind, so fall back to the running one. */
    private fun kindOf(@Suppress("UNUSED_PARAMETER") request: ToolRequest): AgentKind =
        runningKind ?: AgentKind.CLAUDE_CODE

    private const val TAG = "AgentRunHost"

    /**
     * How much of the interrupted answer is handed back on a continuation. Large enough to
     * carry the plan and the current file, small enough not to crowd the prompt budget.
     */
    private const val RESUME_PARTIAL_CHARS = 4_000

    /** How many times one task may be continued because the user interjected. */
    private const val MAX_STEERING_ROUNDS = 20
}
