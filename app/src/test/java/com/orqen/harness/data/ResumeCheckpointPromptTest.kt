package com.orqen.harness.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the checkpoint block a resumed agent receives.
 *
 * This is what stops a reconnect from repeating work: the resumed run must be told which
 * operations already succeeded, which ones have an unknown outcome and therefore need inspecting,
 * and which ones failed and may safely be retried.
 */
class ResumeCheckpointPromptTest {

    private fun checkpoint(
        callId: String,
        operation: CheckpointOperation,
        status: CheckpointStatus,
        summary: String,
        digest: String = "",
    ) = ResumeCheckpoint(
        callId = callId,
        operation = operation,
        status = status,
        summary = summary,
        resultDigest = digest,
    )

    @Test
    fun `an empty ledger produces no block`() {
        assertEquals("", ResumeCheckpointPrompt.build(emptyList()))
    }

    @Test
    fun `completed work is stated as authoritative`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint("c1", CheckpointOperation.FILE_EDIT, CheckpointStatus.COMPLETED, "Wrote app/build.gradle.kts"),
            ),
        )

        assertTrue(block.contains("do not repeat"))
        assertTrue(block.contains("[file_edit] Wrote app/build.gradle.kts"))
    }

    @Test
    fun `each operation is described by its own kind and summary`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint("c1", CheckpointOperation.TERMINAL_COMMAND, CheckpointStatus.COMPLETED, "Ran ./gradlew test"),
                checkpoint("c2", CheckpointOperation.MCP_TOOL_CALL, CheckpointStatus.COMPLETED, "Called browser_navigate"),
            ),
        )

        assertTrue(block.contains("[terminal_command] Ran ./gradlew test"))
        assertTrue(block.contains("[mcp_tool_call] Called browser_navigate"))
    }

    @Test
    fun `an operation with an unknown outcome must be inspected, not repeated`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint("c1", CheckpointOperation.GIT_OPERATION, CheckpointStatus.UNCERTAIN, "Pushed to origin main"),
            ),
        )

        assertTrue(block.contains("unknown outcome"))
        assertTrue(block.contains("inspect before acting"))
        assertTrue(block.contains("Pushed to origin main"))
        // It must not be advertised as finished work.
        assertFalse(block.contains("do not repeat"))
    }

    @Test
    fun `a row still marked running is treated as unknown`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint("c1", CheckpointOperation.CLOUD_BUILD, CheckpointStatus.RUNNING, "Started APK build"),
            ),
        )

        assertTrue(block.contains("unknown outcome"))
        assertTrue(block.contains("Started APK build"))
    }

    @Test
    fun `failed work is the only category that may be retried`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint("c1", CheckpointOperation.APK_DOWNLOAD, CheckpointStatus.FAILED, "Download timed out"),
            ),
        )

        assertTrue(block.contains("Failed operations"))
        assertTrue(block.contains("safe to retry"))
        assertTrue(block.contains("Download timed out"))
        assertFalse(block.contains("do not repeat"))
    }

    @Test
    fun `a completed operation is reported once, never duplicated`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint("c1", CheckpointOperation.FILE_EDIT, CheckpointStatus.COMPLETED, "Wrote index.html"),
            ),
        )
        val occurrences = block.split("[file_edit] Wrote index.html").size - 1

        assertEquals(1, occurrences)
    }

    @Test
    fun `the result digest rides along so the agent can verify the outcome`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint(
                    "c1",
                    CheckpointOperation.CLOUD_BUILD,
                    CheckpointStatus.COMPLETED,
                    "Built APK",
                    digest = "run 47691918042 success",
                ),
            ),
        )

        assertTrue(block.contains("Built APK → run 47691918042 success"))
    }

    @Test
    fun `a blank digest adds no arrow`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(checkpoint("c1", CheckpointOperation.FILE_EDIT, CheckpointStatus.COMPLETED, "Wrote index.html")),
        )

        assertFalse(block.contains("→"))
    }

    @Test
    fun `the block is bounded so a long ledger cannot flood the prompt`() {
        val many = (1..200).map {
            checkpoint("c$it", CheckpointOperation.TERMINAL_COMMAND, CheckpointStatus.COMPLETED, "step $it")
        }
        val block = ResumeCheckpointPrompt.build(many)

        // The newest entries are kept, the oldest are dropped.
        assertTrue(block.contains("step 200"))
        assertFalse(block.contains("step 1\n"))
        val lines = block.lines().count { it.startsWith("- [") }
        assertEquals(ResumeCheckpointPrompt.MAX_PROMPT_ENTRIES, lines)
    }

    @Test
    fun `all three categories can appear in one block`() {
        val block = ResumeCheckpointPrompt.build(
            listOf(
                checkpoint("c1", CheckpointOperation.FILE_EDIT, CheckpointStatus.COMPLETED, "Wrote main.kt"),
                checkpoint("c2", CheckpointOperation.GIT_OPERATION, CheckpointStatus.UNCERTAIN, "Pushed commit"),
                checkpoint("c3", CheckpointOperation.TERMINAL_COMMAND, CheckpointStatus.FAILED, "Ran lint"),
            ),
        )

        assertTrue(block.contains("Wrote main.kt"))
        assertTrue(block.contains("Pushed commit"))
        assertTrue(block.contains("Ran lint"))
        assertTrue(block.startsWith("## Saved progress for this chat"))
    }
}
