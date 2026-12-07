package com.orqen.harness.ui

import com.orqen.harness.model.ActivityItem
import com.orqen.harness.model.RunPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the leak that made a new project (or quick project, or a new chat) show
 * text from a project the user had already left.
 *
 * Cause: the live answer, the work rows and the run flags live in one view model that is shared
 * by every conversation. A stopped, failed or blocked run left its partial answer in those
 * fields, and nothing cleared them when the conversation changed — so the next project rendered
 * the previous project's words as its own. A run still streaming in the background had the same
 * effect, because its deltas were buffered without checking which session owned the screen.
 */
class ConversationRunStateTest {

    /** A conversation with a run mid-answer, which is the state that used to leak. */
    private fun busyConversation() = AppUiState(
        isRunning = true,
        activeSessionId = "session-a",
        liveAnswer = "Here is the fix for project A…",
        liveAnswerId = "answer-a",
        liveProcess = listOf(ActivityItem("Running Bash", "./gradlew build", false)),
        liveThinking = true,
        activeThinkingBlockId = 7L,
        lastFinishedThinkingBlockId = 6L,
        workSegmentStartedAtMillis = 1_000L,
        statusRowTitle = "Calling a tool",
        runPhase = RunPhase.STREAMING,
        taskStartedAtMillis = 500L,
        taskFinishedAtMillis = 900L,
        queuedFollowUps = emptyList(),
    )

    @Test
    fun `the answer of the previous project is dropped`() {
        val cleared = ConversationRunState.cleared(busyConversation())

        assertEquals("", cleared.liveAnswer)
        assertEquals("", cleared.liveAnswerId)
    }

    @Test
    fun `no work row or thinking block survives into the next conversation`() {
        val cleared = ConversationRunState.cleared(busyConversation())

        assertTrue(cleared.liveProcess.isEmpty())
        assertFalse(cleared.liveThinking)
        assertNull(cleared.activeThinkingBlockId)
        assertNull(cleared.lastFinishedThinkingBlockId)
        assertNull(cleared.workSegmentStartedAtMillis)
        assertEquals("", cleared.statusRowTitle)
    }

    @Test
    fun `the session and run flags no longer belong to the new conversation`() {
        val cleared = ConversationRunState.cleared(busyConversation())

        assertFalse(cleared.isRunning)
        assertNull(cleared.activeSessionId)
        assertNull(cleared.recovery)
        assertEquals(RunPhase.PREPARING_RUNTIME, cleared.runPhase)
        assertNull(cleared.pendingApproval)
    }

    @Test
    fun `timings start over instead of showing the length of the last task`() {
        val cleared = ConversationRunState.cleared(busyConversation())

        assertNull(cleared.taskStartedAtMillis)
        assertNull(cleared.taskFinishedAtMillis)
    }

    @Test
    fun `clearing keeps the conversation itself`() {
        val current = busyConversation().copy(activeChatId = "chat-b", messages = emptyList())
        val cleared = ConversationRunState.cleared(current)

        assertEquals("chat-b", cleared.activeChatId)
        assertEquals(current.messages, cleared.messages)
    }

    @Test
    fun `the answer of a running session may still grow`() {
        assertTrue(ConversationRunState.acceptsDelta(busyConversation(), "session-a"))
    }

    @Test
    fun `a delta from a session the screen no longer owns is dropped`() {
        // The previous project's run keeps streaming after its project was left behind.
        assertFalse(ConversationRunState.acceptsDelta(busyConversation(), "session-old"))
    }

    @Test
    fun `nothing may arrive once the run on screen has stopped`() {
        val stopped = busyConversation().copy(isRunning = false)

        assertFalse(ConversationRunState.acceptsDelta(stopped, "session-a"))
    }

    @Test
    fun `the first delta of a fresh run is accepted before the session is known`() {
        // Between sending the prompt and the bridge reporting the session id there is no owner
        // yet; dropping those deltas would swallow the start of every answer.
        val starting = AppUiState(isRunning = true, activeSessionId = null)

        assertTrue(ConversationRunState.acceptsDelta(starting, "session-new"))
    }

    @Test
    fun `a cleared conversation accepts the delta of the next run`() {
        val cleared = ConversationRunState.cleared(busyConversation())
        val next = cleared.copy(isRunning = true, activeSessionId = "session-b")

        assertTrue(ConversationRunState.acceptsDelta(next, "session-b"))
        assertFalse(ConversationRunState.acceptsDelta(next, "session-a"))
    }
}
