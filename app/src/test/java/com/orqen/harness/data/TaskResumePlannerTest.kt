package com.orqen.harness.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The resume decision is the rule that stops a reopened project from replaying the whole task.
 * Each case below is one of the failure modes reported: a duplicate session, a duplicate build,
 * a revived cancellation, or a model call that should have been a poll.
 */
class TaskResumePlannerTest {

    private fun checkpoint(
        phase: TaskPhase = TaskPhase.AI_RUNNING,
        attempts: Int = 0,
        retryCount: Int = 0,
        nativeSessionId: String? = null,
    ) = TaskCheckpoint(
        taskId = "task-1",
        projectId = "project-1",
        chatId = "chat-1",
        providerId = "CLAUDE_CODE",
        model = "sonnet",
        nativeSessionId = nativeSessionId,
        originalPrompt = "fix the build",
        phase = phase,
        attempts = attempts,
        retryCount = retryCount,
    )

    @Test
    fun `no checkpoint resumes nothing`() {
        assertEquals(ResumeAction.NONE, TaskResumePlanner.decide(ResumeInput(checkpoint = null)).action)
    }

    @Test
    fun `a live runtime is re-attached instead of starting a second session`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(checkpoint = checkpoint(), runtimeLive = true, maxAttempts = 3),
        )

        assertEquals(ResumeAction.REATTACH_LIVE, decision.action)
        assertFalse("re-attaching must not start a runtime", decision.needsRuntime)
    }

    @Test
    fun `an answer produced while away is collected rather than regenerated`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(checkpoint = checkpoint(), runtimeFinished = true, maxAttempts = 3),
        )

        assertEquals(ResumeAction.LOAD_SAVED_RESULT, decision.action)
        assertFalse(decision.needsRuntime)
    }

    @Test
    fun `a live runtime wins over a finished outcome`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(checkpoint = checkpoint(), runtimeLive = true, runtimeFinished = true, maxAttempts = 3),
        )

        assertEquals(ResumeAction.REATTACH_LIVE, decision.action)
    }

    @Test
    fun `a cancelled task never comes back on its own`() {
        assertEquals(
            ResumeAction.CANCELLED,
            TaskResumePlanner.decide(
                ResumeInput(checkpoint = checkpoint(phase = TaskPhase.CANCELLED), maxAttempts = 3),
            ).action,
        )
        // Even when only the flag says so: a cancelled phase is not required to be persisted.
        assertEquals(
            ResumeAction.CANCELLED,
            TaskResumePlanner.decide(
                ResumeInput(checkpoint = checkpoint(), userCancelled = true, maxAttempts = 3),
            ).action,
        )
    }

    @Test
    fun `a finished task is left alone`() {
        assertEquals(
            ResumeAction.NONE,
            TaskResumePlanner.decide(
                ResumeInput(checkpoint = checkpoint(phase = TaskPhase.DONE), maxAttempts = 3),
            ).action,
        )
    }

    @Test
    fun `a pushed commit continues at CI tracking instead of running the model again`() {
        listOf(TaskPhase.GIT_PUSHED, TaskPhase.CI_RUNNING, TaskPhase.CI_SUCCEEDED).forEach { phase ->
            val decision = TaskResumePlanner.decide(
                ResumeInput(checkpoint = checkpoint(phase = phase), maxAttempts = 3),
            )
            assertEquals("phase $phase", ResumeAction.CONTINUE_CI_TRACKING, decision.action)
            assertFalse("phase $phase must not restart the model", decision.needsRuntime)
        }
    }

    @Test
    fun `a verified APK only needs the summary`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(checkpoint = checkpoint(phase = TaskPhase.APK_READY), maxAttempts = 3),
        )

        assertEquals(ResumeAction.FINALIZE, decision.action)
        assertFalse(decision.needsRuntime)
    }

    @Test
    fun `an interrupted download resumes only the download`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(checkpoint = checkpoint(phase = TaskPhase.APK_DOWNLOADING), maxAttempts = 3),
        )

        assertEquals(ResumeAction.CONTINUE_APK_DOWNLOAD, decision.action)
        assertFalse(decision.needsRuntime)
    }

    @Test
    fun `the model is asked again only when nothing downstream finished`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(checkpoint = checkpoint(phase = TaskPhase.AI_RUNNING), maxAttempts = 3),
        )

        assertEquals(ResumeAction.NEW_ATTEMPT_SAME_TASK, decision.action)
        assertEquals("task-1", decision.taskId)
        assertTrue(decision.needsRuntime)
    }

    @Test
    fun `a provider session id is preferred over a fresh attempt`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(
                checkpoint = checkpoint(nativeSessionId = "sess-9"),
                providerSupportsNativeResume = true,
                maxAttempts = 3,
            ),
        )

        assertEquals(ResumeAction.RESUME_NATIVE_SESSION, decision.action)
    }

    @Test
    fun `a provider without native resume falls back to a new attempt under the same task`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(
                checkpoint = checkpoint(nativeSessionId = "sess-9"),
                providerSupportsNativeResume = false,
                maxAttempts = 3,
            ),
        )

        assertEquals(ResumeAction.NEW_ATTEMPT_SAME_TASK, decision.action)
    }

    @Test
    fun `an exhausted attempt budget blocks instead of looping`() {
        val decision = TaskResumePlanner.decide(
            ResumeInput(checkpoint = checkpoint(attempts = 3), maxAttempts = 3),
        )

        assertEquals(ResumeAction.BLOCKED, decision.action)
        assertTrue(decision.reason.contains("3"))
    }

    @Test
    fun `recovery is decided the same way at one minute and at one hour`() {
        // The elapsed wall-clock time is not an input: a task interrupted for an hour resumes
        // exactly like one interrupted a minute ago. Only its saved phase matters.
        val minutes = listOf(1, 5, 15, 30, 60)
        val actions = minutes.map {
            TaskResumePlanner.decide(
                ResumeInput(checkpoint = checkpoint(phase = TaskPhase.AI_RUNNING), maxAttempts = 3),
            ).action
        }

        assertEquals(1, actions.distinct().size)
        assertEquals(ResumeAction.NEW_ATTEMPT_SAME_TASK, actions.first())
    }

    @Test
    fun `only the model paths need a runtime`() {
        assertTrue(TaskResumePlanner.startsRuntime(ResumeAction.NEW_ATTEMPT_SAME_TASK))
        assertTrue(TaskResumePlanner.startsRuntime(ResumeAction.RESUME_NATIVE_SESSION))
        listOf(
            ResumeAction.NONE,
            ResumeAction.REATTACH_LIVE,
            ResumeAction.LOAD_SAVED_RESULT,
            ResumeAction.CONTINUE_CI_TRACKING,
            ResumeAction.CONTINUE_APK_DOWNLOAD,
            ResumeAction.FINALIZE,
            ResumeAction.CANCELLED,
            ResumeAction.BLOCKED,
        ).forEach { assertFalse("$it must not start a runtime", TaskResumePlanner.startsRuntime(it)) }
    }
}

/**
 * The text the resumed model receives. It must say the task is a continuation, list what already
 * happened, and repeat the original request without inviting a restart.
 */
class ResumeContextTest {

    private val checkpoint = TaskCheckpoint(
        taskId = "task-7",
        projectId = "project-1",
        chatId = "chat-1",
        providerId = "DSH",
        model = "deepseek",
        originalPrompt = "add a logout button",
        phase = TaskPhase.AI_RUNNING,
        completedSteps = listOf("read MainActivity.kt", "added LogoutButton"),
        remainingSteps = listOf("run the unit tests"),
        pendingToolCalls = listOf("gradle testOnlineDebugUnitTest"),
        modifiedFiles = listOf("app/src/main/MainActivity.kt"),
        partialAssistantResponse = "I added the button and",
        gitBranch = "feature/logout",
    )

    @Test
    fun `the block states that this is a continuation, not a new instruction`() {
        val text = ResumeContext.build(checkpoint)

        assertTrue(text.contains("continuing a task that was interrupted"))
        assertTrue(text.contains("NOT a new instruction"))
    }

    @Test
    fun `completed work is called out as authoritative`() {
        val text = ResumeContext.build(checkpoint)

        assertTrue(text.contains("Already completed"))
        assertTrue(text.contains("added LogoutButton"))
        assertTrue(text.contains("do not repeat"))
    }

    @Test
    fun `unverified side effects are listed for inspection`() {
        val text = ResumeContext.build(checkpoint)

        assertTrue(text.contains("outcome unknown"))
        assertTrue(text.contains("gradle testOnlineDebugUnitTest"))
    }

    @Test
    fun `remaining work and changed files are carried over`() {
        val text = ResumeContext.build(checkpoint)

        assertTrue(text.contains("Still to do"))
        assertTrue(text.contains("run the unit tests"))
        assertTrue(text.contains("app/src/main/MainActivity.kt"))
    }

    @Test
    fun `the partial answer is handed back so the reply is not restarted`() {
        val text = ResumeContext.build(checkpoint)

        assertTrue(text.contains("I added the button and"))
        assertTrue(text.contains("do not restate it"))
    }

    @Test
    fun `the git state at interruption is reported`() {
        val text = ResumeContext.build(checkpoint)

        assertTrue(text.contains("feature/logout"))
    }

    @Test
    fun `the context asks for verification before acting again`() {
        val text = ResumeContext.build(checkpoint)

        assertTrue(text.contains("inspect the workspace"))
    }

    @Test
    fun `an empty checkpoint still produces a usable continuation block`() {
        val text = ResumeContext.build(
            TaskCheckpoint(
                taskId = "task-8",
                projectId = "project-1",
                chatId = "chat-1",
                providerId = "DSH",
                model = "deepseek",
                originalPrompt = "do the thing",
            ),
        )

        assertTrue(text.contains("task-8"))
        assertTrue(text.contains("NOT a new instruction"))
    }
}
