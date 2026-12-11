package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.VodChatMessage

class ChatHypeDetectorTest {

    @Test
    fun `detects chat velocity hype spike with top token and enforces cooldown`() {
        var nowMs = 100_000L
        val detector = ChatHypeDetector(clockMs = { nowMs })

        val calm = detector.ingestBatch(
            listOf(chatMsg("1", "привет чат"), chatMsg("2", "как дела")),
        )
        assertNull(calm)

        nowMs += 1_000L
        val burst = (1..10).map { idx -> chatMsg("b$idx", "POG CLUTCH INSANE!!!") }
        val moment = detector.ingestBatch(burst)
        assertNotNull(moment)
        assertEquals("POG", moment?.topToken)
        assertEquals(1, detector.recentMoments().size)

        nowMs += 5_000L
        assertNull(detector.ingestBatch(burst))

        nowMs += 26_000L
        assertNotNull(detector.ingestBatch((1..16).map { idx -> chatMsg("c$idx", "KEKW ACE!!!") }))
        assertEquals(2, detector.recentMoments().size)
    }

    @Test
    fun `ignores historical backfill messages and warmup bursts right after channel open`() {
        var nowMs = 1_750_000_000_000L
        val detector = ChatHypeDetector(clockMs = { nowMs })
        detector.reset()

        val staleHistory = (1..25).map { idx ->
            ChatMessage(
                id = "old_$idx",
                platform = Platform.KICK,
                channelId = "quiet_ch",
                authorName = "u$idx",
                text = "АХАХ POG!!!",
                timestampEpochMs = nowMs - 120_000L,
            )
        }
        assertNull(detector.ingestBatch(staleHistory))

        val warmupBurst = (1..12).map { idx ->
            ChatMessage(
                id = "w_$idx",
                platform = Platform.VK_VIDEO,
                channelId = "quiet_ch",
                authorName = "u$idx",
                text = "АХАХ POG!!!",
                timestampEpochMs = nowMs,
            )
        }
        assertNull(detector.ingestBatch(warmupBurst))
        assertTrue(detector.recentMoments().isEmpty())
    }

    @Test
    fun `VodHypeHeatmapBuilder normalizes buckets and finds next peak with 15s lead`() {
        val durationMs = 1_000_000L
        val messages = buildList {
            add(VodChatMessage(offsetSeconds = 100L, message = chatMsg("q1", "hi")))
            repeat(12) { idx ->
                add(VodChatMessage(offsetSeconds = 505L, message = chatMsg("h$idx", "POGGERS CLUTCH!!!")))
            }
        }
        val buckets = VodHypeHeatmapBuilder.build(messages, durationMs = durationMs, bucketCount = 40)
        assertEquals(40, buckets.size)
        assertEquals(1.0f, buckets[20], 0.001f)
        assertTrue(buckets[4] < 0.25f)

        val nextJump = VodHypeHeatmapBuilder.findNextPeakOffsetMs(
            currentPositionMs = 120_000L,
            buckets = buckets,
            durationMs = durationMs,
        )
        assertNotNull(nextJump)
        assertTrue(nextJump!! in 480_000L..510_000L)
    }

    private fun chatMsg(id: String, text: String): ChatMessage = ChatMessage(
        id = id,
        platform = Platform.TWITCH,
        channelId = "strogo",
        authorName = "viewer",
        text = text,
        timestampEpochMs = 1_000L,
    )
}
