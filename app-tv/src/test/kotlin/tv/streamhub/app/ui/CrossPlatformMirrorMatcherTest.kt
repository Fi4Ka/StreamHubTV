package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo

class CrossPlatformMirrorMatcherTest {

    @Test
    fun `normalizeStreamerHandle strips common platform suffixes cleanly`() {
        assertEquals("stray228", CrossPlatformMirrorMatcher.normalizeStreamerHandle("Stray228"))
        assertEquals("recrent", CrossPlatformMirrorMatcher.normalizeStreamerHandle("recrent_vk"))
        assertEquals("bratishkinoff", CrossPlatformMirrorMatcher.normalizeStreamerHandle("bratishkinoff_tv"))
        assertEquals("buster", CrossPlatformMirrorMatcher.normalizeStreamerHandle("buster_official_live"))
    }

    @Test
    fun `finds exact and suffixed VK or Kick mirrors without false positives`() {
        val twitchChannel = Channel(
            id = "recrent",
            platform = Platform.TWITCH,
            slug = "recrent",
            displayName = "Recrent",
            isLive = true,
        )
        val candidates = listOf(
            stream(Platform.VK_VIDEO, "recrent_vk", "Recrent", "Call of Duty: Warzone", "Warzone solo", 4_200),
            stream(Platform.KICK, "recrent", "Recrent", "Call of Duty: Warzone", "Warzone solo", 2_000),
            stream(Platform.VK_VIDEO, "unrelated_streamer", "Other", "Dota 2", "Ranked", 10_000),
        )

        val matched = CrossPlatformMirrorMatcher.findMirrorInCandidates(
            twitchChannel = twitchChannel,
            twitchCategory = "Call of Duty: Warzone",
            twitchTitle = "Warzone solo",
            candidates = candidates,
        )

        assertNotNull(matched)
        assertEquals(Platform.VK_VIDEO, matched!!.channel.platform)
        assertEquals("recrent_vk", matched.channel.slug)
    }

    @Test
    fun `rejects unrelated streamers even in the same category`() {
        val twitchChannel = Channel(
            id = "stray228",
            platform = Platform.TWITCH,
            slug = "stray228",
            displayName = "Stray228",
            isLive = true,
        )
        val candidates = listOf(
            stream(Platform.VK_VIDEO, "ns_dota", "NS", "Dota 2", "Dota 2 Tournament", 9_000),
            stream(Platform.KICK, "silvername", "SilverName", "Dota 2", "Dota 2", 3_000),
        )

        val matched = CrossPlatformMirrorMatcher.findMirrorInCandidates(
            twitchChannel = twitchChannel,
            twitchCategory = "Dota 2",
            twitchTitle = "Dota 2 Tournament",
            candidates = candidates,
        )

        assertNull(matched)
    }

    @Test
    fun `findLiveMirrorChannel ignores offline channels and matches live VK mirror`() {
        val twitchChannel = Channel(
            id = "stray228",
            platform = Platform.TWITCH,
            slug = "stray228",
            displayName = "Stray228",
            isLive = true,
        )
        val offlineMatch = Channel(
            id = "stray228",
            platform = Platform.VK_VIDEO,
            slug = "stray228",
            displayName = "Stray228",
            isLive = false,
        )
        val liveMatch = Channel(
            id = "stray228_live",
            platform = Platform.VK_VIDEO,
            slug = "stray228_live",
            displayName = "Stray228",
            isLive = true,
        )

        assertNull(CrossPlatformMirrorMatcher.findLiveMirrorChannel(twitchChannel, listOf(offlineMatch)))
        val found = CrossPlatformMirrorMatcher.findLiveMirrorChannel(twitchChannel, listOf(offlineMatch, liveMatch))
        assertEquals("stray228_live", found?.slug)
    }

    @Test
    fun `MirrorLookupCache expires entries after TTL`() {
        val cache = MirrorLookupCache(ttlMs = 60_000L)
        val mirror = stream(Platform.VK_VIDEO, "stray228", "Stray228", "Dota 2", "Live", 5_000)

        cache.put("TWITCH:stray228", mirror, nowEpochMs = 1_000L)
        val (hitFresh, valFresh) = cache.getIfFresh("TWITCH:stray228", nowEpochMs = 30_000L)
        assertTrue(hitFresh)
        assertEquals(mirror, valFresh)

        val (hitExpired, valExpired) = cache.getIfFresh("TWITCH:stray228", nowEpochMs = 70_000L)
        assertFalse(hitExpired)
        assertNull(valExpired)
    }

    private fun stream(
        platform: Platform,
        slug: String,
        displayName: String,
        category: String,
        title: String,
        viewers: Int,
    ): StreamInfo = StreamInfo(
        channel = Channel(
            id = slug,
            platform = platform,
            slug = slug,
            displayName = displayName,
            isLive = true,
        ),
        title = title,
        categoryName = category,
        viewerCount = viewers,
    )
}
