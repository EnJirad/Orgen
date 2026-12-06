package com.orqen.harness.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for prompt bounding.
 *
 * A resume block that appended the whole operation ledger, the whole changed-file list and the
 * tail of the previous answer could produce a prompt far larger than the model's window; the
 * provider then rejected the request and the run looked like an agent that never answers.
 */
class PromptBudgetTest {

    @Test
    fun aSmallPromptIsPassedThroughUntouched() {
        val prompt = "Fix the failing unit test in MemoryBoundsTest."

        val bounded = PromptBudget.bound(prompt)

        assertFalse(bounded.trimmed)
        assertEquals(prompt, bounded.text)
        assertEquals(prompt.length, bounded.chars)
        assertEquals(prompt.length, bounded.originalChars)
        assertEquals(0, bounded.droppedChars)
    }

    @Test
    fun anOversizedPromptIsTrimmedToTheHardLimit() {
        val prompt = "x".repeat(PromptBudget.MAX_PROMPT_CHARS * 2)

        val bounded = PromptBudget.bound(prompt)

        assertTrue(bounded.trimmed)
        assertEquals(PromptBudget.MAX_PROMPT_CHARS, bounded.chars)
        assertTrue(bounded.droppedChars > 0)
        assertFalse(PromptBudget.exceedsHardLimit(bounded.text))
    }

    @Test
    fun trimmingKeepsTheTaskAndTheLatestState() {
        val prompt = "TASK HEADER\n" + "m".repeat(PromptBudget.MAX_PROMPT_CHARS * 2) + "\nLATEST STATE"

        val bounded = PromptBudget.bound(prompt)

        assertTrue(bounded.text.startsWith("TASK HEADER"))
        assertTrue(bounded.text.endsWith("LATEST STATE"))
        // The model is told the transcript was shortened instead of silently losing context.
        assertTrue(bounded.text.contains("omitted"))
    }

    @Test
    fun aTinyMaxCharsStillProducesAUsablePrompt() {
        // A caller cannot bound the prompt to nothing: there is a floor.
        val bounded = PromptBudget.bound("y".repeat(10_000), maxChars = 100)

        assertEquals(2_000, bounded.chars)
        assertTrue(bounded.trimmed)
    }

    @Test
    fun tokenEstimateIsConservative() {
        assertEquals(0, PromptBudget.estimateTokens(0))
        assertEquals(1, PromptBudget.estimateTokens(1))
        assertEquals(1, PromptBudget.estimateTokens(4))
        assertEquals(2, PromptBudget.estimateTokens(5))
        assertEquals(100, PromptBudget.estimateTokens(400))
        assertEquals(25, PromptBudget.estimateTokens("a".repeat(100)))
    }

    @Test
    fun hardLimitDetectionMatchesTheCeiling() {
        assertFalse(PromptBudget.exceedsHardLimit("a".repeat(PromptBudget.MAX_PROMPT_CHARS)))
        assertTrue(PromptBudget.exceedsHardLimit("a".repeat(PromptBudget.MAX_PROMPT_CHARS + 1)))
    }

    @Test
    fun aResumeBlockIsCapped() {
        val small = "last step: run the tests"
        assertEquals(small, PromptBudget.boundResumeBlock(small))

        val large = "ledger\n" + "e".repeat(PromptBudget.MAX_RESUME_BLOCK_CHARS * 4) + "\nlast line"
        val bounded = PromptBudget.boundResumeBlock(large)

        assertTrue(bounded.length < large.length)
        assertTrue(bounded.contains("resume detail trimmed"))
        // The most recent state survives at the end, which is what a continuation needs.
        assertTrue(bounded.endsWith("last line"))
    }

    @Test
    fun aToolOutputIsCapped() {
        val small = "BUILD SUCCESSFUL"
        assertEquals(small, PromptBudget.boundToolOutput(small))

        val large = "start\n" + "l".repeat(PromptBudget.MAX_TOOL_OUTPUT_CHARS * 3) + "\nFAILURE: build failed"
        val bounded = PromptBudget.boundToolOutput(large)

        assertTrue(bounded.length < large.length)
        assertTrue(bounded.contains("of output omitted"))
        assertTrue(bounded.startsWith("start"))
        assertTrue(bounded.endsWith("FAILURE: build failed"))
    }

    @Test
    fun boundingNeverGrowsAPrompt() {
        val samples = listOf("", "a", "short prompt", "b".repeat(PromptBudget.MAX_PROMPT_CHARS + 1))
        samples.forEach { sample ->
            val bounded = PromptBudget.bound(sample)
            assertTrue(bounded.chars <= maxOf(sample.length, PromptBudget.MAX_PROMPT_CHARS))
            assertEquals(bounded.text.length, bounded.chars)
        }
    }
}
