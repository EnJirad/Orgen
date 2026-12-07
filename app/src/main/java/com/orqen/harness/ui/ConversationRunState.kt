package com.orqen.harness.ui

import com.orqen.harness.model.RunPhase

/**
 * Rules for the run state that belongs to one conversation rather than to the view model.
 *
 * The view model is scoped to the screen and survives every project and chat the user opens, but
 * the live answer, the work rows, the session id and the run flags are single fields. A run that
 * was stopped, failed, blocked or recovered left its text in them, and the next conversation then
 * rendered that text as its own: a brand-new project appeared to already contain an old
 * conversation. Everything that swaps the conversation therefore has to drop those fields, and
 * every incoming delta has to prove it belongs to the conversation on screen.
 *
 * Kept as a pure object so the rules can be tested without an Android runtime.
 */
internal object ConversationRunState {

    /**
     * The state with every per-conversation run field cleared.
     *
     * Only view state is touched. A run that is still alive keeps going in the host, which holds
     * its own copy of the answer and the project it belongs to, so re-opening that project
     * restores it — nothing is lost by dropping the on-screen copy here.
     */
    fun cleared(current: AppUiState): AppUiState = current.copy(
        isRunning = false,
        activeSessionId = null,
        liveAnswer = "",
        liveAnswerId = "",
        liveProcess = emptyList(),
        liveThinking = false,
        activeThinkingBlockId = null,
        lastFinishedThinkingBlockId = null,
        workSegmentStartedAtMillis = null,
        statusRowTitle = "",
        recovery = null,
        runPhase = RunPhase.PREPARING_RUNTIME,
        pendingApproval = null,
        taskStartedAtMillis = null,
        taskFinishedAtMillis = null,
        queuedFollowUps = emptyList(),
    )

    /**
     * True when [sessionId] may write into the answer that is on screen.
     *
     * A run keeps streaming after the user leaves its project and opens another one, so a delta
     * from a session the screen no longer owns has to be dropped before it is buffered. Otherwise
     * its text is flushed into whichever conversation is open when the buffer is drained — which
     * is how the first tokens of a new task could arrive carrying another project's words.
     */
    fun acceptsDelta(current: AppUiState, sessionId: String): Boolean {
        if (!current.isRunning) return false
        val active = current.activeSessionId
        return active == null || active == sessionId
    }
}
