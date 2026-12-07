package com.orqen.harness.cloud

/**
 * Decides which GitHub Actions run a project's Build Manager should follow.
 *
 * The old behaviour took "the first run that is in progress" and "the first run
 * that succeeded" from a branch-wide listing, so an unrelated run — an older
 * commit, a different branch push, a re-run of a previous commit — could
 * overwrite the status of the commit Orqen actually pushed. The card then either
 * tracked the wrong commit or claimed success for a build that never happened.
 *
 * This selector is pure and order-independent: the caller's list may arrive in any
 * order, and the choice only depends on the commit being tracked.
 */
object WorkflowRunSelector {

    /** GitHub SHAs are compared case-insensitively and may be abbreviated. */
    private const val MINIMUM_SHA_LENGTH = 7

    data class Selection(
        /**
         * True when the chosen run belongs to the tracked commit. When false the
         * commit had no runs yet and the caller is looking at branch-level state.
         */
        val matchedCommit: Boolean,
        /** A run for the tracked commit that has not finished yet. */
        val inFlight: GitHubWorkflowRun?,
        /** The newest finished run for the tracked commit. */
        val finished: GitHubWorkflowRun?,
        val newest: GitHubWorkflowRun?,
    ) {
        val isEmpty: Boolean get() = newest == null

        /** The run that currently decides this commit's outcome. */
        val decisive: GitHubWorkflowRun? get() = inFlight ?: finished

        /** True only when the decisive run finished successfully. */
        val decisiveSucceeded: Boolean get() = inFlight == null && finished?.succeeded == true

        /** True when the decisive run finished without success. */
        val decisiveFailed: Boolean get() = inFlight == null && finished != null && !finished.succeeded
    }

    fun select(
        runs: List<GitHubWorkflowRun>,
        preferredSha: String?,
        recordedRunId: Long? = null,
    ): Selection {
        if (runs.isEmpty()) return Selection(false, null, null, null)

        val matching = runs.filter { matchesCommit(it.headSha, preferredSha) }
        val matchedCommit = matching.isNotEmpty()
        // Prefer runs for the commit we pushed. Only fall back to the branch listing
        // when that commit has no runs yet, otherwise an older commit's success would
        // be reported as this commit's result.
        val scope = if (matchedCommit) matching else runs

        val finished = scope.filter { it.completed }.maxByOrNull { rank(it) }
        val inFlight = scope
            .filter { it.waitingToStart }
            // Keep following the run we already know about instead of jumping to a
            // newer, unrelated one that happens to be queued on the same branch.
            .maxByOrNull { if (recordedRunId != null && it.id == recordedRunId) Long.MAX_VALUE else rank(it) }

        return Selection(
            matchedCommit = matchedCommit,
            inFlight = inFlight,
            finished = if (inFlight == null) finished else null,
            newest = scope.maxByOrNull { rank(it) },
        )
    }

    /** Compares by run id first, then by re-run attempt, so a re-run outranks its original. */
    private fun rank(run: GitHubWorkflowRun): Long =
        if (run.id > Long.MAX_VALUE / 1000) run.id else run.id * 1000 + run.runAttempt.coerceIn(0, 999)

    fun matchesCommit(headSha: String?, preferredSha: String?): Boolean {
        val wanted = preferredSha?.trim()?.lowercase()?.takeIf { it.length >= MINIMUM_SHA_LENGTH } ?: return false
        val actual = headSha?.trim()?.lowercase()?.takeIf(String::isNotBlank) ?: return false
        if (actual.length < MINIMUM_SHA_LENGTH) return false
        // GitHub may report a full SHA while the caller stored an abbreviation.
        return actual == wanted || actual.startsWith(wanted) || wanted.startsWith(actual)
    }
}
