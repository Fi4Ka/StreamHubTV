package tv.streamhub.core.chatui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.emotes.ChatToken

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

    @Test
    fun `repeatCount suffix updates display text without recreating base inlineContent map`() {
        val msg = sampleMessage(author = "viewer1", text = "KEKW")
        val base = buildBaseRenderedMessage(
            message = msg,
            tokens = listOf(ChatToken.Text("KEKW")),
            emoteMode = EmotePerformanceMode.ANIMATED,
            imageLoader = null,
            fontScale = 1.0f,
        )
        val inlineRef = base.inlineContent
        val text1 = appendRepeatCountSuffix(base.annotatedText, repeatCount = 1)
        val text2 = appendRepeatCountSuffix(base.annotatedText, repeatCount = 2)
        val text3 = appendRepeatCountSuffix(base.annotatedText, repeatCount = 3)

        assertSame(base.annotatedText, text1)
        assertSame(inlineRef, base.inlineContent)
        assertEquals("viewer1: KEKW ×2", text2.text)
        assertEquals("viewer1: KEKW ×3", text3.text)
    }

    @Test
    fun `FLOATING_OUTLINED uses transparent background, crisp dark text shadow, and 15s quiet auto-fade`() {
        assertEquals(Color.Transparent, resolveChatBackgroundColor(ChatDisplayMode.FLOATING_OUTLINED, opacity = 0.72f))
        assertNull(resolveChatTextShadow(ChatDisplayMode.OVERLAY))
        assertNull(resolveChatTextShadow(ChatDisplayMode.SIDEBAR))

        val shadow = resolveChatTextShadow(ChatDisplayMode.FLOATING_OUTLINED)
        assertNotNull(shadow)
        assertEquals(Color(0xEE000000), shadow?.color)
        assertEquals(Offset(1.5f, 1.5f), shadow?.offset)
        assertEquals(4f, shadow?.blurRadius ?: 0f, 0.001f)

        val msg = sampleMessage(author = "viewer1", text = "Светлый фон")
        val rendered = buildBaseRenderedMessage(
            message = msg,
            tokens = listOf(ChatToken.Text("Светлый фон")),
            emoteMode = EmotePerformanceMode.ANIMATED,
            imageLoader = null,
            fontScale = 1.0f,
            textShadow = shadow,
        )
        assertTrue(rendered.annotatedText.spanStyles.all { it.item.shadow == shadow })

        assertFalse(
            shouldFadeFloatingChat(
                displayMode = ChatDisplayMode.FLOATING_OUTLINED,
                autoFadeWhenQuiet = false,
                quietDurationMs = 20_000L,
            ),
        )
        assertFalse(
            shouldFadeFloatingChat(
                displayMode = ChatDisplayMode.OVERLAY,
                autoFadeWhenQuiet = true,
                quietDurationMs = 20_000L,
            ),
        )
        assertFalse(
            shouldFadeFloatingChat(
                displayMode = ChatDisplayMode.FLOATING_OUTLINED,
                autoFadeWhenQuiet = true,
                quietDurationMs = 15_000L,
            ),
        )
        assertTrue(
            shouldFadeFloatingChat(
                displayMode = ChatDisplayMode.FLOATING_OUTLINED,
                autoFadeWhenQuiet = true,
                quietDurationMs = 15_001L,
            ),
        )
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
