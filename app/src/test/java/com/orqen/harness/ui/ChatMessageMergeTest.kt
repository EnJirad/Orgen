package com.orqen.harness.ui

import com.orqen.harness.model.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The finished Cloud Build writes its summary straight to disk, so an open chat has to merge
 * that transcript back in — without ever replacing what is already on screen.
 */
class ChatMessageMergeTest {

    private fun message(id: String, text: String) = ChatMessage(id = id, fromUser = false, text = text)

    @Test
    fun `adds messages written while the screen was detached`() {
        val current = listOf(message("a", "first"))
        val saved = listOf(message("a", "first"), message("b", "summary"))
        val merged = mergePersistedMessages(current, saved)
        assertEquals(listOf("a", "b"), merged.map { it.id })
    }

    @Test
    fun `keeps in-memory version when the id already exists`() {
        val live = message("a", "streaming answer")
        val merged = mergePersistedMessages(listOf(live), listOf(message("a", "older copy")))
        assertSame(live, merged.single())
    }

    @Test
    fun `returns the same list when nothing new was persisted`() {
        val current = listOf(message("a", "only"))
        assertSame(current, mergePersistedMessages(current, listOf(message("a", "only"))))
    }

    @Test
    fun `ignores empty placeholder messages`() {
        val merged = mergePersistedMessages(
            listOf(message("a", "only")),
            listOf(message("a", "only"), message("b", "")),
        )
        assertEquals(listOf("a"), merged.map { it.id })
    }

    @Test
    fun `preserves persisted order for newly added messages`() {
        val merged = mergePersistedMessages(
            listOf(message("a", "only")),
            listOf(message("b", "second"), message("a", "only"), message("c", "third")),
        )
        assertTrue(merged.map { it.id } == listOf("a", "b", "c"))
    }
}
