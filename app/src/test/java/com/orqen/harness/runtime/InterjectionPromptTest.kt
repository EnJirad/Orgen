package com.orqen.harness.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the wording that carries an instruction typed mid-run.
 *
 * The run was already going, so the fragment has to say two things plainly: these lines are an
 * addition to the current task, and they must be folded into the work in progress. If the request
 * read like a fresh task the agent would restart and the half-finished result would be lost.
 */
class InterjectionPromptTest {

    @Test
    fun `nothing is appended when there is no instruction`() {
        assertEquals("", InterjectionPrompt.block(emptyList()))
        assertEquals("", InterjectionPrompt.block(listOf("   ", "")))
    }

    @Test
    fun `an instruction is fenced and marked as an addition`() {
        val block = InterjectionPrompt.block(listOf("also add a dark mode toggle"))

        assertTrue(block.contains("<user_interjection>"))
        assertTrue(block.contains("</user_interjection>"))
        assertTrue(block.contains("- also add a dark mode toggle"))
        // The agent must keep working on the same task instead of starting over.
        assertTrue(block.contains("not a new task"))
        assertTrue(block.contains("fold them into the work in progress"))
    }

    @Test
    fun `every instruction is carried, in the order it was typed`() {
        val block = InterjectionPrompt.block(listOf("first addition", "second addition"))

        val first = block.indexOf("first addition")
        val second = block.indexOf("second addition")
        assertTrue(first in 0 until second)
        assertEquals(2, block.lines().count { it.startsWith("- ") })
    }

    @Test
    fun `surrounding whitespace is trimmed off the carried text`() {
        val block = InterjectionPrompt.block(listOf("  fix the header spacing  "))

        assertTrue(block.contains("- fix the header spacing"))
        assertFalse(block.contains("-   fix the header spacing"))
    }
}
