package com.orqen.harness.ui

import com.orqen.harness.model.ProjectChat
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "delete old chats" action only offers chats that are old enough and not the open one. */
class StaleChatsTest {
    private val now = 1_700_000_000_000L
    private val day = 24L * 60L * 60L * 1_000L

    private fun chat(id: String, updatedAgoDays: Long) = ProjectChat(
        id = id,
        title = id,
        createdAtMillis = now - updatedAgoDays * day,
        updatedAtMillis = now - updatedAgoDays * day,
    )

    @Test fun onlyChatsOlderThanTheThresholdAreOffered() {
        val chats = listOf(
            chat("fresh", 0),
            chat("yesterday", 1),
            chat("six-days", 6),
            chat("eight-days", 8),
            chat("a-month", 30),
        )

        assertEquals(
            listOf("eight-days", "a-month"),
            staleChatIds(chats, now, activeChatId = "fresh"),
        )
    }

    @Test fun theOpenChatIsNeverDeletedEvenWhenItIsOld() {
        val chats = listOf(
            chat("open-and-old", 40),
            chat("another-old", 40),
        )

        assertEquals(listOf("another-old"), staleChatIds(chats, now, activeChatId = "open-and-old"))
    }

    @Test fun chatsWithoutATimestampAreNotTreatedAsOld() {
        val chats = listOf(chat("unknown", 0).copy(updatedAtMillis = 0L))

        assertEquals(emptyList<String>(), staleChatIds(chats, now, activeChatId = null))
    }

    @Test fun theThresholdIsInclusiveAtExactlyOneWeek() {
        val exactlyAWeekOld = ProjectChat(
            id = "edge",
            title = "edge",
            createdAtMillis = now - 7 * day,
            updatedAtMillis = now - 7 * day,
        )

        assertEquals(
            listOf("edge"),
            staleChatIds(listOf(exactlyAWeekOld), now, activeChatId = null),
        )
    }
}
