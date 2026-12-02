package tv.streamhub.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile

class DomainModelsTest {

    @Test
    fun `compositeKey uniquely combines platform and channelId`() {
        val vkChannel = Channel(
            id = "streamer_1",
            platform = Platform.VK_VIDEO,
            slug = "streamer_1",
            displayName = "Streamer One",
        )
        val twitchChannel = Channel(
            id = "streamer_1",
            platform = Platform.TWITCH,
            slug = "streamer_1",
            displayName = "Streamer One",
        )

        assertEquals("VK_VIDEO:streamer_1", vkChannel.compositeKey)
        assertEquals("TWITCH:streamer_1", twitchChannel.compositeKey)
    }

    @Test
    fun `favoriteChannel converts cleanly to live or offline channel`() {
        val fav = FavoriteChannel(
            platform = Platform.VK_VIDEO,
            channelId = "chan42",
            slug = "chan42",
            displayName = "Channel 42",
            addedAtEpochMs = 1_700_000_000_000L,
        )

        val offline = fav.toChannel(isLive = false)
        val live = fav.toChannel(isLive = true)

        assertFalse(offline.isLive)
        assertTrue(live.isLive)
        assertEquals(fav.compositeKey, live.compositeKey)
    }

    @Test
    fun `default app settings are safe for TV playback`() {
        val settings = AppSettings()

        assertEquals(EmotePerformanceMode.ANIMATED, settings.emotePerformanceMode)
        assertEquals(PlayerBufferProfile.BALANCED, settings.bufferProfile)
        assertTrue(settings.chatOverlayEnabled)
        assertFalse(settings.showStatsForNerds)
    }
}
