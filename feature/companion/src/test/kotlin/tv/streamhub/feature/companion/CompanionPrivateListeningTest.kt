package tv.streamhub.feature.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionPrivateListeningTest {

    @Test
    fun `rewrites relative and attribute HLS URIs into SSRF-safe whitelisted proxy keys`() {
        val registry = PrivateListeningProxyRegistry()
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="audio",URI="audio/index.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1280000
            720p/playlist.m3u8
            http://insecure.example.com/blocked.ts
        """.trimIndent()

        val rewritten = registry.rewriteHlsPlaylist(
            rawPlaylist = master,
            baseUrl = "https://cdn.example.com/live/channel/master.m3u8",
            headers = mapOf("Referer" to "https://twitch.tv/"),
            pin = "123456",
        )

        assertTrue(rewritten.contains("/api/private-listening/seg?k=s1&pin=123456"))
        assertTrue(rewritten.contains("/api/private-listening/seg?k=s2&pin=123456"))
        assertFalse(rewritten.contains("s3"))

        val audioTarget = registry.resolve("s1")
        assertNotNull(audioTarget)
        assertEquals("https://cdn.example.com/live/channel/audio/index.m3u8", audioTarget?.url)

        val videoTarget = registry.resolve("s2")
        assertEquals("https://cdn.example.com/live/channel/720p/playlist.m3u8", videoTarget?.url)

        assertNull(registry.resolve("unknown_key"))
        assertNull(registry.register("http://192.168.1.1/secret", emptyMap()))
        assertNull(registry.register("https://127.0.0.1:8765/api/state", emptyMap()))
        assertNull(registry.register("https://192.168.1.1/admin", emptyMap()))
        assertNull(registry.register("https://169.254.169.254/latest/meta-data", emptyMap()))
        assertNull(registry.register("https://localhost/secret", emptyMap()))

        val crossOriginKey = registry.register(
            url = "https://other-cdn.example.net/seg.ts",
            headers = mapOf("Authorization" to "Bearer secret"),
            originHost = "cdn.example.com",
        )
        assertNotNull(crossOriginKey)
        assertTrue(registry.resolve(crossOriginKey)?.headers?.isEmpty() == true)
    }

    private fun assertEquals(expected: String, actual: String?) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
