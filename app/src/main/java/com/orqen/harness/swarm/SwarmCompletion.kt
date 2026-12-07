package com.orqen.harness.swarm

/**
 * How a swarm run really ended.
 *
 * "One worker finished" is not "the team finished". A run is only [COMPLETED] when every
 * required task finished *and* the work was integrated — the integrator's merge, the git push and
 * the CI build are all part of the result, not an afterthought.
 */
enum class SwarmRunVerdict {
    /** Every required task finished and the integration steps succeeded. */
    COMPLETED,

    /** Real work was produced, but at least one integration step or task did not finish. */
    PARTIAL_SUCCESS,

    /** Nothing usable was produced. */
    FAILED,

    /** The user stopped the run. */
    CANCELLED,
    ;

    val isSuccess: Boolean get() = this == COMPLETED
}

/**
 * The evidence a coordinator must collect before it may call a coding run complete.
 *
 * Every field defaults to `false`, so forgetting to set one produces a conservative
 * [SwarmRunVerdict.PARTIAL_SUCCESS] rather than a false success.
 */
data class SwarmCompletionEvidence(
    val requiredTasksCompleted: Boolean = false,
    val codeIntegrated: Boolean = false,
    val conflictsResolved: Boolean = false,
    val testsPassed: Boolean = false,
    val gitPushed: Boolean = false,
    val githubActionsBuildPassed: Boolean = false,
    val apkArtifactAvailable: Boolean = false,
    /** True when the team actually changed files, as opposed to only writing prose. */
    val producedCodeChanges: Boolean = false,
) {
    /** Integration only matters for a run that was supposed to change the repository. */
    fun requiredGaps(coding: Boolean): List<String> = buildList {
        if (!requiredTasksCompleted) add("required tasks did not all complete")
        if (!conflictsResolved) add("merge conflicts were not resolved")
        if (!codeIntegrated) add("the work was not integrated")
        if (coding) {
            if (!producedCodeChanges) add("no files were changed")
            if (!testsPassed) add("tests did not pass")
            if (!gitPushed) add("the result was not pushed")
            if (!githubActionsBuildPassed) add("the GitHub Actions build did not pass")
            if (!apkArtifactAvailable) add("no APK artifact was produced")
        }
    }
}

/** Decides the verdict and the user-facing explanation, once, in one place. */
object SwarmCompletionPolicy {

    /**
     * Collapses the evidence into a verdict.
     *
     * [hasAnySuccess] is what separates "nothing failed but nothing ran" from real progress, and
     * [cancelled] always wins: a run the user stopped is never reported as a failure.
     */
    fun verdict(
        evidence: SwarmCompletionEvidence,
        hasAnySuccess: Boolean,
        cancelled: Boolean = false,
        coding: Boolean = true,
    ): SwarmRunVerdict {
        if (cancelled) return SwarmRunVerdict.CANCELLED
        if (!hasAnySuccess) return SwarmRunVerdict.FAILED
        return if (evidence.requiredGaps(coding).isEmpty()) {
            SwarmRunVerdict.COMPLETED
        } else {
            SwarmRunVerdict.PARTIAL_SUCCESS
        }
    }

    /**
     * Evidence derived from a finished schedule.
     *
     * This is the honest fallback for a team that only produced text: it will never claim
     * `producedCodeChanges`, so a chat-only run can reach PARTIAL_SUCCESS at best.
     */
    fun fromSchedule(
        schedule: SwarmScheduleResult,
        graph: SwarmTaskGraph,
        producedCodeChanges: Boolean,
    ): SwarmCompletionEvidence {
        val required = graph.tasks.map { it.id }.toSet()
        val succeeded = schedule.succeeded.map { it.taskId }.toSet()
        return SwarmCompletionEvidence(
            requiredTasksCompleted = required.isNotEmpty() && succeeded.containsAll(required),
            producedCodeChanges = producedCodeChanges,
            // Nothing below is proven by a schedule alone; the integrator must set it.
            codeIntegrated = false,
            conflictsResolved = schedule.outcomes.none { it.status == SwarmTaskStatus.BLOCKED && it.error == "conflict" },
            testsPassed = false,
            gitPushed = false,
            githubActionsBuildPassed = false,
            apkArtifactAvailable = false,
        )
    }

    /** One-line status for the activity card, never claiming more than the evidence supports. */
    fun label(verdict: SwarmRunVerdict): String = when (verdict) {
        SwarmRunVerdict.COMPLETED -> "completed"
        SwarmRunVerdict.PARTIAL_SUCCESS -> "completed-with-gaps"
        SwarmRunVerdict.FAILED -> "failed"
        SwarmRunVerdict.CANCELLED -> "cancelled"
    }
}

/**
 * What the lead should do about one failed worker.
 *
 * The swarm must not restart the whole team because one worker lost its connection, and it must
 * not let a worker spin for ever. This decides between retry, reassign and report.
 */
enum class SwarmWorkerAction { RETRY, REASSIGN, REPORT_BLOCKER, ABANDON }

/** Recoverability of a worker failure, classified from its message. */
enum class SwarmWorkerFailureKind {
    TRANSIENT,
    RATE_LIMIT,
    AUTHENTICATION,
    TIMEOUT,
    CANCELLED,
    PERMANENT,
    UNKNOWN,
    ;

    val worthRetrying: Boolean
        get() = this == TRANSIENT || this == RATE_LIMIT || this == TIMEOUT || this == UNKNOWN
}

/** The plan for a single failed worker. */
data class SwarmWorkerRecoveryPlan(
    val action: SwarmWorkerAction,
    val failureKind: SwarmWorkerFailureKind,
    /** Delay before the retry; the first transient retry is immediate. */
    val retryDelayMillis: Long = 0L,
    val reason: String = "",
)

object SwarmWorkerRecovery {

    /** First retry is immediate, then the same ladder the agent runtime uses. */
    private val schedule = longArrayOf(0L, 1_000L, 2_000L, 4_000L, 8_000L)

    fun classify(error: String?): SwarmWorkerFailureKind {
        val text = error.orEmpty().lowercase()
        if (text.isBlank()) return SwarmWorkerFailureKind.UNKNOWN
        return when {
            "429" in text || "rate limit" in text || "too many requests" in text -> SwarmWorkerFailureKind.RATE_LIMIT
            "401" in text || "403" in text || "unauthorized" in text || "invalid api key" in text ||
                "authentication" in text || "permission" in text -> SwarmWorkerFailureKind.AUTHENTICATION
            "timeout" in text || "timed out" in text || "deadline" in text -> SwarmWorkerFailureKind.TIMEOUT
            "cancel" in text || "aborted" in text -> SwarmWorkerFailureKind.CANCELLED
            "connection" in text || "network" in text || "socket" in text || "reset" in text ||
                "unavailable" in text || "502" in text || "503" in text || "504" in text ||
                "overloaded" in text -> SwarmWorkerFailureKind.TRANSIENT
            "invalid" in text || "not supported" in text || "400" in text || "404" in text ->
                SwarmWorkerFailureKind.PERMANENT
            else -> SwarmWorkerFailureKind.UNKNOWN
        }
    }

    /**
     * Decides what to do with a failed worker.
     *
     * [attempt] is 1-based. A worker that keeps failing is reassigned to another member rather
     * than retried for ever, and once [maxAttempts] is exhausted the lead is told to report a
     * blocker instead of pretending the task is still running.
     */
    fun decide(
        outcome: SwarmTaskOutcome,
        attempt: Int,
        maxAttempts: Int = 3,
        hasAlternativeMember: Boolean = true,
        retryAfterMillis: Long? = null,
    ): SwarmWorkerRecoveryPlan {
        val kind = classify(outcome.error)
        if (outcome.status == SwarmTaskStatus.CANCELLED) {
            return SwarmWorkerRecoveryPlan(SwarmWorkerAction.ABANDON, kind, reason = "cancelled")
        }
        if (!kind.worthRetrying) {
            return SwarmWorkerRecoveryPlan(
                action = SwarmWorkerAction.REPORT_BLOCKER,
                failureKind = kind,
                reason = when (kind) {
                    SwarmWorkerFailureKind.AUTHENTICATION -> "the provider rejected the credentials"
                    SwarmWorkerFailureKind.PERMANENT -> "the request cannot succeed as written"
                    else -> outcome.error ?: "the worker failed"
                },
            )
        }
        if (attempt <= 0) {
            return SwarmWorkerRecoveryPlan(SwarmWorkerAction.RETRY, kind, retryDelayMillis = 0L, reason = "first attempt")
        }
        if (attempt < maxAttempts) {
            // An explicit Retry-After from the provider always wins over the local ladder.
            val delay = retryAfterMillis?.coerceAtLeast(0L)
                ?: schedule.getOrElse(attempt) { schedule.last() }
            return SwarmWorkerRecoveryPlan(
                action = SwarmWorkerAction.RETRY,
                failureKind = kind,
                retryDelayMillis = delay,
                reason = "retrying the same worker",
            )
        }
        return if (hasAlternativeMember) {
            SwarmWorkerRecoveryPlan(
                action = SwarmWorkerAction.REASSIGN,
                failureKind = kind,
                reason = "the worker kept failing, so the task moves to another agent",
            )
        } else {
            SwarmWorkerRecoveryPlan(
                action = SwarmWorkerAction.REPORT_BLOCKER,
                failureKind = kind,
                reason = "no other agent can take this task",
            )
        }
    }
}
