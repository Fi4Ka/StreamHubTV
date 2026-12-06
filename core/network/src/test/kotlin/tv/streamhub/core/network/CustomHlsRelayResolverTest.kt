package tv.streamhub.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamProtocol

class CustomHlsRelayResolverTest {

    @Test
    fun `accepts HTTPS and private LAN HTTP templates and expands placeholders safely`() {
        val httpsSource = CustomHlsRelayResolver.buildRelayPlaybackSource(
            rawTemplate = "https://relay.example.com/hls/{platform}/{channel}.m3u8",
            platform = Platform.TWITCH,
            channelSlug = "Shroud",
        )
        assertNotNull(httpsSource)
        assertEquals("https://relay.example.com/hls/twitch/shroud.m3u8", httpsSource?.url)
        assertEquals(StreamProtocol.HLS, httpsSource?.protocol)
        assertTrue(httpsSource!!.headers.isEmpty())

        val lanSource = CustomHlsRelayResolver.buildRelayPlaybackSource(
            rawTemplate = "http://192.168.1.25:8080/live",
            platform = Platform.KICK,
            channelSlug = "xqc",
        )
        assertEquals("http://192.168.1.25:8080/live/kick/xqc.m3u8", lanSource?.url)
    }

    @Test
    fun `rejects public cleartext HTTP, embedded credentials, and unsafe channel slugs`() {
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("http://public-proxy.example.com/{channel}.m3u8"))
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("http://192.168.evil.com/{channel}.m3u8"))
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("http://10.evil.com/{channel}.m3u8"))
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("http://192.168.999.1/{channel}.m3u8"))
        assertNotNull(CustomHlsRelayResolver.validateTemplateOrNull("http://relay.local:8080/{channel}.m3u8"))
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("https://user:pass@relay.example.com/{channel}.m3u8"))
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("http://127.0.0.1:8765/{channel}.m3u8"))
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("http://localhost:8765/{channel}.m3u8"))
        assertNull(CustomHlsRelayResolver.validateTemplateOrNull("ftp://relay.example.com/{channel}.m3u8"))
        assertNull(
            CustomHlsRelayResolver.buildRelayPlaybackSource(
                rawTemplate = "https://relay.example.com/{channel}.m3u8",
                platform = Platform.TWITCH,
                channelSlug = "..",
            ),
        )
        assertNull(
            CustomHlsRelayResolver.buildRelayPlaybackSource(
                rawTemplate = "https://relay.example.com/{channel}.m3u8",
                platform = Platform.TWITCH,
                channelSlug = "../etc/passwd",
            ),
        )
    }
}
