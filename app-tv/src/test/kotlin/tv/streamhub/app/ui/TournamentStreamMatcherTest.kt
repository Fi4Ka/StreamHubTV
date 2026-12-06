package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo

class TournamentStreamMatcherTest {

    @Test
    fun `matches parallel casts of same tournament across Twitch, Kick, and VK by title tokens and canonical game`() {
        val candidates = listOf(
            stream(Platform.TWITCH, "pgl", "Counter-Strike", "PGL Major Singapore G2 vs Spirit BO3", 55_000),
            stream(Platform.KICK, "inkmate666", "Counter-Strike 2", "Spirit vs G2 (bo3) | PGL Major", 3_500),
            stream(Platform.VK_VIDEO, "vk_cs", "Counter-Strike 2", "Финал PGL Major Spirit vs G2", 4_200),
            stream(Platform.TWITCH, "random_cs", "Counter-Strike", "FACEIT solo queue chill", 1_200),
            stream(Platform.TWITCH, "dota_guy", "Dota 2", "DreamLeague OG vs Aurora", 20_000),
        )

        val matches = TournamentStreamMatcher.findMatchingCasts(
            primaryCompositeKey = "TWITCH:pgl",
            primaryCategory = "Counter-Strike",
            primaryTitle = "PGL Major Singapore G2 vs Spirit BO3",
            candidates = candidates,
        )

        assertEquals(3, matches.size)
        assertTrue(matches[0].stream.channel.slug in setOf("inkmate666", "vk_cs"))
        assertTrue(matches[0].sharedTags.contains("spirit"))
        assertTrue(matches[0].sharedTags.contains("pgl"))
        assertEquals("random_cs", matches.last().stream.channel.slug)
    }

    private fun stream(
        platform: Platform,
        slug: String,
        category: String,
        title: String,
        viewers: Int,
    ): StreamInfo = StreamInfo(
        channel = Channel(id = slug, platform = platform, slug = slug, displayName = slug, isLive = true),
        title = title,
        categoryName = category,
        viewerCount = viewers,
    )
}
