package tv.streamhub.core.chatui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform

class ChatFiltersTest {

    @Test
    fun `filters known bots and bang commands when configured`() {
        val botMsg = sampleMessage(author = "Nightbot", text = "Follow on YouTube!")
        val cmdMsg = sampleMessage(author = "viewer1", text = "!drops")
        val normalMsg = sampleMessage(author = "viewer2", text = "Всем привет!")

        assertFalse(ChatMessageFilter.shouldShow(botMsg, hideBots = true, hideCommands = false))
        assertTrue(ChatMessageFilter.shouldShow(botMsg, hideBots = false, hideCommands = false))

        assertFalse(ChatMessageFilter.shouldShow(cmdMsg, hideBots = true, hideCommands = true))
        assertTrue(ChatMessageFilter.shouldShow(cmdMsg, hideBots = true, hideCommands = false))

        assertTrue(ChatMessageFilter.shouldShow(normalMsg, hideBots = true, hideCommands = true))
    }

    @Test
    fun `mentionsUser matches whole word case-insensitively`() {
        assertTrue(ChatMessageFilter.mentionsUser("Привет @Fi4Ka как дела?", "fi4ka"))
        assertTrue(ChatMessageFilter.mentionsUser("fi4ka, заходи!", "@Fi4Ka"))
        assertFalse(ChatMessageFilter.mentionsUser("fi4ka123 привет", "fi4ka"))
        assertFalse(ChatMessageFilter.mentionsUser("Привет всем", null))
    }

    @Test
    fun `collapseSpam merges consecutive identical messages within window`() {
        val msgs = listOf(
            sampleMessage(author = "u1", text = "KEKW", ts = 1_000L),
            sampleMessage(author = "u2", text = "kekw  ", ts = 3_000L),
            sampleMessage(author = "u3", text = "KEKW", ts = 5_000L),
            sampleMessage(author = "u4", text = "GG", ts = 6_000L),
            sampleMessage(author = "u5", text = "GG", ts = 25_000L),
        )
        val collapsed = ChatMessageFilter.collapseSpam(msgs, windowMs = 10_000L)
        assertEquals(3, collapsed.size)
        assertEquals("KEKW", collapsed[0].message.text)
        assertEquals(3, collapsed[0].repeatCount)
        assertEquals("GG", collapsed[1].message.text)
        assertEquals(1, collapsed[1].repeatCount)
        assertEquals("GG", collapsed[2].message.text)
        assertEquals(1, collapsed[2].repeatCount)
    }

    private fun sampleMessage(author: String, text: String, ts: Long = 1L): ChatMessage = ChatMessage(
        id = "id-${author.hashCode()}-${text.hashCode()}-$ts",
        platform = Platform.TWITCH,
        channelId = "test",
        authorName = author,
        text = text,
        timestampEpochMs = ts,
    )
}
