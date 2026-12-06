package com.orqen.harness.runtime

import com.orqen.harness.model.RecoveryStage
import com.orqen.harness.model.RunPhase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for the run-stage recorder.
 *
 * The user-visible bug was a spinner claiming the agent was "thinking" when in truth the request
 * had not reached a provider at all. These tests pin the two properties that fix it: a stage has
 * a real measured duration from start to finish, and nothing is reported as in flight or failed
 * unless it actually happened.
 */
class RunDiagnosticsTest {

    private var now = 1_000L

    @Before
    fun setUp() {
        RunDiagnostics.resetForTest()
        RunDiagnostics.clock = { now }
    }

    @After
    fun tearDown() {
        RunDiagnostics.resetForTest()
        RunDiagnostics.clock = { System.nanoTime() / 1_000_000L }
    }

    @Test
    fun stageReportsRealStartAndFinishDurations() {
        RunDiagnostics.beginRun("Claude Code", "Anthropic", "claude-sonnet-4")
        RunDiagnostics.stageStarted(RunStage.PREPARING_WORKSPACE)
        now += 1_750L
        RunDiagnostics.stageFinished(RunStage.PREPARING_WORKSPACE)

        val snapshot = RunDiagnostics.snapshot()
        val timing = snapshot.stageTimings.single()

        assertEquals(RunStage.PREPARING_WORKSPACE, timing.stage)
        assertEquals(1_750L, timing.durationMillis)
        assertTrue(timing.ok)
        assertNull(snapshot.inFlightStage)
    }

    @Test
    fun stageWithoutStartIsNotRecorded() {
        RunDiagnostics.beginRun("Claude Code")
        // A finish with no matching start must not invent a 0 ms stage.
        RunDiagnostics.stageFinished(RunStage.CONNECTING_PROVIDER)

        assertTrue(RunDiagnostics.snapshot().stageTimings.isEmpty())
    }

    @Test
    fun openStageIsReportedInFlightWithElapsedTime() {
        RunDiagnostics.beginRun("DeepSeek Harness")
        RunDiagnostics.stageStarted(RunStage.WAITING_FIRST_RESPONSE)
        now += 4_200L

        val snapshot = RunDiagnostics.snapshot()

        assertEquals(RunStage.WAITING_FIRST_RESPONSE, snapshot.inFlightStage)
        assertEquals(4_200L, snapshot.inFlightMillis)
    }

    @Test
    fun failedStageIsMarkedAsSuch() {
        RunDiagnostics.beginRun("Claude Code")
        RunDiagnostics.stageStarted(RunStage.STARTING_RUNTIME)
        now += 90L
        RunDiagnostics.stageFinished(RunStage.STARTING_RUNTIME, ok = false, detail = "spawn failed")

        val timing = RunDiagnostics.snapshot().stageTimings.single()

        assertFalse(timing.ok)
        assertEquals("spawn failed", timing.detail)
    }

    @Test
    fun firstResponseLatencyIsMeasuredFromTheWaitNotFromTheRunStart() {
        RunDiagnostics.beginRun("Claude Code", "Anthropic", "claude")
        now += 30_000L // workspace work, which must not be counted as provider latency
        RunDiagnostics.stageStarted(RunStage.CONNECTING_PROVIDER)
        now += 500L
        RunDiagnostics.stageFinished(RunStage.CONNECTING_PROVIDER)
        RunDiagnostics.stageStarted(RunStage.WAITING_FIRST_RESPONSE)
        now += 2_500L
        RunDiagnostics.noteFirstResponse()

        assertEquals(2_500L, RunDiagnostics.snapshot().firstResponseLatencyMillis ?: -1L)
    }

    @Test
    fun firstResponseLatencyIsRecordedOnlyOnce() {
        RunDiagnostics.beginRun("Claude Code")
        RunDiagnostics.stageStarted(RunStage.WAITING_FIRST_RESPONSE)
        now += 1_000L
        RunDiagnostics.noteFirstResponse()
        now += 9_000L
        RunDiagnostics.noteFirstResponse()

        assertEquals(1_000L, RunDiagnostics.snapshot().firstResponseLatencyMillis ?: -1L)
    }

    @Test
    fun phaseAndRecoveryAreExposedToTheUi() {
        RunDiagnostics.beginRun("Antigravity", "Google", "gemini")
        RunDiagnostics.enterPhase(RunPhase.CONNECTING_PROVIDER)
        RunDiagnostics.enterRecovery(RecoveryStage.RECONNECTING, attempt = 2, maxAttempts = 6)

        val snapshot = RunDiagnostics.snapshot()

        assertEquals(RunPhase.CONNECTING_PROVIDER, snapshot.phase)
        assertEquals(RecoveryStage.RECONNECTING, snapshot.recoveryStage)
        assertEquals(2, snapshot.recoveryAttempt)
        assertEquals(6, snapshot.recoveryMaxAttempts)
        // A phase that has no provider evidence must not be presented as thinking.
        assertFalse(snapshot.phase.hasProviderEvidence)
        assertTrue(RunPhase.STREAMING.hasProviderEvidence)
        assertTrue(RunPhase.EXECUTING_TOOL.hasProviderEvidence)
    }

    @Test
    fun workspaceContextAndMcpNumbersAreRecorded() {
        RunDiagnostics.beginRun("Claude Code", "Anthropic", "claude")
        RunDiagnostics.noteWorkspace(fileCount = 2_873, snapshotMillis = 840L, checkpointMillis = 1_200L)
        RunDiagnostics.noteContext(chars = 50_000, estimatedTokens = 12_500)
        RunDiagnostics.notePrompt(chars = 40_000, estimatedTokens = 10_000, trimmed = true)
        RunDiagnostics.noteMcp(durationMillis = 320L, warnings = listOf("browser MCP server did not start in time"))

        val snapshot = RunDiagnostics.snapshot()

        assertEquals(2_873, snapshot.workspaceFileCount)
        assertEquals(840L, snapshot.workspaceSnapshotMillis)
        assertEquals(1_200L, snapshot.checkpointMillis)
        assertEquals(50_000, snapshot.contextChars)
        assertEquals(40_000, snapshot.promptChars)
        assertTrue(snapshot.promptTrimmed)
        assertEquals(320L, snapshot.mcpInitMillis)
        assertEquals(1, snapshot.mcpWarnings.size)
    }

    @Test
    fun slowestStageIdentifiesTheBottleneck() {
        RunDiagnostics.beginRun("Claude Code")
        RunDiagnostics.stageStarted(RunStage.PREPARING_WORKSPACE)
        now += 20L
        RunDiagnostics.stageFinished(RunStage.PREPARING_WORKSPACE)
        RunDiagnostics.stageStarted(RunStage.SCANNING_FILES)
        now += 9_000L
        RunDiagnostics.stageFinished(RunStage.SCANNING_FILES)
        RunDiagnostics.stageStarted(RunStage.CONNECTING_PROVIDER)
        now += 100L
        RunDiagnostics.stageFinished(RunStage.CONNECTING_PROVIDER)

        assertEquals(RunStage.SCANNING_FILES, RunDiagnostics.snapshot().slowestStage()?.stage)
    }

    @Test
    fun beginRunStartsAFreshRunAndKeepsTheLastError() {
        RunDiagnostics.beginRun("Claude Code", "Anthropic", "claude")
        val firstRun = RunDiagnostics.currentRunId()
        RunDiagnostics.recordError(
            RuntimeErrorDetails(
                exceptionClass = "IllegalStateException",
                rootCause = "provider returned HTTP 502",
                httpStatus = 502,
            ),
        )
        RunDiagnostics.stageStarted(RunStage.SCANNING_FILES)
        now += 10L
        RunDiagnostics.stageFinished(RunStage.SCANNING_FILES)

        RunDiagnostics.beginRun("DeepSeek Harness", "DeepSeek", "deepseek-chat")

        val snapshot = RunDiagnostics.snapshot()
        assertTrue(RunDiagnostics.currentRunId() > firstRun)
        // Per-run numbers are cleared …
        assertTrue(snapshot.stageTimings.isEmpty())
        assertEquals(RunPhase.PREPARING_RUNTIME, snapshot.phase)
        // … but the previous failure stays readable on the diagnostics page.
        assertEquals("IllegalStateException", snapshot.lastError?.exceptionClass)
        assertEquals(502, snapshot.lastError?.httpStatus ?: -1)
        assertEquals("DeepSeek Harness", snapshot.agent)
    }

    @Test
    fun logsAreBoundedAndTimestamped() {
        RunDiagnostics.beginRun("Claude Code")
        repeat(200) { index ->
            now += 1L
            RunDiagnostics.log("line $index")
        }

        val logs = RunDiagnostics.snapshot().logs

        assertTrue(logs.size <= 60)
        assertTrue(logs.last().contains("line 199"))
        assertTrue(logs.last().startsWith("["))
    }

    @Test
    fun formatProducesReadableReport() {
        RunDiagnostics.beginRun("Claude Code", "Anthropic", "claude-sonnet-4")
        RunDiagnostics.noteSession("sess-1")
        RunDiagnostics.stageStarted(RunStage.WAITING_FIRST_RESPONSE)
        now += 1_200L
        RunDiagnostics.stageFinished(RunStage.WAITING_FIRST_RESPONSE)
        RunDiagnostics.noteFirstResponse()

        val text = RunDiagnostics.snapshot().format()

        assertTrue(text.contains("agent=Claude Code"))
        assertTrue(text.contains("waiting_first_response"))
        assertTrue(text.contains("first response="))
    }

    @Test
    fun credentialsAreRedactedEverywhere() {
        val openAi = redactSecrets("request failed with key sk-abcdef1234567890 in body")
        val bearer = redactSecrets("Authorization: Bearer eyJhbGciOiJIUzI1NiJ9payload")
        val apiKey = redactSecrets("apiKey=super-secret-value")
        val cookie = redactSecrets("cookie: session=abc123def456")

        assertFalse(openAi.contains("sk-abcdef1234567890"))
        assertFalse(bearer.contains("eyJhbGciOiJIUzI1NiJ9payload"))
        assertFalse(apiKey.contains("super-secret-value"))
        assertFalse(cookie.contains("abc123def456"))
        // The key name survives so the message still reads like a real error.
        assertTrue(bearer.contains("Authorization:"))
        assertTrue(apiKey.contains("apiKey="))
        assertTrue(bearer.contains("[redacted]"))
    }

    @Test
    fun emptyTextRedactsToEmptyString() {
        assertEquals("", redactSecrets(""))
        assertEquals("", redactSecrets("   "))
    }

    @Test
    fun redactedMessageCollapsesTheCauseChain() {
        val failure = IllegalStateException(
            "gateway refused the request",
            java.io.IOException("socket closed", RuntimeException("timed out after 10s")),
        )

        val message = redactedMessage(failure)

        assertTrue(message.startsWith("IllegalStateException"))
        assertTrue(message.contains("gateway refused the request"))
        assertTrue(message.contains("root"))
        assertTrue(message.contains("timed out after 10s"))
        // Still one line, so a card or a log row cannot be blown up by it.
        assertFalse(message.contains("\n"))
    }

    @Test
    fun httpStatusIsExtractedFromFailureText() {
        assertEquals(401, httpStatusOf("API error: HTTP 401 unauthorized"))
        assertEquals(429, httpStatusOf("provider said status code: 429, retry later"))
        assertEquals(502, httpStatusOf("upstream http 502 bad gateway"))
        assertNull(httpStatusOf("no status here"))
        assertNull(httpStatusOf(""))
    }

    @Test
    fun exitCodeIsExtractedFromFailureText() {
        assertEquals(137, exitCodeOf("wrapper exited with exit code 137"))
        assertEquals(2, exitCodeOf("Exit Code: 2"))
        assertNull(exitCodeOf("stopped by user"))
    }
}
