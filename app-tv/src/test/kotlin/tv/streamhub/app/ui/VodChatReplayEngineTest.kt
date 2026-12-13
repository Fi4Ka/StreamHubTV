package tv.streamhub.app.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.VodChatChunk
import tv.streamhub.core.domain.model.VodChatMessage

class VodChatReplayEngineTest {

    @Test
    fun `emits messages up to current timestamp, prefetches via cursor, and resets on backward seek`() = runTest {
        val requestedOffsets = mutableListOf<Pair<Long, String?>>()
        val engine = VodChatReplayEngine(maxVisibleMessages = 10) { offset, cursor ->
            requestedOffsets += (offset to cursor)
            when (cursor) {
                null -> Result.success(
                    VodChatChunk(
                        messages = listOf(
                            vodMsg(offset, "m_${offset}_a", "first"),
                            vodMsg(offset + 15L, "m_${offset}_b", "second"),
                            vodMsg(offset + 35L, "m_${offset}_c", "third"),
                        ),
                        nextCursor = "page2",
                    ),
                )
                "page2" -> Result.success(
                    VodChatChunk(
                        messages = listOf(
                            vodMsg(offset + 50L, "m_p2_a", "prefetched"),
                        ),
                        nextCursor = null,
                    ),
                )
                else -> Result.success(VodChatChunk(emptyList()))
            }
        }

        val at10s = engine.syncToPositionMs(10_000L)
        assertEquals(listOf("first"), at10s.map { it.text })

        // Advance to 25s -> triggers lookahead prefetch (fetchedUpTo=45 < 25+45) and reveals 25s message
        val at25s = engine.syncToPositionMs(25_000L)
        assertEquals(listOf("first", "second"), at25s.map { it.text })
        assertEquals(2, requestedOffsets.size)
        assertEquals("page2", requestedOffsets[1].second)

        // Backward seek to 5s -> resets buffer & re-fetches from 5s with null cursor
        val at5s = engine.syncToPositionMs(5_000L)
        assertEquals(3, requestedOffsets.size)
        assertEquals(5L to null, requestedOffsets[2])
        assertEquals(listOf("first"), at5s.map { it.text })
    }

    @Test
    fun `empty chunk with non-null nextCursor continues prefetching instead of stopping`() = runTest {
        val requestedCursors = mutableListOf<String?>()
        val engine = VodChatReplayEngine(maxVisibleMessages = 10) { _, cursor ->
            requestedCursors += cursor
            when (cursor) {
                null -> Result.success(VodChatChunk(messages = emptyList(), nextCursor = "cursor_2"))
                "cursor_2" -> Result.success(
                    VodChatChunk(
                        messages = listOf(vodMsg(20L, "m_c2", "after quiet window")),
                        nextCursor = null,
                    ),
                )
                else -> Result.success(VodChatChunk(emptyList(), nextCursor = null))
            }
        }

        val at10s = engine.syncToPositionMs(10_000L)
        assertEquals(emptyList<String>(), at10s.map { it.text })

        val at25s = engine.syncToPositionMs(25_000L)
        assertEquals(listOf("after quiet window"), at25s.map { it.text })
        assertEquals(listOf(null, "cursor_2"), requestedCursors)
    }

    @Test
    fun `fetch error applies 4 second retry backoff before retrying`() = runTest {
        var nowMs = 10_000L
        var calls = 0
        val engine = VodChatReplayEngine(
            maxVisibleMessages = 10,
            clockMs = { nowMs },
        ) { offset, _ ->
            calls += 1
            if (calls == 1) {
                Result.failure(RuntimeException("Transient network error"))
            } else {
                Result.success(VodChatChunk(listOf(vodMsg(offset, "m_ok", "recovered")), nextCursor = null))
            }
        }

        // First call fails -> enters backoff
        assertEquals(emptyList<String>(), engine.syncToPositionMs(5_000L).map { it.text })
        assertEquals(1, calls)

        // 2 seconds later -> still in 4s backoff, must not retry yet
        nowMs += 2_000L
        assertEquals(emptyList<String>(), engine.syncToPositionMs(7_000L).map { it.text })
        assertEquals(1, calls)

        // After 4s backoff -> retries and succeeds
        nowMs += 2_500L
        assertEquals(listOf("recovered"), engine.syncToPositionMs(9_000L).map { it.text })
        assertEquals(2, calls)
    }

    @Test
    fun `formatDurationClock formats minutes and hours cleanly`() {
        assertEquals("00:45", formatDurationClock(45L))
        assertEquals("12:05", formatDurationClock(725L))
        assertEquals("2:05:09", formatDurationClock(7_509L))
    }

    private fun vodMsg(offsetSec: Long, id: String, text: String) = VodChatMessage(
        offsetSeconds = offsetSec,
        message = ChatMessage(
            id = id,
            platform = Platform.TWITCH,
            channelId = "shroud",
            authorName = "tester",
            text = text,
            timestampEpochMs = offsetSec * 1_000L,
        ),
    )
}
