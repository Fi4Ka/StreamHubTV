package tv.streamhub.core.chatui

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

    private fun sampleMessage(author: String, text: String): ChatMessage = ChatMessage(
        id = "id-${author.hashCode()}-${text.hashCode()}",
        platform = Platform.TWITCH,
        channelId = "test",
        authorName = author,
        text = text,
        timestampEpochMs = 1L,
    )
}
