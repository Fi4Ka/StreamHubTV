package tv.streamhub.feature.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile

class CompactPassportCodecTest {

    @Test
    fun `encode and decode roundtrips 30 multi-platform channels compactly for QR`() {
        val favorites = (1..30).map { idx ->
            val platform = Platform.entries[idx % Platform.entries.size]
            FavoriteChannel(
                platform = platform,
                channelId = "streamer_$idx",
                slug = "streamer_$idx",
                displayName = "Streamer $idx",
            )
        }
        val settings = AppSettings(
            bufferProfile = PlayerBufferProfile.LOW_LATENCY,
            emotePerformanceMode = EmotePerformanceMode.STATIC,
            chatDisplayMode = ChatDisplayMode.SIDEBAR,
        )

        val encoded = CompactPassportCodec.encode(favorites, settings)
        assertTrue("Expected SHP1: prefix", encoded.startsWith("SHP1:"))
        assertTrue("Expected compact QR string (< 1200 chars), got ${encoded.length}", encoded.length < 1200)

        val decoded = CompactPassportCodec.decode(encoded)
        assertEquals(30, decoded.favorites.size)
        assertEquals(PlayerBufferProfile.LOW_LATENCY, decoded.bufferProfile)
        assertEquals(EmotePerformanceMode.STATIC, decoded.emotePerformanceMode)
        assertEquals(ChatDisplayMode.SIDEBAR, decoded.chatDisplayMode)
        assertEquals("streamer_1", decoded.favorites.first().slug)
        assertEquals("Streamer 30", decoded.favorites.last().displayName)

        val qr = CompactPassportCodec.generateQrMatrix(favorites.take(10), settings)
        assertTrue(qr.size >= 21)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects unknown prefix`() {
        CompactPassportCodec.decode("INVALID:abc123")
    }

    @Test(expected = IllegalArgumentException::class)
    fun `decode rejects corrupted compressed payload`() {
        CompactPassportCodec.decode("SHP1:not_valid_zlib_payload_12345")
    }
}
