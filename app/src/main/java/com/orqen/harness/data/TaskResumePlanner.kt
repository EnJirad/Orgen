package com.orqen.harness.data

/**
 * What the app must do when it notices a task whose process is gone.
 *
 * The point of the enum is that "run the model again" is only one of the outcomes — and the last
 * one to be considered. A task that already pushed its commit, or that is waiting for a GitHub
 * Actions run, resumes at that step instead of re-running the instruction.
 */
enum class ResumeAction {
    /** Nothing to do: no checkpoint, or the task is already terminal. */
    NONE,

    /** The runtime in this process is still working; re-attach to it and do not start anything. */
    REATTACH_LIVE,

    /** The runtime finished while the screen was gone; commit the answer it left behind. */
    LOAD_SAVED_RESULT,

    /** Continue tracking the GitHub Actions run the task already started. */
    CONTINUE_CI_TRACKING,

    /** The build succeeded; only the APK download is outstanding. */
    CONTINUE_APK_DOWNLOAD,

    /** APK is verified on disk; only the summary and notification remain. */
    FINALIZE,

    /** Resume the provider's own session so the conversation continues rather than restarts. */
    RESUME_NATIVE_SESSION,

    /** Start a fresh runtime attempt under the *same* task id, with resume context. */
    NEW_ATTEMPT_SAME_TASK,

    /** The user cancelled it, so it must never come back on its own. */
    CANCELLED,

    /** Nothing safe is left to try; report the reason instead of looping. */
    BLOCKED,
}

/**
 * Everything the planner is allowed to look at.
 *
 * Kept as plain data so the decision is testable without a runtime, a network or a database.
 */
data class ResumeInput(
    val checkpoint: TaskCheckpoint?,
    /** The in-process runtime still holds a live session for this task's project. */
    val runtimeLive: Boolean = false,
    /** The runtime finished while nothing was listening and left an outcome to collect. */
    val runtimeFinished: Boolean = false,
    /** The provider can resume its own conversation by id (Claude Code / DSH / Antigravity). */
    val providerSupportsNativeResume: Boolean = false,
    /** The user pressed stop; the task is cancelled, not interrupted. */
    val userCancelled: Boolean = false,
    val maxAttempts: Int = 3,
)

/** The planner's verdict, with the reason rendered for logs and the UI. */
data class ResumeDecision(
    val action: ResumeAction,
    val taskId: String? = null,
    val reason: String = "",
) {
    /** True when the decision requires opening a runtime session (and therefore resume context). */
    val needsRuntime: Boolean
        get() = action == ResumeAction.RESUME_NATIVE_SESSION || action == ResumeAction.NEW_ATTEMPT_SAME_TASK
}

/**
 * Decides how to recover an interrupted task.
 *
 * The order is deliberate and matches what the app can prove:
 *
 * 1. A live runtime always wins — starting a second session next to it is the duplicate work
 *    this whole area exists to prevent.
 * 2. A finished runtime means the work is done; the answer is collected, not re-generated.
 * 3. A cancelled task stays cancelled.
 * 4. A task past the model stage resumes at the stage it reached: CI tracking, APK download or
 *    final summary. None of those need the model.
 * 5. Only then is the model involved again, preferring the provider's native session resume and
 *    falling back to a new attempt under the same task id.
 */
object TaskResumePlanner {

    fun decide(input: ResumeInput): ResumeDecision {
        val checkpoint = input.checkpoint
        if (checkpoint == null) return ResumeDecision(ResumeAction.NONE, reason = "no checkpoint")

        if (input.userCancelled || checkpoint.phase == TaskPhase.CANCELLED) {
            return ResumeDecision(ResumeAction.CANCELLED, checkpoint.taskId, "the task was cancelled")
        }
        if (checkpoint.phase.terminal) {
            return ResumeDecision(ResumeAction.NONE, checkpoint.taskId, "the task already finished")
        }
        if (input.runtimeLive) {
            return ResumeDecision(ResumeAction.REATTACH_LIVE, checkpoint.taskId, "the runtime is still running")
        }
        if (input.runtimeFinished) {
            return ResumeDecision(ResumeAction.LOAD_SAVED_RESULT, checkpoint.taskId, "the runtime finished while the screen was gone")
        }

        // Past the model: pick up the pipeline where it stopped instead of asking the model again.
        if (checkpoint.phase == TaskPhase.APK_READY) {
            return ResumeDecision(ResumeAction.FINALIZE, checkpoint.taskId, "the APK is already verified")
        }
        if (checkpoint.phase == TaskPhase.APK_DOWNLOADING) {
            return ResumeDecision(ResumeAction.CONTINUE_APK_DOWNLOAD, checkpoint.taskId, "only the APK download is outstanding")
        }
        if (checkpoint.phase == TaskPhase.GIT_PUSHED ||
            checkpoint.phase == TaskPhase.CI_RUNNING ||
            checkpoint.phase == TaskPhase.CI_SUCCEEDED
        ) {
            return ResumeDecision(ResumeAction.CONTINUE_CI_TRACKING, checkpoint.taskId, "the commit is already pushed")
        }

        // The model still owes work. Respect the attempt budget so an unrecoverable task stops
        // instead of looping for every restart.
        if (checkpoint.attempts >= input.maxAttempts) {
            return ResumeDecision(
                ResumeAction.BLOCKED,
                checkpoint.taskId,
                "gave up after ${checkpoint.attempts} attempts without finishing",
            )
        }
        if (input.providerSupportsNativeResume && !checkpoint.nativeSessionId.isNullOrBlank()) {
            return ResumeDecision(
                ResumeAction.RESUME_NATIVE_SESSION,
                checkpoint.taskId,
                "resuming the provider session",
            )
        }
        return ResumeDecision(
            ResumeAction.NEW_ATTEMPT_SAME_TASK,
            checkpoint.taskId,
            "starting a new attempt under the same task",
        )
    }

    /** True when the runtime must be started (as opposed to re-attached or merely polled). */
    fun startsRuntime(action: ResumeAction): Boolean =
        action == ResumeAction.RESUME_NATIVE_SESSION || action == ResumeAction.NEW_ATTEMPT_SAME_TASK
}

/**
 * Builds the block that tells a resumed agent it is continuing, not starting.
 *
 * Two things matter: the agent must not repeat completed steps, and it must verify anything whose
 * outcome was never observed before acting on it again. The block is plain text appended to the
 * original request, so the original instruction still reaches the model unchanged.
 */
object ResumeContext {

    fun build(checkpoint: TaskCheckpoint): String {
        val completed = checkpoint.completedSteps
        val remaining = checkpoint.remainingSteps
        val uncertain = checkpoint.pendingToolCalls
        return buildString {
            appendLine("## You are continuing a task that was interrupted")
            appendLine("This is NOT a new instruction. The original request is repeated below only so you have it in full.")
            appendLine("Recovered task id: ${checkpoint.taskId}")
            appendLine("Resume phase: ${checkpoint.phase.id}")
            if (checkpoint.gitBranch != null || checkpoint.commitSha != null) {
                appendLine(
                    "Git state at interruption: branch=${checkpoint.gitBranch ?: "unknown"}, " +
                        "commit=${checkpoint.commitSha ?: "not pushed"}",
                )
            }
            if (completed.isNotEmpty()) {
                appendLine()
                appendLine("Already completed (do not repeat these):")
                completed.takeLast(MAX_STEPS).forEach { appendLine("- $it") }
            }
            if (uncertain.isNotEmpty()) {
                appendLine()
                appendLine("Started but outcome unknown (check the real state before repeating):")
                uncertain.takeLast(MAX_STEPS).forEach { appendLine("- $it") }
            }
            if (checkpoint.modifiedFiles.isNotEmpty()) {
                appendLine()
                appendLine("Files changed before the interruption:")
                checkpoint.modifiedFiles.takeLast(MAX_STEPS).forEach { appendLine("- $it") }
            }
            if (remaining.isNotEmpty()) {
                appendLine()
                appendLine("Still to do:")
                remaining.takeLast(MAX_STEPS).forEach { appendLine("- $it") }
            }
            if (checkpoint.partialAssistantResponse.isNotBlank()) {
                appendLine()
                appendLine("Your own answer so far (continue it, do not restate it):")
                appendLine(checkpoint.partialAssistantResponse.takeLast(MAX_PARTIAL_CHARS))
            }
            appendLine()
            appendLine("Before acting: inspect the workspace, git status and tool results to confirm what really happened.")
            appendLine("Then continue only with the work that is still outstanding.")
        }
    }

    private const val MAX_STEPS = 30
    private const val MAX_PARTIAL_CHARS = 2_000
}
