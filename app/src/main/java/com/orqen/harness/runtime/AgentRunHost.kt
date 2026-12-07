package com.orqen.harness.runtime

import android.app.Application
import android.content.Intent
import android.os.SystemClock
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
import com.orqen.harness.model.RecoveryStage
import com.orqen.harness.model.RunPhase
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
import kotlinx.coroutines.withTimeoutOrNull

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

    /**
     * Consecutive continuations that were launched after a stall and produced nothing usable.
     *
     * This is the bound that stops the "it reconnects for ever" failure. A provider that emits a
     * single token and then goes silent used to look like *progress*, which reset both the retry
     * budget and the recovery-cycle clock: the task then reconnected in an endless loop, each
     * round showing "attempt 1", while nothing was ever produced. Only a real amount of new
     * output counts as progress, and a run that stalls repeatedly without it is reported instead
     * of being restarted again.
     */
    @Volatile private var stalledWithoutProgress: Int = 0

    @Volatile private var userStopped: Boolean = false
    @Volatile private var retryJob: Job? = null

    /**
     * Decides which session an incoming event belongs to.
     *
     * A bridge is stopped under `NonCancellable` and reports through a buffered flow, so a
     * terminal event from a replaced session can arrive after the next run began. Attributing
     * that late event to the new run cleared its `runningKind` (the UI then showed a stopped
     * task while the agent was still writing files) and could schedule a second resume for a
     * task that was already running. Every bridge event passes through this guard before any
     * supervisor decision is taken, so only the session the host actually owns can change state.
     */
    private val sessionGuard = RunSessionGuard()

    /**
     * Bumped on every start and every stop — the **task** generation.
     *
     * Bridges may be in a blocking call while they run their session, so cancelling the coroutine
     * that drives them is not always enough. A continuation therefore checks this value after
     * every wait: a stale attempt sees that a newer run (or a stop) replaced it and exits without
     * starting a session, instead of resurrecting a task the user already stopped.
     */
    @Volatile private var generation: Int = 0

    /**
     * Bumped on every recovery **attempt** — deliberately separate from [generation].
     *
     * Keeping one counter for both meant a retry could not tell "the user stopped the task" from
     * "a newer retry replaced me". With two counters, a stale attempt can be invalidated without
     * cancelling the task, which is what stops a wedged retry from blocking the next one.
     */
    @Volatile private var attemptGeneration: Long = 0L

    /** Keeps the reconnect/recovery status to one line per state change. */
    private val statusGate = RunStatusGate()

    /** When this run last produced any event, on the monotonic clock. */
    @Volatile private var lastEventAt: Long = 0L

    /** Announces "still working" once per phase, so a long pause cannot spam the timeline. */
    private val idleNoticeGate = IdleNoticeGate()

    @Volatile private var watchdogJob: Job? = null

    /**
     * Set when the watchdog had to break a silent session.
     *
     * Breaking it makes the bridge report its own failure ("stopped by the user"), which would
     * otherwise be classified as a deliberate stop and end the task. The flag lets the
     * supervisor read that failure as the stall it really was.
     */
    @Volatile private var stallDetected: Boolean = false

    /**
     * True once this leg of the task produced a visible answer or real tool work.
     *
     * A bridge can report `SessionCompleted` for a turn that never reached the provider: the
     * process exits cleanly, the CLI prints its summary, and nothing was ever answered. The screen
     * then showed "task completed" with an empty answer, which reads as if the work had been done.
     * This flag lets [handleEmptyCompletion] tell a real finish from a hollow one and continue the
     * task instead of claiming a result that does not exist.
     */
    @Volatile private var legProducedWork: Boolean = false

    /**
     * Consecutive hollow completions tolerated before the run is reported instead of retried.
     *
     * Bounded so a provider that always returns nothing cannot be retried for ever.
     */
    @Volatile private var emptyCompletionRetries: Int = 0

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
     * Derived from the **recovery stage**, never from `retryJob.isActive`. A retry coroutine that
     * is wedged inside a blocking call keeps its job active for ever; using that as the answer is
     * what made the screen report "reconnecting" indefinitely and made the watchdog refuse to
     * recover ("the retry job is active"). A stage that is past its own deadline is treated as
     * finished by [recoveryInFlightMillis], so a dead attempt can no longer block a new one.
     */
    val isResuming: Boolean
        get() = when (recoveryStage) {
            RecoveryStage.IDLE, RecoveryStage.RESUMED, RecoveryStage.UNRECOVERABLE -> false
            else -> true
        }

    /** The newest recovery state, for the single status card and the diagnostics page. */
    fun recoverySnapshot(): RecoverySnapshot = synchronized(lock) {
        RecoverySnapshot(
            stage = recoveryStage,
            attempt = recoveryAttempt,
            maxAttempts = recoveryMaxAttempts,
            lastError = lastFailureReason,
            errorClass = lastFailureClass,
            updatedAtMillis = recoveryUpdatedAt,
        )
    }

    /** One immutable view of the recovery state machine. */
    data class RecoverySnapshot(
        val stage: RecoveryStage = RecoveryStage.IDLE,
        val attempt: Int = 0,
        val maxAttempts: Int = 0,
        val lastError: String = "",
        val errorClass: String = "",
        val updatedAtMillis: Long = 0L,
    )

    /**
     * Current phase of the run, as last reported by a bridge.
     *
     * Silence means different things in each phase, so every watchdog decision is taken against
     * this value and [phaseChangedAt] instead of a single global timeout.
     */
    @Volatile private var currentPhase: RunPhase = RunPhase.PREPARING_RUNTIME

    @Volatile private var phaseChangedAt: Long = 0L

    /** Last time a running tool proved it was still working (progress line, not just start). */
    @Volatile private var lastToolActivityAt: Long = 0L

    /** The tool currently executing, or null. Provider silence is expected while this is set. */
    @Volatile private var activeToolName: String? = null

    /** True while the run is waiting for the user to approve a tool: no provider bound applies. */
    @Volatile private var awaitingApproval: Boolean = false

    @Volatile private var recoveryStage: RecoveryStage = RecoveryStage.IDLE
    @Volatile private var recoveryAttempt: Int = 0
    @Volatile private var recoveryMaxAttempts: Int = 0
    @Volatile private var recoveryUpdatedAt: Long = 0L

    /** When the current recovery *cycle* began; bounds the whole reconnect sequence. */
    @Volatile private var recoveryCycleStartedAt: Long = 0L

    /** When the currently running retry attempt began, used to declare a wedged attempt dead. */
    @Volatile private var recoveryAttemptStartedAt: Long = 0L

    @Volatile private var lastFailureReason: String = ""
    @Volatile private var lastFailureClass: String = ""

    private val lock = Any()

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

    /**
     * Reads the pending outcome without consuming it.
     *
     * [MainViewModel.restoreAgentRun] needs to know whether a finished answer is waiting before
     * it decides to resume anything; consuming it there would lose it when the screen is not
     * ready to display it yet.
     */
    fun peekOutcome(projectId: String): RunOutcome? = synchronized(textLock) {
        pendingOutcome?.takeIf { it.projectId == projectId }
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
            registry = AgentRegistry.builtIns(claude, deepSeek, antigravity)

            listOf(claude, deepSeek, antigravity).forEach { bridge ->
                scope.launch {
                    bridge.events.collect { event ->
                        // Ownership comes first: an event from a session this host already
                        // retired must never reach the supervisor, the recorded run state or
                        // the screen. This is what stops a late failure from a replaced
                        // session clearing the new run or scheduling a second one.
                        if (!acceptsFromLiveRun(bridge, event)) return@collect
                        // Any accepted event is proof of life for the watchdog, including the
                        // ones the supervisor consumes below. A stale event is not: it would
                        // keep a wedged new session looking alive.
                        lastEventAt = SystemClock.elapsedRealtime()
                        // The phase is recorded before the failure decision: a timeout message
                        // must name the step the run was really in.
                        trackPhase(event)
                        // A recoverable stop is consumed here: the run continues instead of
                        // being reported as finished.
                        if (handleFailure(bridge, event)) return@collect
                        // A "completed" turn that produced nothing is not a result: continue it
                        // rather than showing an empty answer as if the task had finished.
                        if (handleEmptyCompletion(bridge, event)) return@collect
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
     * Continues a task whose session ended without answering anything.
     *
     * The bridge reported a clean completion, but no text reached the screen and no tool ran, so
     * nothing was actually produced. Reporting that as "task completed" is the single most
     * misleading thing the app can do — the user is left with an empty answer and no error — and
     * it is exactly what a provider that drops the request but closes the process cleanly looks
     * like. The task is therefore continued with its context intact, within a small bound; if the
     * provider keeps returning nothing, the real cause is reported instead of being hidden.
     */
    private fun handleEmptyCompletion(bridge: RuntimeBridge, event: RuntimeEvent): Boolean {
        if (event !is RuntimeEvent.SessionCompleted) return false
        if (!installed || userStopped) return false
        val kind = runningKind ?: return false
        if (registry.require(kind).runtime !== bridge) return false
        val request = lastRequest ?: return false
        // A real answer was streamed, or a tool did real work: this is a genuine finish.
        if (legProducedWork) return false
        if (synchronized(textLock) { liveText.isNotBlank() }) return false
        val policy = policyProvider()
        if (!policy.enabled) return false
        if (emptyCompletionRetries >= MAX_EMPTY_COMPLETION_RETRIES) return false
        if (recoveryCycleExpired()) return false
        emptyCompletionRetries += 1
        Log.w(
            TAG,
            "Session completed without producing anything (${emptyCompletionRetries}/" +
                "$MAX_EMPTY_COMPLETION_RETRIES); continuing the task",
        )
        // The watchdog is ending here; clearing the handle first lets the new attempt arm its own.
        watchdogJob = null
        val decision = RunRetryPolicy.decide(
            attempt = autoResumeAttempt,
            reason = EMPTY_ANSWER_REASON,
            policy = policy,
            totalAttempts = totalResumeAttempts,
        )
        if (decision !is ResumeDecision.Retry) return false
        scheduleResume(kind, request, decision, policy)
        return true
    }

    /**
     * True when [event] can be attributed to the run this host is driving.
     *
     * Three gates, cheapest first:
     *
     *  1. **No supervised run** — an auto-fix round starts a bridge directly so the screen owns
     *     that session; its events must still reach the UI. Nothing here can be stale because
     *     nothing else claims them.
     *  2. **Bridge identity** — only the bridge that owns [runningKind] may change the run.
     *     A second bridge finishing an older session cannot end the current one.
     *  3. **Session identity** — [RunSessionGuard] accepts only the session the run announced;
     *     an id it already retired is a replaced session and is dropped.
     *
     * A `SessionStarted`, on the other hand, is how a run (or its continuation) announces
     * itself, so it rotates ownership instead of being matched against the old id.
     */
    private fun acceptsFromLiveRun(bridge: RuntimeBridge, event: RuntimeEvent): Boolean {
        val kind = runningKind ?: return true
        val owned = runCatching { registry.require(kind).runtime }.getOrNull() ?: return true
        if (owned !== bridge) return false
        if (event is RuntimeEvent.SessionStarted) {
            sessionGuard.observeStarted(event.sessionId)
            // The id is known from the announcement, not only from the (much later) return of
            // `startSession`. Reconnect status lines carry it, so the screen can show them.
            lastSessionId = event.sessionId
            return true
        }
        if (sessionGuard.isOwned(event.sessionId)) return true
        Log.d(
            TAG,
            "Ignored ${event::class.simpleName} from a replaced session " +
                "(run #${sessionGuard.currentRunId()})",
        )
        return false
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

    // ------------------------------------------------------- phase and recovery

    private fun now(): Long = SystemClock.elapsedRealtime()

    /**
     * Records the phase a bridge really reached.
     *
     * This is what makes the watchdog phase-aware. Two transitions matter most:
     *
     *  - `SessionStarted` no longer means "connected". A bridge announces its session before the
     *    process exists, so the run stays in a startup phase until real provider output arrives.
     *  - `ToolCompleted` starts the *first-response* budget again. The provider must answer after
     *    a tool; treating that silence as a long tool run is exactly how a run froze after Bash.
     */
    private fun trackPhase(event: RuntimeEvent) {
        when (event) {
            is RuntimeEvent.RunStatus -> {
                event.recovery?.let { stage ->
                    synchronized(lock) {
                        recoveryStage = stage
                        recoveryUpdatedAt = now()
                    }
                    recoveryMaxAttempts = maxOf(recoveryMaxAttempts, event.maxAttempts)
                    if (event.attempt > 0) recoveryAttempt = event.attempt
                }
                setPhase(event.phase)
            }
            is RuntimeEvent.SessionStarted -> {
                // A new leg of the task begins: what the previous leg produced no longer says
                // anything about whether *this* one answered.
                legProducedWork = false
                if (!currentPhase.hasProviderEvidence && !currentPhase.isTerminal) {
                    setPhase(RunPhase.STARTING_PROCESS)
                }
            }
            is RuntimeEvent.AssistantDelta -> {
                if (event.text.isNotBlank()) legProducedWork = true
                RunDiagnostics.noteFirstResponse()
                activeToolName = null
                setPhase(RunPhase.STREAMING)
                markRecovered()
            }
            is RuntimeEvent.ReasoningSummary, is RuntimeEvent.ReasoningProgress -> {
                RunDiagnostics.noteFirstResponse()
                setPhase(RunPhase.STREAMING)
                markRecovered()
            }
            is RuntimeEvent.ToolStarted -> {
                legProducedWork = true
                activeToolName = event.toolName
                lastToolActivityAt = now()
                awaitingApproval = false
                RunDiagnostics.noteToolActivity(event.toolName)
                setPhase(RunPhase.EXECUTING_TOOL)
                markRecovered()
            }
            is RuntimeEvent.ToolProgress -> {
                // A tool that reports progress is working, whatever the provider is doing.
                activeToolName = event.toolName
                lastToolActivityAt = now()
                setPhase(RunPhase.EXECUTING_TOOL)
            }
            is RuntimeEvent.ToolRequested -> {
                // The run is waiting on the user, not on the provider: no provider bound applies.
                awaitingApproval = true
                setPhase(RunPhase.EXECUTING_TOOL)
            }
            is RuntimeEvent.ToolApproved, is RuntimeEvent.ToolRejected -> {
                awaitingApproval = false
                setPhase(RunPhase.WAITING_FIRST_RESPONSE)
            }
            is RuntimeEvent.ToolCompleted -> {
                if (event.summary.isNotBlank()) legProducedWork = true
                activeToolName = null
                awaitingApproval = false
                lastToolActivityAt = now()
                RunDiagnostics.noteToolActivity("completed ${event.toolName}")
                // The model must now answer about the tool result: this is a first-response wait,
                // not an open-ended tool run.
                setPhase(RunPhase.WAITING_FIRST_RESPONSE)
            }
            is RuntimeEvent.SessionCompleted -> setPhase(RunPhase.COMPLETED)
            is RuntimeEvent.SessionFailed -> setPhase(RunPhase.FAILED)
            else -> Unit
        }
    }

    private fun setPhase(phase: RunPhase) {
        if (currentPhase == phase) return
        val previous = currentPhase
        currentPhase = phase
        phaseChangedAt = now()
        RunDiagnostics.enterPhase(phase)
        RunDiagnostics.log("phase $previous -> $phase")
    }

    /**
     * Records that a reconnected run really came back, the first time it produces evidence.
     *
     * This is the confirmation the UI needs ("reconnected, continuing"), and it also stops
     * [isResuming] from reporting a permanent reconnect. It is deliberately driven by provider
     * output or a real tool, never by `SessionStarted`.
     */
    private fun markRecovered() {
        if (!installed) return
        val stage = recoveryStage
        if (stage == RecoveryStage.IDLE || stage == RecoveryStage.RESUMED || stage.isTerminal) return
        recoveryCycleStartedAt = 0L
        publishRecovery(
            RecoveryStage.RESUMED,
            title = appContext.getString(R.string.run_recovery_resumed),
            detail = currentPhase.id,
            attempt = recoveryAttempt,
            maxAttempts = recoveryMaxAttempts,
            phase = currentPhase,
        )
        RunDiagnostics.log("recovery resumed in attempt $recoveryAttempt")
    }

    /**
     * Publishes the one recovery state the screen renders.
     *
     * `tryEmit` rather than a suspending `emit`: recovery must not be able to block on a full
     * event buffer, and the value is idempotent.
     */
    private fun publishRecovery(
        stage: RecoveryStage,
        title: String,
        detail: String = "",
        attempt: Int = recoveryAttempt,
        maxAttempts: Int = recoveryMaxAttempts,
        phase: RunPhase = RunPhase.RECOVERING,
        errorClass: String = lastFailureClass,
        redactedError: String = lastFailureReason,
    ) {
        synchronized(lock) {
            recoveryStage = stage
            recoveryAttempt = attempt
            recoveryMaxAttempts = maxAttempts
            recoveryUpdatedAt = now()
        }
        RunDiagnostics.enterRecovery(stage, attempt, maxAttempts)
        // RESUMED is reported *after* the run already went back to streaming; re-assigning the
        // RECOVERING phase there would reset the silence clock and hide the real phase.
        if (stage != RecoveryStage.RESUMED) {
            RunDiagnostics.enterPhase(phase)
            currentPhase = phase
            phaseChangedAt = now()
        }
        eventBus.tryEmit(
            RuntimeEvent.RunStatus(
                sessionId = lastSessionId,
                phase = phase,
                title = title,
                detail = detail,
                recovery = stage,
                attempt = attempt,
                maxAttempts = maxAttempts,
                errorClass = errorClass,
                redactedError = redactedError,
                terminal = stage.isTerminal,
            ),
        )
    }

    /**
     * True while a retry attempt is genuinely in flight.
     *
     * Unlike the old `retryJob?.isActive`, an attempt that is past its deadline counts as dead, so
     * a wedged job can never block the next recovery. This is the deadlock that left the task
     * reconnecting for ever with a spinner on screen.
     */
    private fun recoveryInFlight(): Boolean {
        val job = retryJob ?: return false
        if (!job.isActive) return false
        val startedAt = recoveryAttemptStartedAt
        if (startedAt == 0L) return true
        val deadline = policyProvider().phaseTimeouts.recoveryAttemptDeadlineMillis.coerceAtLeast(1L)
        return now() - startedAt < deadline
    }

    /** True when the whole reconnect sequence has run out of time. */
    private fun recoveryCycleExpired(): Boolean {
        val startedAt = recoveryCycleStartedAt
        if (startedAt == 0L) return false
        return now() - startedAt >= policyProvider().recoveryCycleDeadlineMillis()
    }

    private fun resetRecovery() {
        recoveryCycleStartedAt = 0L
        recoveryAttemptStartedAt = 0L
        synchronized(lock) {
            recoveryStage = RecoveryStage.IDLE
            recoveryAttempt = 0
            recoveryMaxAttempts = 0
            recoveryUpdatedAt = now()
        }
        RunDiagnostics.enterRecovery(RecoveryStage.IDLE, 0, 0)
    }

    /**
     * Ends the previous runtime, bounded in time, before a new attempt may start one.
     *
     * Returns false when the teardown did not complete within [timeoutMillis]. The caller reports
     * that honestly instead of pretending the old session is gone; a leaked process is exactly
     * what makes the *next* session drop its events.
     */
    private suspend fun stopRuntimeBounded(kind: AgentKind, timeoutMillis: Long): Boolean {
        val runtime = runCatching { registry.require(kind).runtime }.getOrNull() ?: return true
        return withTimeoutOrNull(timeoutMillis.coerceAtLeast(1L)) {
            runCatching { runtime.stopActiveSession() }
            true
        } == true
    }

    /** Clears the replay bookkeeping once a run reached a terminal state. */
    private fun resetRunState() {
        lastRequest = null
        autoResumeAttempt = 0
        totalResumeAttempts = 0
        progressMark = 0
        stalledWithoutProgress = 0
        legProducedWork = false
        emptyCompletionRetries = 0
        userStopped = false
        steeringRounds = 0
        stallDetected = false
        watchdogJob?.cancel()
        watchdogJob = null
        retryJob?.cancel()
        retryJob = null
        activeToolName = null
        awaitingApproval = false
        idleNoticeGate.reset()
        resetRecovery()
        // The session is over: retire its id so a duplicate terminal event (a bridge that
        // reports both its own failure and the CLI exit) cannot run the next step twice.
        sessionGuard.endRun()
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
        // A session the watchdog broke reports "stopped by the user". It was not: reading it as
        // a user stop would end a task that is merely wedged, so it is reported as the stall it
        // is and continues with the normal budget.
        val reason = if (stallDetected) {
            stallDetected = false
            STALLED_RUN_REASON
        } else {
            event.reason
        }
        val policy = policyProvider()
        // Redacted failure record first: every later decision and the diagnostics page use it.
        lastFailureReason = reason
        lastFailureClass = RunFailureClassifier.classify(reason).name
        RunDiagnostics.recordError(
            RuntimeErrorDetails(
                exceptionClass = lastFailureClass,
                rootCause = redactSecrets(reason),
                provider = request.provider.kind.title,
                httpStatus = httpStatusOf(reason),
                runtimeExitCode = exitCodeOf(reason),
                sessionId = event.sessionId,
                attemptId = autoResumeAttempt.toLong(),
                lastSuccessfulEvent = currentPhase.id,
                lastToolActivity = activeToolName ?: "",
                networkOnline = NetworkStatus.isOnline(appContext),
                recoveryStage = recoveryStage.id,
                atMillis = System.currentTimeMillis(),
            ),
        )
        // Progress resets the consecutive counter. A task that keeps producing output is long,
        // not stuck, so it must never hit the "tried too often" wall while it is still moving.
        if (autoResumeAttempt > 0 && hasProgressSinceResume()) {
            autoResumeAttempt = 0
            // Real progress ends the previous reconnect cycle: its deadline must not be spent by
            // a long run that already recovered successfully.
            recoveryCycleStartedAt = 0L
        }
        // A stall that produced nothing usable is not a fresh failure to reconnect from: it is
        // the same one repeating. Counting those separately is what bounds the reconnect loop,
        // which otherwise restarts for ever while the screen shows "attempt 1".
        if (reason == STALLED_RUN_REASON && stallBudgetExhausted()) {
            Log.w(TAG, "Run stalled $stalledWithoutProgress times without progress; reporting")
            scope.launch {
                emitFailure(
                    appContext.getString(
                        R.string.run_stall_repeated_no_progress,
                        stalledWithoutProgress.toString(),
                    ),
                )
            }
            return true
        }
        // A rate limit tells us exactly when to come back; honour it, bounded by the policy.
        val retryAfter = RetryAfter.honoredMillis(reason, policy)
        val decision = RunRetryPolicy.decide(
            attempt = autoResumeAttempt,
            reason = reason,
            policy = policy,
            totalAttempts = totalResumeAttempts,
            retryAfterMillis = retryAfter,
        )
        Log.d(TAG, "Run stopped (${RunFailureClassifier.classify(reason)}), decision=$decision")
        if (decision !is ResumeDecision.Retry) {
            if (reason != STALLED_RUN_REASON) return false
            // The stall budget is spent. The bridge's own message says "stopped by the user",
            // which is not what happened, so report the real cause instead of passing it on.
            scope.launch { emitFailure(appContext.getString(R.string.run_stall_exhausted)) }
            return true
        }
        if (recoveryCycleExpired()) {
            // Reconnecting for ever is not recovery. Report the last real cause instead.
            Log.w(TAG, "Recovery cycle deadline exceeded; reporting failure")
            scope.launch {
                emitFailure(
                    appContext.getString(R.string.run_resume_reason_unknown) +
                        ": " + redactSecrets(reason),
                )
            }
            return true
        }

        scheduleResume(kind, request, decision, policy)
        return true
    }

    // ----------------------------------------------------------------- watchdog

    /**
     * Guards a run against a session that goes silent and never ends.
     *
     * Every recoverable failure path assumes the bridge will eventually *report* something. A
     * wedged provider request, a CLI blocked on a pipe, or a child process that died without
     * closing the stream never reports anything at all: the task sits in "running" for ever and
     * the only way out is to kill the app.
     *
     * The bound is now **per phase** rather than one global silence window:
     *
     *  - a tool that keeps reporting progress is never touched, whatever the provider is doing;
     *  - an approval waiting on the user is never treated as a stall;
     *  - after a tool completes, the *first response* budget applies to the provider again, which
     *    is the exact case that used to freeze for minutes ("provider silent after ToolCompleted");
     *  - connecting, spawning and streaming each have their own, much shorter bounds.
     */
    private fun armWatchdog() {
        watchdogJob?.cancel()
        lastEventAt = SystemClock.elapsedRealtime()
        val armedFor = generation
        val attemptAtArm = attemptGeneration
        watchdogJob = scope.launch {
            while (true) {
                delay(WATCHDOG_TICK_MS)
                // A newer run, or a stop, owns the state now.
                if (generation != armedFor) return@launch
                val kind = runningKind ?: return@launch
                if (userStopped) return@launch
                // A newer recovery attempt already replaced this watchdog's session.
                if (attemptGeneration != attemptAtArm) return@launch
                val policy = policyProvider()
                val phase = currentPhase
                val toolActive = activeToolName != null || phase.isToolActive
                if (awaitingApproval) {
                    // The user is the one being waited for; no provider bound applies.
                    continue
                }
                // A tool that reported progress recently is working, even if the model is silent.
                val lastProofOfLife = if (toolActive) {
                    maxOf(lastEventAt, lastToolActivityAt, phaseChangedAt)
                } else {
                    maxOf(lastEventAt, phaseChangedAt)
                }
                val silence = SystemClock.elapsedRealtime() - lastProofOfLife
                // Whether the child process still exists is the one signal that separates "the
                // model is thinking" from "the session is dead": a reasoning model emits nothing
                // for minutes, which looks identical to a wedged session on the wire.
                val alive = runCatching {
                    registry.require(kind).runtime.runtimeAlive
                }.getOrDefault(false)
                val assessment = RunWatchdogPolicy.assess(
                    phase = phase,
                    toolActive = toolActive,
                    silenceMillis = silence,
                    policy = policy,
                    processAlive = alive,
                    kind = kind,
                )

                if (!assessment.isStall) {
                    // Liveness only: a long tool run or a thinking model is silent by nature, so
                    // this must never be treated as a stall. It exists so the screen shows a task
                    // that is *working*, never an error or a timeout, while the model thinks.
                    if (assessment.isThinking &&
                        idleNoticeGate.shouldEmit(phase, silence, assessment.noticeMillis)
                    ) {
                        // `run_thinking` takes (phase, seconds). Passing the phase twice meant the
                        // line said "… quiet for <phase> seconds" and never showed the real wait.
                        emitStatus(
                            R.string.run_thinking,
                            localizedPhase(phase),
                            localizedPhase(phase),
                            (silence / 1_000L).toString(),
                        )
                    }
                    continue
                }

                Log.w(TAG, "No output for ${silence}ms in phase $phase; continuing the task")
                stallDetected = true
                val silentSeconds = (silence / 1_000L).toString()
                emitStatus(R.string.run_stalled, localizedPhase(phase), localizedPhase(phase), silentSeconds)
                // Break the wedged session, bounded: a bridge that cannot stop must not keep the
                // task waiting as well.
                val stopped = stopRuntimeBounded(
                    kind,
                    policy.phaseTimeouts.runtimeShutdownMillis,
                )
                if (!stopped) {
                    Log.w(TAG, "Runtime did not stop within its shutdown bound; reporting it")
                }
                // Give the bridge a moment to report; a bridge that never reports would leave
                // the run waiting again, so continue it directly instead.
                delay(STALL_GRACE_MS)
                if (generation != armedFor) return@launch
                if (userStopped) return@launch
                if (attemptGeneration != attemptAtArm) return@launch
                // Never gated on `retryJob.isActive`: a wedged retry must not block recovery.
                if (stallDetected) {
                    stallDetected = false
                    continueStalledRun(kind)
                }
                return@launch
            }
        }
    }

    /** Continues a run the watchdog broke, when no bridge failure arrived to do it instead. */
    private fun continueStalledRun(kind: AgentKind) {
        if (!installed || userStopped) return
        if (kind != runningKind) return
        val request = lastRequest ?: return
        val policy = policyProvider()
        if (autoResumeAttempt > 0 && hasProgressSinceResume()) {
            autoResumeAttempt = 0
            recoveryCycleStartedAt = 0L
        }
        // A task that keeps stalling without producing anything must be reported, not restarted
        // again: the endless reconnect loop is what left the user staring at the same screen for
        // half an hour. Checked before the retry decision so the budget cannot be spent on a leg
        // that has already proven it produces nothing.
        val exhausted = stallBudgetExhausted()
        val decision = RunRetryPolicy.decide(
            attempt = autoResumeAttempt,
            reason = STALLED_RUN_REASON,
            policy = policy,
            totalAttempts = totalResumeAttempts,
        )
        // The watchdog is ending here. Clearing the handle first means the arming inside
        // [scheduleResume] cannot cancel the coroutine that is still unwinding this one.
        watchdogJob = null
        if (!exhausted && decision is ResumeDecision.Retry && !recoveryCycleExpired()) {
            scheduleResume(kind, request, decision, policy)
        } else {
            // The budget is spent. Report it rather than pretend the task is still working.
            val detail = appContext.getString(
                R.string.run_stall_repeated_no_progress,
                stalledWithoutProgress.toString(),
            )
            scope.launch {
                emitFailure(
                    if (exhausted) detail else appContext.getString(R.string.run_stall_exhausted),
                )
            }
        }
    }

    /** How much *new* answer text arrived since the last continuation was launched. */
    private fun newTextSinceResume(): Int =
        (synchronized(textLock) { liveText.length } - progressMark).coerceAtLeast(0)

    /**
     * True when the run produced a *meaningful* amount of output since the last continuation.
     *
     * A single streamed token is not progress. A wedged provider very often emits one fragment
     * and then dies, and treating that as progress reset the retry budget (and the recovery-cycle
     * clock) on every round, so the task reconnected for ever while producing nothing. Anything
     * shorter than [MEANINGFUL_PROGRESS_CHARS] therefore does not buy a new budget; it counts
     * against [stalledWithoutProgress] instead.
     */
    private fun hasProgressSinceResume(): Boolean =
        newTextSinceResume() >= MEANINGFUL_PROGRESS_CHARS

    /**
     * Records whether the finished leg produced real work and reports the run when it did not.
     *
     * Returns true when the supervisor must stop retrying: the task stalled several times in a
     * row without producing anything, so another reconnect would only repeat the same wait. The
     * user gets a precise message instead of a spinner that never ends.
     */
    private fun stallBudgetExhausted(): Boolean {
        if (hasProgressSinceResume()) {
            stalledWithoutProgress = 0
            return false
        }
        stalledWithoutProgress += 1
        return stalledWithoutProgress >= MAX_STALLED_RECOVERIES
    }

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
        // A steering round is its own attempt: stale copies of it must not be able to start.
        attemptGeneration += 1
        val attemptId = attemptGeneration
        retryJob = scope.launch {
            recoveryAttemptStartedAt = now()
            emitStatus(
                R.string.run_steering_applying,
                instructions.joinToString(" · ").take(200),
            )
            keepProcessAlive(request.projectSlug)
            // The interjection is not a recovery attempt, so the failure budget restarts: the
            // continuation must not be refused because earlier reconnects used it up.
            autoResumeAttempt = 0
            recoveryCycleStartedAt = 0L
            progressMark = synchronized(textLock) { liveText.length }
            armWatchdog()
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
                if (attemptGeneration != attemptId) return@launch
                Log.e(TAG, "Could not continue with the interjection", error)
                emitFailure(redactedMessage(error))
            } finally {
                if (attemptGeneration == attemptId) {
                    retryJob = null
                    recoveryAttemptStartedAt = 0L
                }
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
        // A stale attempt must not start once a newer run (or a stop) took over. The attempt id
        // is separate from the task generation, so a retry can be replaced without cancelling the
        // task, and a retry that never returns can never block the next one.
        val scheduledFor = generation
        val attemptId = attemptGeneration + 1
        attemptGeneration = attemptId
        recoveryAttempt = decision.attempt + 1
        recoveryMaxAttempts = policy.maxAttempts
        if (recoveryCycleStartedAt == 0L) recoveryCycleStartedAt = now()

        // Supersede the previous attempt instead of waiting on it. This is the fix for the
        // "retry job never completes" deadlock: the new attempt owns the state from here, and a
        // job that is past its own deadline is treated as dead rather than as a blocker.
        if (recoveryInFlight()) {
            Log.d(TAG, "Superseding recovery attempt that is still within its deadline")
        }
        retryJob?.cancel()
        retryJob = scope.launch {
            recoveryAttemptStartedAt = now()
            try {
                awaitAndContinue(kind, request, decision, policy, scheduledFor, attemptId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (generation != scheduledFor || userStopped || attemptGeneration != attemptId) {
                    return@launch
                }
                Log.e(TAG, "Resume failed to start", error)
                val failureReason = redactedMessage(error)
                lastFailureReason = failureReason
                lastFailureClass = RunFailureClassifier.classify(failureReason).name
                RunDiagnostics.recordError(
                    RuntimeErrorDetails(
                        exceptionClass = error::class.simpleName ?: "Throwable",
                        rootCause = failureReason,
                        provider = request.provider.kind.title,
                        httpStatus = httpStatusOf(failureReason),
                        runtimeExitCode = exitCodeOf(failureReason),
                        sessionId = lastSessionId,
                        attemptId = attemptId,
                        lastSuccessfulEvent = currentPhase.id,
                        lastToolActivity = activeToolName ?: "",
                        networkOnline = NetworkStatus.isOnline(appContext),
                        recoveryStage = recoveryStage.id,
                        atMillis = System.currentTimeMillis(),
                    ),
                )
                // A reconnect that fails to start is retried through the same budget: the first
                // start failure used to end the task, which is why one bad step stopped recovery.
                val next = RunRetryPolicy.decide(
                    attempt = autoResumeAttempt,
                    reason = failureReason,
                    policy = policy,
                    totalAttempts = totalResumeAttempts,
                    retryAfterMillis = RetryAfter.honoredMillis(failureReason, policy),
                )
                if (next is ResumeDecision.Retry && !recoveryCycleExpired()) {
                    scope.launch { scheduleResume(kind, request, next, policy) }
                } else {
                    publishRecovery(
                        RecoveryStage.UNRECOVERABLE,
                        title = appContext.getString(R.string.run_resume_stopped),
                        detail = failureReason,
                        attempt = autoResumeAttempt,
                        maxAttempts = policy.maxAttempts,
                        errorClass = lastFailureClass,
                        redactedError = failureReason,
                    )
                    emitFailure(failureReason)
                }
            } finally {
                if (attemptGeneration == attemptId) {
                    retryJob = null
                    recoveryAttemptStartedAt = 0L
                }
            }
        }
    }

    /**
     * The waiting half of a recovery attempt: backoff, connectivity, old-runtime teardown, start.
     *
     * Every step is announcable and every step is bounded, so the single recovery card always has
     * a real state to show and the task can never sit in one of them indefinitely.
     */
    private suspend fun awaitAndContinue(
        kind: AgentKind,
        request: RunRequest,
        decision: ResumeDecision.Retry,
        policy: AutoResumePolicy,
        scheduledFor: Int,
        attemptId: Long,
    ) {
        val reason = failureLabel(decision.kind)
        publishRecovery(
            RecoveryStage.RECONNECTING,
            title = AppStrings.get(appContext, R.string.run_resume_reconnecting, reason),
            detail = redactSecrets(lastFailureReason),
            attempt = recoveryAttempt,
            maxAttempts = policy.maxAttempts,
        )
        // Re-claim the foreground slot immediately. The bridge has already stopped the
        // service, so without this the app is a plain background process during the
        // backoff and the system may reclaim it, which loses the task entirely.
        keepProcessAlive(request.projectSlug)

        if (ResumeGate.shouldWaitForNetwork(policy, NetworkStatus.isOnline(appContext))) {
            publishRecovery(
                RecoveryStage.WAITING_NETWORK,
                title = AppStrings.get(appContext, R.string.run_resume_waiting_network),
                detail = reason,
                attempt = recoveryAttempt,
                maxAttempts = policy.maxAttempts,
            )
            val restored = NetworkStatus.awaitOnline(appContext, ResumeGate.networkWaitBudgetMillis(policy))
            if (!restored) {
                publishRecovery(
                    RecoveryStage.UNRECOVERABLE,
                    title = appContext.getString(R.string.run_resume_waiting_network),
                    detail = appContext.getString(R.string.run_resume_offline_exhausted),
                    attempt = recoveryAttempt,
                    maxAttempts = policy.maxAttempts,
                )
                emitFailure(appContext.getString(R.string.run_resume_offline_exhausted))
                return
            }
        }
        // The delay is inside the coroutine, so the user can still stop the task while it waits.
        // It also ends early when connectivity returns, so a reconnect never waits out a backoff
        // that the network already made pointless.
        NetworkStatus.awaitBackoffOrNetworkReturn(appContext, decision.delayMillis)
        if (generation != scheduledFor || userStopped || attemptGeneration != attemptId) return
        if (recoveryCycleExpired()) {
            publishRecovery(
                RecoveryStage.UNRECOVERABLE,
                title = appContext.getString(R.string.run_resume_stopped),
                detail = redactSecrets(lastFailureReason),
                attempt = autoResumeAttempt,
                maxAttempts = policy.maxAttempts,
            )
            emitFailure(appContext.getString(R.string.run_stall_exhausted))
            return
        }

        autoResumeAttempt = decision.attempt + 1
        totalResumeAttempts += 1
        // Snapshot the answer length before the continuation starts: anything the next
        // attempt streams counts as progress and buys the task a fresh attempt budget.
        progressMark = synchronized(textLock) { liveText.length }

        // The old runtime is torn down *before* the new one starts, and the teardown is bounded.
        // Starting a second session on top of a wedged one is what produced a leaked process
        // whose stale events then fought the new session for the same run.
        publishRecovery(
            RecoveryStage.STOPPING_OLD_RUNTIME,
            title = AppStrings.get(appContext, R.string.run_resume_stopping_old, reason),
            detail = reason,
            attempt = autoResumeAttempt,
            maxAttempts = policy.maxAttempts,
        )
        val stopped = stopRuntimeBounded(kind, policy.phaseTimeouts.runtimeShutdownMillis)
        if (generation != scheduledFor || userStopped || attemptGeneration != attemptId) return

        keepProcessAlive(request.projectSlug)
        publishRecovery(
            RecoveryStage.STARTING_NEW_RUNTIME,
            title = AppStrings.get(
                appContext,
                R.string.run_resume_continuing,
                autoResumeAttempt.toString(),
                policy.maxAttempts.toString(),
            ),
            detail = if (stopped) reason else appContext.getString(R.string.run_resume_stop_incomplete),
            attempt = autoResumeAttempt,
            maxAttempts = policy.maxAttempts,
        )
        // The continuation is a session like any other: it needs the same silence guard,
        // otherwise a resumed session that never answers waits for ever.
        armWatchdog()
        lastSessionId = registry.require(kind).runtime.startSession(
            projectId = request.projectId,
            projectSlug = request.projectSlug,
            projectKind = request.projectKind,
            prompt = request.prompt + resumeSuffixBounded(request),
            conversationHistory = request.conversationHistory,
            provider = request.provider,
            selectedSkill = request.selectedSkill,
        )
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
     *
     * The whole block is bounded by [PromptBudget]: the resume text is attached to a prompt that
     * already contains the conversation, and an unbounded resume block is one of the ways a
     * continuation became too large for the model to accept at all.
     */
    private fun resumeSuffixBounded(request: RunRequest): String {
        if (autoResumeAttempt <= 0) return ""
        val instructions = resumePromptProvider(request.projectId, request.chatId).trim()
        val partial = synchronized(textLock) { liveText }.trim().takeLast(RESUME_PARTIAL_CHARS)
        if (instructions.isBlank() && partial.isBlank()) return ""
        val block = buildString {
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
        val bounded = PromptBudget.boundResumeBlock(block)
        RunDiagnostics.log("resume block ${block.length} chars -> ${bounded.length} chars")
        return bounded
    }

    /**
     * Reports a state change once.
     *
     * Reconnects repeat: the same "connection lost" line would otherwise be appended for every
     * attempt and bury the run's real progress. [statusGate] drops an identical consecutive line
     * so the status surface stays a single, readable card.
     */
    private suspend fun emitStatus(resId: Int, detail: String, vararg args: String) {
        val title = AppStrings.get(appContext, resId, *args)
        if (!statusGate.shouldEmit(title, detail)) return
        eventBus.emit(RuntimeEvent.RuntimeLog(lastSessionId, title, detail))
    }

    /**
     * The run phase in the user's language.
     *
     * Phase names used to be shown in English inside otherwise translated sentences ("no response
     * for 77 s while starting the runtime process"), which made the one message that matters for
     * diagnosis the least readable one on the screen.
     */
    private fun localizedPhase(phase: RunPhase): String = appContext.getString(
        when (phase) {
            RunPhase.PREPARING_RUNTIME -> R.string.run_phase_preparing
            RunPhase.STARTING_PROCESS -> R.string.run_phase_starting
            RunPhase.CONNECTING_PROVIDER -> R.string.run_phase_connecting
            RunPhase.WAITING_FIRST_RESPONSE -> R.string.run_phase_first_response
            RunPhase.STREAMING -> R.string.run_phase_streaming
            RunPhase.EXECUTING_TOOL -> R.string.run_phase_tool
            RunPhase.RECOVERING -> R.string.run_phase_recovering
            RunPhase.COMPLETED -> R.string.run_phase_completed
            RunPhase.FAILED -> R.string.run_phase_failed
        },
    )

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
        val failedSessionId = lastSessionId
        // The single recovery card must end in a real state, never in a spinner.
        lastFailureReason = redactSecrets(reason)
        lastFailureClass = RunFailureClassifier.classify(reason).name
        publishRecovery(
            RecoveryStage.UNRECOVERABLE,
            title = appContext.getString(R.string.run_recovery_unrecoverable),
            detail = lastFailureReason,
            attempt = autoResumeAttempt,
            maxAttempts = recoveryMaxAttempts,
            phase = RunPhase.FAILED,
            errorClass = lastFailureClass,
            redactedError = lastFailureReason,
        )
        setPhase(RunPhase.FAILED)
        // Retire the failed session before reporting it: the screen calls back into
        // [markStopped] with this id, and a late duplicate from the bridge must not revive it.
        sessionGuard.endRun()
        eventBus.emit(RuntimeEvent.SessionFailed(failedSessionId, reason))
        lastRequest = null
        autoResumeAttempt = 0
        totalResumeAttempts = 0
        progressMark = 0
        stalledWithoutProgress = 0
        userStopped = false
        retryJob = null
        recoveryCycleStartedAt = 0L
        recoveryAttemptStartedAt = 0L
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
        attemptGeneration += 1
        autoResumeAttempt = 0
        totalResumeAttempts = 0
        progressMark = 0
        stalledWithoutProgress = 0
        legProducedWork = false
        emptyCompletionRetries = 0
        userStopped = false
        steeringRounds = 0
        stallDetected = false
        clearSteering()
        lastSessionId = ""
        activeChatId = chatId
        runProjectId = projectId
        // A brand new task: no phase, tool or recovery state may leak in from the previous one.
        currentPhase = RunPhase.PREPARING_RUNTIME
        phaseChangedAt = now()
        activeToolName = null
        awaitingApproval = false
        lastToolActivityAt = 0L
        lastFailureReason = ""
        lastFailureClass = ""
        resetRecovery()
        RunDiagnostics.beginRun(kind.title, provider.kind.title, provider.model)
        RunDiagnostics.stageStarted(RunStage.REQUEST_RECEIVED)
        RunDiagnostics.stageFinished(RunStage.REQUEST_RECEIVED)
        RunDiagnostics.enterPhase(RunPhase.PREPARING_RUNTIME)
        // A new task owns new session ids. The previous session is retired here, before the
        // new one can start, so an event still in flight for it cannot be read as this run's.
        sessionGuard.beginRun()
        // Anything still in flight belongs to the previous task; a later stop must not be
        // confused with it, and a stale continuation must never start under this one.
        generation += 1
        // A new task reuses the same words ("connection lost"); start a fresh status surface.
        statusGate.reset()
        idleNoticeGate.reset()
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
        armWatchdog()
        val startedFor = generation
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
                if (error !is CancellationException && generation == startedFor && !userStopped) {
                    onFailure(error)
                }
            }
        }
        return true
    }

    /**
     * Marks the host idle after the screen really saw a terminal event.
     *
     * The session id is required on purpose. This used to be a bare `runningKind = null`, so a
     * terminal event delivered late for a session the user had already replaced cleared the
     * *new* run: the notification's Stop action fell back to the wrong agent and
     * [runningKind] no longer described what was actually running. A retired id is ignored, so
     * the live run keeps its state.
     */
    fun markStopped(sessionId: String) {
        if (sessionGuard.isRetired(sessionId)) return
        sessionGuard.endRun()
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
        stop(runningKind ?: AgentKind.CLAUDE_CODE)
    }

    /**
     * Stops the task for good.
     *
     * Three things have to be true for the stop button to feel like it works, and all three
     * were missing before:
     *
     *  1. **Nothing may continue.** The retry coroutine, the watchdog and any queued
     *     interjection are cancelled, and [generation] is bumped so a continuation that is
     *     already past its wait exits instead of starting a new session.
     *  2. **The screen must react immediately.** [runningKind] is cleared here, synchronously.
     *     It used to be cleared inside a launched coroutine after a suspending call, so a stop
     *     that hung on the bridge never reached the UI at all.
     *  3. **Every bridge is told, not just the selected one.** A bridge may still be inside a
     *     blocking spawn or a read loop, where coroutine cancellation alone is not enough, and
     *     after a continuation the live session may belong to a bridge the screen no longer
     *     names.
     */
    fun stop(kind: AgentKind) {
        if (!installed) return
        // An explicit stop must never be turned into an automatic continuation.
        userStopped = true
        generation += 1
        attemptGeneration += 1
        statusGate.reset()
        clearSteering()
        retryJob?.cancel()
        retryJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        lastRequest = null
        totalResumeAttempts = 0
        autoResumeAttempt = 0
        progressMark = 0
        stalledWithoutProgress = 0
        stallDetected = false
        activeToolName = null
        awaitingApproval = false
        // The UI must stop looking busy now, not after the processes are torn down.
        runningKind = null
        resetRecovery()
        // The stopped session must never be adopted by the next run: retire it before the
        // stop is reported, so the failure the bridges emit on the way out is recognised as
        // belonging to this run and not to whatever starts next.
        val stoppedSessionId = lastSessionId
        sessionGuard.endRun()
        if (clientAttached) {
            // Nothing will report a terminal event for a session that never answered, so the
            // screen is told directly; the bridges also emit their own one when they can.
            scope.launch { eventBus.emit(RuntimeEvent.SessionFailed(stoppedSessionId, STOPPED_BY_USER)) }
        }
        scope.launch { stopEveryBridge() }
    }

    /**
     * Asks every bridge to end its session.
     *
     * Deliberately unfiltered: a bridge that is not running ignores the call, and stopping one
     * that *is* running but whose kind the screen no longer reports is the difference between a
     * stop button that works and one that leaves the agent writing files in the background.
     */
    private suspend fun stopEveryBridge() {
        AgentKind.entries.forEach { candidate ->
            val bridge = runCatching { registry.require(candidate).runtime }.getOrNull() ?: return@forEach
            runCatching { bridge.stopActiveSession() }
                .onFailure { Log.w(TAG, "Could not stop ${candidate.stableId}", it) }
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

    /** How often the watchdog compares the clock against the last event. */
    private const val WATCHDOG_TICK_MS = 15_000L

    /** How long a broken session gets to report its own failure before one is forced. */
    private const val STALL_GRACE_MS = 20_000L

    /**
     * How many times a turn that produced nothing is retried before the cause is reported.
     *
     * Small on purpose: one silent completion is a dropped request and is worth another attempt,
     * but repeating it more than this only delays telling the user that the provider is not
     * answering them at all.
     */
    private const val MAX_EMPTY_COMPLETION_RETRIES = 2

    /**
     * New answer text that counts as real progress after a continuation.
     *
     * A wedged provider typically emits a fragment and then goes silent; treating that as
     * progress is what let the supervisor reconnect for ever. Anything below this is treated as
     * "the leg produced nothing" and spends the stall budget instead of refilling it.
     */
    private const val MEANINGFUL_PROGRESS_CHARS = 200

    /**
     * How many stalls in a row may produce nothing before the task is reported as stuck.
     *
     * Three rounds of "connect, emit almost nothing, fall silent" already prove the provider is
     * not answering. Restarting a fourth time only repeats the wait, so the run fails with the
     * real reason while the user can still hit Retry.
     */
    private const val MAX_STALLED_RECOVERIES = 3

}
