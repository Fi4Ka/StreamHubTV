package tv.streamhub.app.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform

class DeepLinkParserTest {

    @Test
    fun `buildWatchUri and parseChannel roundtrip across all platforms`() {
        val vkChannel = Channel(
            id = "c_a_k_e",
            platform = Platform.VK_VIDEO,
            slug = "c_a_k_e",
            displayName = "CAKE Live",
            isLive = true,
        )
        val uri = DeepLinkParser.buildWatchUri(vkChannel)
        val parsed = DeepLinkParser.parseChannel(uri)

        assertNotNull(parsed)
        assertEquals(Platform.VK_VIDEO, parsed?.platform)
        assertEquals("c_a_k_e", parsed?.slug)
        assertEquals("CAKE Live", parsed?.displayName)
    }

    @Test
    fun `parseChannel accepts platform aliases and open host`() {
        val ttv = DeepLinkParser.parseChannel("streamhub://open/ttv/shroud?name=Shroud")
        assertEquals(Platform.TWITCH, ttv?.platform)
        assertEquals("shroud", ttv?.slug)
        assertEquals("Shroud", ttv?.displayName)

        val kick = DeepLinkParser.parseChannel("streamhub://watch/kick/xqc")
        assertEquals(Platform.KICK, kick?.platform)
        assertEquals("xqc", kick?.slug)
        assertEquals("xqc", kick?.displayName)
    }

    @Test
    fun `parseChannel rejects invalid schemes, hosts, and unsafe slugs`() {
        assertNull(DeepLinkParser.parseChannel(null))
        assertNull(DeepLinkParser.parseChannel(""))
        assertNull(DeepLinkParser.parseChannel("https://twitch.tv/shroud"))
        assertNull(DeepLinkParser.parseChannel("streamhub://evil/twitch/shroud"))
        assertNull(DeepLinkParser.parseChannel("streamhub://watch/unknown/shroud"))
        assertNull(DeepLinkParser.parseChannel("streamhub://watch/twitch/..%2Fetc"))
        assertNull(DeepLinkParser.parseChannel("streamhub://watch/twitch/"))
    }
}
