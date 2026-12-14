package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo

class MosaicQuadSlotsTest {

    @Test
    fun `detectHype triggers on high chat velocity`() {
        assertTrue(detectHype(prevViewers = 1_000, viewers = 1_000, chatRate = 3.2f))
        assertFalse(detectHype(prevViewers = 1_000, viewers = 1_000, chatRate = 0.8f))
    }

    @Test
    fun `detectHype triggers on viewer spike`() {
        assertTrue(detectHype(prevViewers = 1_000, viewers = 1_100, chatRate = 0f))
        assertFalse(detectHype(prevViewers = 1_000, viewers = 1_020, chatRate = 0f))
        assertFalse(detectHype(prevViewers = 0, viewers = 500, chatRate = 0f))
        assertTrue(detectHype(prevViewers = 20, viewers = 80, chatRate = 0f))
    }

    @Test
    fun `moveMosaicFocus navigates 2x2 grid without wrapping past edges`() {
        assertEquals(1, moveMosaicFocus(0, dx = 1, dy = 0))
        assertEquals(2, moveMosaicFocus(0, dx = 0, dy = 1))
        assertEquals(0, moveMosaicFocus(0, dx = -1, dy = 0))
        assertEquals(3, moveMosaicFocus(3, dx = 1, dy = 1))
        assertEquals(1, moveMosaicFocus(3, dx = 0, dy = -1))
    }

    @Test
    fun `autofill prioritizes favorites deduplicates and pads to 4 slots`() {
        val favTwitch = sampleStream(Platform.TWITCH, "nix", viewers = 12_000)
        val dupTwitch = sampleStream(Platform.TWITCH, "nix", viewers = 12_500)
        val topVk = sampleStream(Platform.VK_VIDEO, "c_a_k_e", viewers = 9_000)
        val topKick = sampleStream(Platform.KICK, "xqc", viewers = 40_000)

        val state = MosaicQuadState.autofill(
            topLive = listOf(dupTwitch, topVk, topKick),
            favoritesLive = listOf(favTwitch),
        )

        assertEquals(MOSAIC_SLOT_COUNT, state.slots.size)
        assertEquals("nix", state.slots[0]?.channel?.slug)
        assertEquals("xqc", state.slots[1]?.channel?.slug)
        assertEquals("c_a_k_e", state.slots[2]?.channel?.slug)
        assertNull(state.slots[3])
    }

    @Test
    fun `refreshMetrics marks hype slots on viewer spike or chat rate`() {
        val s0 = sampleStream(Platform.TWITCH, "s0", viewers = 1_000)
        val s1 = sampleStream(Platform.KICK, "s1", viewers = 500)
        val initial = MosaicQuadState.autofill(topLive = listOf(s0, s1))

        val spiked0 = s0.copy(viewerCount = 1_200)
        val updated = initial.refreshMetrics(
            latestLive = listOf(spiked0, s1),
            chatRatesBySlot = mapOf(1 to 4.5f),
        )

        assertEquals(setOf(0, 1), updated.hypeSlots)
        assertEquals(1_200, updated.slots[0]?.viewerCount)
    }

    @Test
    fun `preview loader rewrites twitch thumbnail dimensions to 320x180`() {
        val templated = "https://static-cdn.jtvnw.net/previews-ttv/live_user_nix-{width}x{height}.jpg"
        val fixed640 = "https://static-cdn.jtvnw.net/previews-ttv/live_user_nix-640x360.jpg"
        assertEquals(
            "https://static-cdn.jtvnw.net/previews-ttv/live_user_nix-320x180.jpg",
            MosaicPreviewLoader.resolveUrl(templated),
        )
        assertEquals(
            "https://static-cdn.jtvnw.net/previews-ttv/live_user_nix-320x180.jpg",
            MosaicPreviewLoader.resolveUrl(fixed640),
        )
    }

    private fun sampleStream(platform: Platform, slug: String, viewers: Int): StreamInfo =
        StreamInfo(
            channel = Channel(
                id = slug,
                platform = platform,
                slug = slug,
                displayName = slug,
                isLive = true,
            ),
            title = "Tournament $slug",
            viewerCount = viewers,
        )
}
