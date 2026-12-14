package tv.streamhub.feature.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class ChannelUrlParserTest {

    @Test
    fun `parses vk video live urls across all supported domains`() {
        val vkVideo = ChannelUrlParser.parse("https://live.vkvideo.ru/Kuplinov/")
        assertEquals(ParsedChannelInput(Platform.VK_VIDEO, "kuplinov", "Kuplinov"), vkVideo)

        val vkPlay = ChannelUrlParser.parse("http://www.live.vkplay.ru/jesusavgn?utm_source=share")
        assertEquals(ParsedChannelInput(Platform.VK_VIDEO, "jesusavgn", "jesusavgn"), vkPlay)

        val vkPlayShort = ChannelUrlParser.parse("vkplay.live/Streamer_One/clips#top")
        assertEquals(ParsedChannelInput(Platform.VK_VIDEO, "streamer_one", "Streamer_One"), vkPlayShort)
    }

    @Test
    fun `parses twitch and kick urls with or without scheme and www`() {
        val twitch = ChannelUrlParser.parse("https://www.twitch.tv/Bratishkinoff/?sr=a")
        assertEquals(ParsedChannelInput(Platform.TWITCH, "bratishkinoff", "Bratishkinoff"), twitch)

        val mobileTwitch = ChannelUrlParser.parse("m.twitch.tv/nix")
        assertEquals(ParsedChannelInput(Platform.TWITCH, "nix", "nix"), mobileTwitch)

        val kick = ChannelUrlParser.parse("kick.com/xQc/")
        assertEquals(ParsedChannelInput(Platform.KICK, "xqc", "xQc"), kick)
    }

    @Test
    fun `parses bare nicknames with default platform`() {
        val withAt = ChannelUrlParser.parse("  @MyStreamer_99  ", defaultPlatform = Platform.TWITCH)
        assertNotNull(withAt)
        assertEquals(Platform.TWITCH, withAt?.platform)
        assertEquals("mystreamer_99", withAt?.slug)
        assertEquals("MyStreamer_99", withAt?.displayName)

        val plain = ChannelUrlParser.parse("silvername", defaultPlatform = Platform.VK_VIDEO)
        assertEquals(ParsedChannelInput(Platform.VK_VIDEO, "silvername", "silvername"), plain)

        val dottedBare = ChannelUrlParser.parse("Ivan.TV", defaultPlatform = Platform.TWITCH)
        assertEquals(ParsedChannelInput(Platform.TWITCH, "ivan.tv", "Ivan.TV"), dottedBare)

        val dottedWithAt = ChannelUrlParser.parse("@Ivan.TV", defaultPlatform = Platform.KICK)
        assertEquals(ParsedChannelInput(Platform.KICK, "ivan.tv", "Ivan.TV"), dottedWithAt)
    }

    @Test
    fun `rejects reserved service paths across platforms so non-channel links never create fake channels`() {
        val reservedPaths = listOf(
            "videos",
            "directory",
            "clips",
            "settings",
            "downloads",
            "jobs",
            "subscriptions",
            "wallet",
            "inventory",
            "drops",
            "categories",
            "browse",
            "following",
            "p",
            "u",
        )
        for (segment in reservedPaths) {
            val twitchUrl = "https://www.twitch.tv/$segment/23456789"
            assertNull("Expected null for twitch /$segment", ChannelUrlParser.parse(twitchUrl))
            assertNull("Expected null for kick /$segment", ChannelUrlParser.parse("https://kick.com/$segment"))
            assertNull("Expected null for vk /$segment", ChannelUrlParser.parse("https://live.vkvideo.ru/$segment/all"))
        }
    }

    @Test
    fun `rejects blank unsupported domains and empty path urls`() {
        assertNull(ChannelUrlParser.parse("   "))
        assertNull(ChannelUrlParser.parse("https://youtube.com/watch?v=123"))
        assertNull(ChannelUrlParser.parse("https://twitch.tv/"))
        assertNull(ChannelUrlParser.parse("live.vkvideo.ru"))
        assertNull(ChannelUrlParser.parse("www.twitch.tv"))
        assertNull(ChannelUrlParser.parse("kick.com"))
        assertNull(ChannelUrlParser.parse("vkplay.live"))
        assertNull(ChannelUrlParser.parse("ftp://twitch.tv/streamer"))
        assertNull(ChannelUrlParser.parse("two words"))
    }
}
