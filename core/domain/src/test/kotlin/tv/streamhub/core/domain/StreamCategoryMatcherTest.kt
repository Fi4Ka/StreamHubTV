package tv.streamhub.core.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.AdBreakBehavior
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.CategoryPage
import tv.streamhub.core.domain.model.ChatPanelPosition
import tv.streamhub.core.domain.model.DnsOverHttpsMode
import tv.streamhub.core.domain.model.HlsRelayScope
import tv.streamhub.core.domain.model.HomeSortMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PreferredVideoQuality
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamPage
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.domain.model.VideoCodecPreference

class StreamCategoryMatcherTest {

    @Test
    fun `deduplicates PUBG and Counter-Strike across platforms case-insensitively`() {
        assertEquals(
            StreamCategoryMatcher.canonicalKey("PUBG: BATTLEGROUNDS"),
            StreamCategoryMatcher.canonicalKey("PUBG: Battlegrounds"),
        )
        assertEquals(
            StreamCategoryMatcher.canonicalKey("PUBG"),
            StreamCategoryMatcher.canonicalKey("PUBG: BATTLEGROUNDS"),
        )
        assertEquals("PUBG: Battlegrounds", StreamCategoryMatcher.displayLabel("PUBG: BATTLEGROUNDS"))
        assertEquals("PUBG: Battlegrounds", StreamCategoryMatcher.displayLabel("PUBG: Battlegrounds"))

        assertEquals(
            StreamCategoryMatcher.canonicalKey("Counter-Strike"),
            StreamCategoryMatcher.canonicalKey("Counter-Strike 2"),
        )
        assertEquals("Counter-Strike 2", StreamCategoryMatcher.displayLabel("Counter-Strike"))
        assertEquals("Counter-Strike 2", StreamCategoryMatcher.displayLabel("CS2"))
    }

    @Test
    fun `resolves cross-platform aliases and normalizes unknown all-caps titles safely`() {
        val expectedLabels = mapOf(
            "VALORANT" to "Valorant",
            "валорант" to "Valorant",
            "APEX LEGENDS" to "Apex Legends",
            "Rust" to "Rust",
            "раст" to "Rust",
            "Path of Exile 2" to "Path of Exile 2",
            "poe2" to "Path of Exile 2",
            "DEADLOCK" to "Deadlock",
            "World of Warcraft" to "World of Warcraft",
            "wow" to "World of Warcraft",
            "Hearthstone" to "Hearthstone",
            "FORTNITE" to "Fortnite",
            "FC 25" to "EA Sports FC 25",
            "EA Sports FC 25" to "EA Sports FC 25",
            "Stalker 2" to "S.T.A.L.K.E.R. 2",
            "S.T.A.L.K.E.R. 2: Heart of Chornobyl" to "S.T.A.L.K.E.R. 2",
        )
        expectedLabels.forEach { (raw, expected) ->
            assertEquals("Failed for '$raw'", expected, StreamCategoryMatcher.displayLabel(raw))
        }

        // Unknown all-caps games become readable Title Case while short acronyms stay uppercase
        assertEquals("Elden Ring", StreamCategoryMatcher.displayLabel("ELDEN RING"))
        assertEquals("NBA 2K25", StreamCategoryMatcher.displayLabel("NBA 2K25"))
        assertTrue(StreamCategoryMatcher.matches("S.T.A.L.K.E.R. 2: Heart of Chornobyl", "сталкер 2"))
    }

    @Test
    fun `v130 domain models and settings defaults preserve full backward compatibility`() {
        val settings = AppSettings()
        assertEquals(PreferredVideoQuality.AUTO, settings.preferredVideoQuality)
        assertEquals(VideoCodecPreference.AUTO, settings.videoCodecPreference)
        assertEquals(HlsRelayScope.TWITCH_ONLY, settings.customHlsRelayScope)
        assertTrue(settings.customHlsRelayEnabled)
        assertEquals(ChatPanelPosition.RIGHT, settings.chatPosition)
        assertEquals(380, settings.chatWidthDp)
        assertEquals(HomeSortMode.MIX, settings.homeSortMode)
        assertEquals(0L, settings.lastOtaCheckEpochMs)
        assertTrue(settings.recentSearchQueries.isEmpty())
        assertTrue(DnsOverHttpsMode.entries.contains(DnsOverHttpsMode.QUAD9))
        assertTrue(AdBreakBehavior.entries.contains(AdBreakBehavior.DIM_VIDEO_AND_MUTE))

        val category = CategoryInfo(
            id = "dota-2",
            name = "Dota 2",
            displayName = "Dota 2",
            viewerCount = 45_000,
            platforms = setOf(Platform.TWITCH, Platform.VK_VIDEO),
        )
        val catPage = CategoryPage(categories = listOf(category), nextCursor = "c2")
        val streamPage = StreamPage(streams = emptyList(), nextCursor = null)
        val relaySource = PlaybackSource(
            url = "https://relay.example.com/hls/twitch/stray228.m3u8",
            protocol = StreamProtocol.HLS,
            qualityLabel = "Custom HLS Relay",
            isUserRelay = true,
            authStatusNote = "Turbo active",
        )

        assertEquals("c2", catPage.nextCursor)
        assertTrue(streamPage.streams.isEmpty())
        assertTrue(relaySource.isUserRelay)
        assertEquals("Turbo active", relaySource.authStatusNote)
    }
}
