package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform

class CrossChatMergeTest {
    @Test
    fun `mergeChatMessageBatch deduplicates message IDs across platforms and enforces cap`() {
        val primary = listOf(
            msg("p1", Platform.TWITCH, "hello"),
            msg("p2", Platform.TWITCH, "gg"),
        )
        val secondary = listOf(
            msg("p2", Platform.TWITCH, "duplicate"),
            msg("s1", Platform.VK_VIDEO, "privet"),
            msg("s2", Platform.KICK, "let's go"),
        )
        val merged = mergeChatMessageBatch(primary, secondary, maxMessages = 3)
        assertEquals(listOf("p2", "s1", "s2"), merged.map { it.id })
        assertEquals(listOf(Platform.TWITCH, Platform.VK_VIDEO, Platform.KICK), merged.map { it.platform })
    }

    private fun msg(id: String, platform: Platform, text: String): ChatMessage = ChatMessage(
        id = id,
        platform = platform,
        channelId = "ch",
        authorName = "user",
        text = text,
        timestampEpochMs = 1_000L,
    )
}
