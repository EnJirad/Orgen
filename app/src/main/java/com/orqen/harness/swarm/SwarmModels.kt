package com.orqen.harness.swarm

import java.util.UUID

/**
 * Which model every member of a swarm uses.
 *
 * The three modes map directly to the settings UI: one shared model, a hand-picked model per
 * worker, or "let the app pick" (AUTO) which fills gaps from the provider's own default.
 */
enum class SwarmModelMode(val storageId: String) {
    /** Every agent runs the same provider + model, but in its own isolated session. */
    SHARED("shared"),

    /** Each worker may use a different model, including across providers. */
    PER_WORKER("per_worker"),

    /** The app assigns a model to each worker from what the user has connected. */
    AUTO("auto"),
    ;

    companion object {
        fun fromStorage(value: String?): SwarmModelMode =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase() } ?: SHARED
    }
}

/** How the work is divided between the lead and the workers. */
enum class SwarmTaskAssignment(val storageId: String) {
    /** The user writes each worker's brief up front in the settings sheet. */
    USER_DEFINED("user_defined"),

    /** The lead agent analyses the request and splits it into a dependency-aware task graph. */
    LEAD_PLANNED("lead_planned"),
    ;

    companion object {
        fun fromStorage(value: String?): SwarmTaskAssignment =
            entries.firstOrNull { it.storageId == value?.trim()?.lowercase() } ?: LEAD_PLANNED
    }
}

/** Lifecycle of a single swarm member. Workers never signal task completion themselves. */
enum class SwarmWorkerStatus { PENDING, RUNNING, COMPLETED, FAILED, CANCELLED }

/** Lifecycle of the whole swarm run, driven only by the coordinator. */
enum class SwarmRunStatus { IDLE, PLANNING, RUNNING, MERGING, COMPLETED, FAILED, CANCELLED }

/** One member of the team: the lead, or a worker. */
data class SwarmMember(
    val id: String = UUID.randomUUID().toString(),
    val role: SwarmRole,
    /** Human-readable name shown on the activity card and in the settings sheet. */
    val name: String,
    /** Display label of the provider this member runs on (already localized by the caller). */
    val providerLabel: String,
    /** Stable [com.orqen.harness.model.ProviderKind] name so a session can be rebuilt later. */
    val providerKind: String,
    val model: String,
    /** The user's brief for this worker; blank means the lead agent writes it. */
    val brief: String = "",
    /**
     * What this agent is for.
     *
     * This is the *functional* role (developer, reviewer, tester…) and is separate from [role],
     * which only says whether the member leads the team. It decides whether the member may write
     * files and which tools it is offered.
     */
    val workRole: SwarmWorkRole = SwarmWorkRole.DEVELOPER,
    /** Tools this member may use inside its session. Empty means the role's default set. */
    val allowedTools: Set<String> = emptySet(),
    /** Hard ceiling on the context this member may be given, in tokens. 0 means no override. */
    val contextLimitTokens: Long = 0L,
    /** Per-task timeout for this member. 0 means the swarm default applies. */
    val timeoutMillis: Long = 0L,
    /** How many times a recoverable failure may be retried for this member. */
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    /**
     * Set by the user in HYBRID mode.
     *
     * A locked member is never rewritten by the lead when it fills in the rest of the team, so a
     * deliberate user choice survives an automatic re-plan.
     */
    val locked: Boolean = false,
) {
    val isLead: Boolean get() = role == SwarmRole.LEAD

    /** True only when this member is allowed to change the workspace. */
    val canWriteCode: Boolean get() = workRole.canWriteCode

    /** Tools this member actually gets: its own list, or the role default. */
    val effectiveTools: Set<String>
        get() = if (allowedTools.isNotEmpty()) allowedTools else workRole.defaultTools

    /** True when the member uses a runtime session that can edit files, not a chat completion. */
    val runsInRuntime: Boolean get() = SwarmProviderIds.isAgentRuntime(providerKind)

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
    }
}

enum class SwarmRole { LEAD, WORKER }

/**
 * A single unit of work in the lead agent's task graph.
 *
 * [dependsOn] holds task ids that must finish before this one may start, which is what makes the
 * scheduler's parallelism real instead of a fixed fan-out.
 */
data class SwarmTask(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val detail: String = "",
    val assignedMemberId: String? = null,
    val dependsOn: Set<String> = emptySet(),
    /**
     * Files this task is expected to change.
     *
     * The lead fills this in when it can. Two tasks that declare the same file are serialised by
     * [SwarmTeamPlan.serializeSharedFiles] so parallel workers never overwrite each other.
     */
    val owns: List<String> = emptyList(),
)

/** The lead agent's plan: an acyclic set of tasks. */
data class SwarmTaskGraph(val tasks: List<SwarmTask> = emptyList()) {

    /**
     * Groups tasks into waves that may run concurrently: wave 0 has no dependencies, wave 1 only
     * depends on wave 0, and so on. Tasks caught in a dependency cycle are surfaced by
     * [cycles] instead of being silently dropped or run twice.
     */
    fun waves(): List<List<SwarmTask>> {
        if (tasks.isEmpty()) return emptyList()
        val byId = tasks.associateBy { it.id }
        val pending = tasks.filter { task -> task.dependsOn.none { it in byId } }.toMutableList()
        val placed = mutableSetOf<String>()
        val waves = mutableListOf<List<SwarmTask>>()
        while (pending.isNotEmpty()) {
            val wave = pending.toList()
            waves += wave
            wave.forEach { placed += it.id }
            pending.clear()
            tasks.filter { it.id !in placed }.forEach { task ->
                if (task.dependsOn.all { it in placed } && task.id !in placed) pending += task
            }
        }
        return waves
    }

    /** Ids of tasks that can never run because they sit in a dependency cycle. */
    fun cycles(): List<String> {
        val reachable = waves().flatten().map { it.id }.toSet()
        return tasks.map { it.id }.filter { it !in reachable }
    }

    /** True when every dependency edge points at a task that exists. */
    fun hasDanglingDependency(): Boolean {
        val known = tasks.map { it.id }.toSet()
        return tasks.any { task -> task.dependsOn.any { it !in known } }
    }
}

/** Outcome of one worker's session. */
data class SwarmWorkerResult(
    val memberId: String,
    val status: SwarmWorkerStatus,
    val output: String = "",
    val error: String? = null,
    val startedAtMillis: Long = 0L,
    val finishedAtMillis: Long = 0L,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    /**
     * The task this worker is on right now.
     *
     * The inspector shows it while the worker is [SwarmWorkerStatus.RUNNING], so "what is this agent
     * doing" is answered from the coordinator's own state instead of a guess made in the UI.
     */
    val currentTaskTitle: String = "",
    /** Longer description of [currentTaskTitle], when the lead wrote one. */
    val currentTaskDetail: String = "",
    /** How many tasks this worker has finished, repaired attempts included. */
    val tasksCompleted: Int = 0,
    /** Last time this worker's row changed, used for the live "x ago" label. */
    val updatedAtMillis: Long = 0L,
) {
    val durationMillis: Long get() = (finishedAtMillis - startedAtMillis).coerceAtLeast(0L)

    /** True while the worker is actively executing a task. */
    val isActive: Boolean get() = status == SwarmWorkerStatus.RUNNING
}

/**
 * Budget ceilings for a swarm run. [null] means "not set" rather than "unlimited by accident",
 * so the UI can show an explicit field and the scheduler can skip checks it cannot enforce.
 */
data class SwarmBudget(
    val maxParallelism: Int = DEFAULT_PARALLELISM,
    val maxTokenBudget: Long? = null,
    val maxCostUsdBudget: Double? = null,
) {
    /** Clamped so a pasted value can never spawn unbounded coroutines. */
    fun effectiveParallelism(memberCount: Int): Int =
        maxParallelism.coerceIn(1, MAX_PARALLELISM).coerceAtMost(memberCount.coerceAtLeast(1))

    companion object {
        const val DEFAULT_PARALLELISM = 3
        const val MAX_PARALLELISM = 8
    }
}

/**
 * Persisted per-chat swarm configuration. Kept deliberately free of Android types so it can be
 * stored as JSON and unit tested.
 */
data class SwarmConfig(
    val chatId: String,
    val enabled: Boolean = false,
    val modelMode: SwarmModelMode = SwarmModelMode.SHARED,
    val assignment: SwarmTaskAssignment = SwarmTaskAssignment.LEAD_PLANNED,
    val leadMemberId: String? = null,
    val members: List<SwarmMember> = emptyList(),
    val budget: SwarmBudget = SwarmBudget(),
    val updatedAtMillis: Long = 0L,
    /**
     * How the team is configured: fully automatic, fully manual, or the user's choices plus a
     * lead that fills the gaps.
     */
    val mode: SwarmTeamMode = SwarmTeamMode.MANUAL,
    /** The preset this configuration was created from, when it was. */
    val presetId: String? = null,
) {
    val lead: SwarmMember? get() = members.firstOrNull { it.id == leadMemberId } ?: members.firstOrNull { it.isLead }
    val workers: List<SwarmMember> get() = members.filter { it.role == SwarmRole.WORKER }
    val workerCount: Int get() = workers.size

    /**
     * A swarm needs a lead plus at least one worker. Anything less is a normal single-agent turn,
     * so the caller must fall back to the existing path rather than pretending to run a team.
     */
    val isRunnable: Boolean get() = enabled && lead != null && workerCount >= 1
}

/** Live state of a swarm run, rendered by the activity card and the context inspector. */
data class SwarmRunState(
    val runId: String = UUID.randomUUID().toString(),
    val chatId: String = "",
    val status: SwarmRunStatus = SwarmRunStatus.IDLE,
    val phaseLabel: String = "",
    val taskGraph: SwarmTaskGraph = SwarmTaskGraph(),
    val workers: Map<String, SwarmWorkerResult> = emptyMap(),
    val startedAtMillis: Long = 0L,
    val finishedAtMillis: Long? = null,
    val leadSummary: String = "",
    val blockerReason: String? = null,
    /**
     * Plain-language note when a local fallback planned this run instead of the lead model.
     * Null means the lead really produced the plan.
     */
    val plannerNotice: String? = null,
    /**
     * Work the team did not finish, named explicitly.
     *
     * A run where some tasks failed is still a finished run when other tasks produced real work;
     * the gaps are reported here instead of discarding everything.
     */
    val gaps: List<String> = emptyList(),
    /**
     * Per-task progress, keyed by task id.
     *
     * The coordinator publishes it as each task starts and ends, which is what lets the inspector
     * show the real queue instead of inferring one from the workers' statuses.
     */
    val taskProgress: Map<String, SwarmTaskProgress> = emptyMap(),
) {
    val totalWorkers: Int get() = workers.size
    val completedWorkers: Int get() = workers.count { it.value.status == SwarmWorkerStatus.COMPLETED }
    val failedWorkers: Int get() = workers.count { it.value.status == SwarmWorkerStatus.FAILED }
    val runningWorkers: Int get() = workers.count { it.value.status == SwarmWorkerStatus.RUNNING }

    val totalTasks: Int get() = taskGraph.tasks.size
    val doneTasks: Int get() = taskProgress.count { it.value == SwarmTaskProgress.DONE }
    val runningTasks: Int get() = taskProgress.count { it.value == SwarmTaskProgress.RUNNING }
    val failedTasks: Int get() = taskProgress.count { it.value == SwarmTaskProgress.FAILED }

    /** 0..1 completion of the whole plan, used by the inspector's progress bar. */
    val progressFraction: Float
        get() {
            if (totalTasks <= 0) return if (isTerminal) 1f else 0f
            val settled = taskProgress.count {
                it.value == SwarmTaskProgress.DONE || it.value == SwarmTaskProgress.FAILED
            }
            return (settled.toFloat() / totalTasks.toFloat()).coerceIn(0f, 1f)
        }

    /** Only the coordinator decides this; a worker finishing never completes the task. */
    val isTerminal: Boolean
        get() = status == SwarmRunStatus.COMPLETED ||
            status == SwarmRunStatus.FAILED ||
            status == SwarmRunStatus.CANCELLED

    val totalInputTokens: Long get() = workers.values.sumOf { it.inputTokens }
    val totalOutputTokens: Long get() = workers.values.sumOf { it.outputTokens }
}

/** Where one task of the leader's plan stands, published by the coordinator while the team runs. */
enum class SwarmTaskProgress { QUEUED, RUNNING, DONE, FAILED }

/**
 * Whether a provider can really run several sessions at the same time.
 *
 * This exists so the UI can refuse to promise parallel workers for a provider that serialises
 * them. [verified] is only true when the app has evidence (a runtime that starts an independent
 * process per session); otherwise the swarm falls back to a strictly sequential run and says so.
 */
data class SwarmProviderCapability(
    val providerKind: String,
    val maxConcurrentSessions: Int,
    val verified: Boolean,
    val note: String = "",
) {
    val supportsParallel: Boolean get() = verified && maxConcurrentSessions > 1

    companion object {
        /** Conservative default for a provider the app has not verified. */
        fun unverified(providerKind: String): SwarmProviderCapability =
            SwarmProviderCapability(providerKind = providerKind, maxConcurrentSessions = 1, verified = false)
    }
}

/**
 * Static capability table for the agent runtimes shipped with the app.
 *
 * The CLI runtimes start one OS process per session and their bridges hold per-instance state,
 * so the app can genuinely run several of them at once. Provider-backed members are independent
 * HTTPS sessions, so they can run in parallel as well.
 */
object SwarmCapabilities {
    const val CLAUDE_CODE = "claude-code"
    const val DEEPSEEK_HARNESS = "deepseek-harness"
    const val ANTIGRAVITY = "antigravity"

    /** Process-per-session runtimes: real OS-level parallelism. */
    private const val PROCESS_CONCURRENCY = 4

    /**
     * Provider-backed members are independent HTTPS sessions with their own context, so several of
     * them genuinely run at the same time. Verified by [SwarmProviderExecutorParallelismTest].
     */
    private const val PROVIDER_CONCURRENCY = 4

    fun forAgentKind(stableId: String): SwarmProviderCapability = when (SwarmProviderIds.canonical(stableId)) {
        CLAUDE_CODE, DEEPSEEK_HARNESS, ANTIGRAVITY -> SwarmProviderCapability(
            providerKind = stableId,
            maxConcurrentSessions = PROCESS_CONCURRENCY,
            verified = true,
            note = "process-per-session",
        )
        else -> if (SwarmProviderIds.isProviderBacked(stableId)) {
            SwarmProviderCapability(
                providerKind = stableId,
                maxConcurrentSessions = PROVIDER_CONCURRENCY,
                verified = true,
                note = "independent-http-session",
            )
        } else {
            SwarmProviderCapability.unverified(stableId)
        }
    }

    /**
     * Effective parallelism for a team: the smallest verified ceiling across all members.
     * One provider that cannot run in parallel limits the whole team, honestly.
     */
    fun effectiveParallelism(members: List<SwarmMember>, requested: Int): Int {
        if (members.isEmpty()) return 1
        val ceiling = members
            .map { forAgentKind(it.providerKind) }
            .minOf { if (it.supportsParallel) it.maxConcurrentSessions else 1 }
        return requested.coerceIn(1, ceiling.coerceAtLeast(1))
    }
}
