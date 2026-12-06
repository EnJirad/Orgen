package com.orqen.harness.data

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A continuation must finish the interrupted task, not restart it.
 *
 * The most damaging recovery bug is not the reconnect itself: it is an agent that, once
 * continued, repeats a write or a deploy that already succeeded. The built-in continuation prompt
 * is what prevents that, so the clauses that carry the rule are pinned here. If someone trims
 * these sentences while polishing the wording, this test fails instead of the user finding out
 * through a duplicated action.
 */
class ResumePromptDefaultsTest {

    private val prompt = ResumePromptDefaults.BUILT_IN

    @Test
    fun `completed tool results stay authoritative`() {
        assertTrue(prompt.contains("Completed tool results are authoritative"))
    }

    @Test
    fun `the agent must check uncertain outcomes before acting again`() {
        assertTrue(prompt.contains("Inspect uncertain outcomes before further actions"))
    }

    @Test
    fun `the agent must not repeat a completed operation`() {
        assertTrue(prompt.contains("do not repeat completed operations"))
    }

    @Test
    fun `a continuation keeps working instead of asking whether to continue`() {
        assertTrue(prompt.contains("Do not stop to report the interruption"))
        assertTrue(prompt.contains("continue until the task is actually finished"))
    }
}
