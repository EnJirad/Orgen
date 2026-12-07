package com.orqen.harness.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression cover for the Build Manager tracking the wrong commit.
 *
 * Before the selector existed, the engine took "the first in-progress run" and
 * "the first successful run" from a branch-wide listing, so a run for another
 * commit could hijack the status of the commit Orqen actually pushed.
 */
class WorkflowRunSelectorTest {

    private val pushedSha = "9a0af09a1b2c3d4e5f60718293a4b5c6d7e8f901"
    private val olderSha = "cd01107000000000000000000000000000000000"

    private fun run(
        id: Long,
        sha: String = pushedSha,
        status: String = "completed",
        conclusion: String? = "success",
        attempt: Int = 1,
        number: Int = id.toInt(),
    ) = GitHubWorkflowRun(
        id = id,
        workflowId = 77L,
        runNumber = number,
        headSha = sha,
        status = status,
        conclusion = conclusion,
        htmlUrl = "https://github.com/demo/app/actions/runs/$id",
        runAttempt = attempt,
    )

    @Test
    fun `a run for another commit never decides this commit`() {
        val runs = listOf(
            run(id = 500, status = "in_progress", conclusion = null, sha = olderSha),
            run(id = 490, sha = olderSha, conclusion = "success"),
            run(id = 480, sha = pushedSha, conclusion = "failure"),
        )

        val selection = WorkflowRunSelector.select(runs, pushedSha)

        assertTrue(selection.matchedCommit)
        // The older commit's in-flight run must not be adopted.
        assertNull(selection.inFlight)
        assertEquals(480L, selection.decisive?.id)
        assertTrue(selection.decisiveFailed)
        assertFalse(selection.decisiveSucceeded)
    }

    @Test
    fun `an older commit success is not reported as this commit's success`() {
        val runs = listOf(
            run(id = 600, sha = olderSha, conclusion = "success"),
            run(id = 590, sha = pushedSha, conclusion = "failure"),
        )

        val selection = WorkflowRunSelector.select(runs, pushedSha)

        assertTrue(selection.matchedCommit)
        assertEquals(590L, selection.decisive?.id)
        assertFalse("A different commit's success must never surface here", selection.decisiveSucceeded)
        assertTrue(selection.decisiveFailed)
    }

    @Test
    fun `the in-flight run of the tracked commit is followed`() {
        val runs = listOf(
            run(id = 700, status = "queued", conclusion = null),
            run(id = 650, conclusion = "success"),
        )

        val selection = WorkflowRunSelector.select(runs, pushedSha)

        assertEquals(700L, selection.inFlight?.id)
        assertEquals(700L, selection.decisive?.id)
        assertFalse(selection.decisiveSucceeded)
    }

    @Test
    fun `a recorded run id is kept even when a newer run appears`() {
        val runs = listOf(
            run(id = 900, status = "in_progress", conclusion = null),
            run(id = 800, status = "in_progress", conclusion = null),
        )

        val selection = WorkflowRunSelector.select(runs, pushedSha, recordedRunId = 800L)

        assertEquals(800L, selection.inFlight?.id)
    }

    @Test
    fun `re-run attempts outrank the original attempt`() {
        val runs = listOf(
            run(id = 1_000, conclusion = "failure", attempt = 1),
            run(id = 1_000, conclusion = "success", attempt = 2),
        )

        val selection = WorkflowRunSelector.select(runs, pushedSha)

        assertEquals(1_000L, selection.decisive?.id)
        assertEquals(2, selection.decisive?.runAttempt)
        assertTrue(selection.decisiveSucceeded)
    }

    @Test
    fun `a commit without runs falls back to the branch listing`() {
        val runs = listOf(run(id = 1_100, sha = olderSha, conclusion = "success"))

        val selection = WorkflowRunSelector.select(runs, pushedSha)

        assertFalse("No run exists for this commit yet", selection.matchedCommit)
        assertEquals(1_100L, selection.decisive?.id)
        assertTrue(selection.decisiveSucceeded)
    }

    @Test
    fun `abbreviated and full shas are treated as the same commit`() {
        assertTrue(WorkflowRunSelector.matchesCommit(pushedSha, pushedSha.take(7)))
        assertTrue(WorkflowRunSelector.matchesCommit(pushedSha.take(7), pushedSha))
        assertTrue(WorkflowRunSelector.matchesCommit(pushedSha.uppercase(), pushedSha.take(8)))
        assertFalse(WorkflowRunSelector.matchesCommit(olderSha, pushedSha))
        assertFalse("Too short to be a real sha", WorkflowRunSelector.matchesCommit("9a0", "9a0"))
        assertFalse(WorkflowRunSelector.matchesCommit(pushedSha, null))
        assertFalse(WorkflowRunSelector.matchesCommit(null, pushedSha))
    }

    @Test
    fun `selection is independent of the order github returns runs in`() {
        val runs = listOf(
            run(id = 480, sha = pushedSha, conclusion = "failure"),
            run(id = 500, status = "in_progress", conclusion = null, sha = olderSha),
            run(id = 490, sha = olderSha, conclusion = "success"),
        )

        val forward = WorkflowRunSelector.select(runs, pushedSha)
        val reversed = WorkflowRunSelector.select(runs.reversed(), pushedSha)

        assertEquals(forward.decisive?.id, reversed.decisive?.id)
        assertEquals(forward.matchedCommit, reversed.matchedCommit)
        assertEquals(forward.inFlight?.id, reversed.inFlight?.id)
    }

    @Test
    fun `an empty listing selects nothing`() {
        val selection = WorkflowRunSelector.select(emptyList(), pushedSha)

        assertTrue(selection.isEmpty)
        assertNull(selection.decisive)
        assertFalse(selection.matchedCommit)
    }

    @Test
    fun `a cancelled run is a failure but is not an actionable one`() {
        val cancelled = run(id = 1_200, conclusion = "cancelled")
        val failed = run(id = 1_201, conclusion = "failure")

        assertFalse(cancelled.failureIsActionable)
        assertTrue(failed.failureIsActionable)
        assertEquals("cancelled", cancelled.conclusionLabel)

        val selection = WorkflowRunSelector.select(listOf(cancelled), pushedSha)
        assertTrue(selection.decisiveFailed)
    }
}
