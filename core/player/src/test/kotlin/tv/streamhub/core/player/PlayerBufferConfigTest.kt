package tv.streamhub.core.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.PlayerBufferProfile

class PlayerBufferConfigTest {

    @Test
    fun `live profiles disable backBufferMs and low ram profile enforces 12 MB targetBufferBytes`() {
        val lowRam = PlayerBufferConfig.parametersFor(PlayerBufferProfile.LOW_RAM_1_5GB)
        val balanced = PlayerBufferConfig.parametersFor(PlayerBufferProfile.BALANCED)
        val lowLatency = PlayerBufferConfig.parametersFor(PlayerBufferProfile.LOW_LATENCY)

        assertTrue(lowRam.maxBufferMs < balanced.maxBufferMs)
        assertTrue(lowRam.minBufferMs < lowRam.maxBufferMs)

        assertEquals(0, lowRam.backBufferMs)
        assertEquals(0, balanced.backBufferMs)
        assertEquals(0, lowLatency.backBufferMs)

        assertEquals(12 * 1024 * 1024, lowRam.targetBufferBytes)
        assertEquals(C.LENGTH_UNSET, balanced.targetBufferBytes)
        assertEquals(C.LENGTH_UNSET, lowLatency.targetBufferBytes)
    }

    @Test
    fun `quality label formats height, optional fpsBucket, and optional bitrate`() {
        assertEquals("1080p (6000 kbps)", StreamPlayerController.formatQualityLabel(1080, 6000))
        assertEquals("1080p60 (6000 kbps)", StreamPlayerController.formatQualityLabel(1080, 6000, fpsBucket = 60))
        assertEquals("1080p30 (3500 kbps)", StreamPlayerController.formatQualityLabel(1080, 3500, fpsBucket = 30))
        assertEquals("720p60", StreamPlayerController.formatQualityLabel(720, 0, fpsBucket = 60))
        assertEquals("720p", StreamPlayerController.formatQualityLabel(720, 0, fpsBucket = null))
    }

    @Test
    fun `buildQualityOptions differentiates 1080p60 vs 1080p30 and preserves exact group and track indices`() {
        val candidates = listOf(
            VideoTrackCandidate(groupIndex = 0, trackIndex = 0, heightPx = 1080, frameRate = 59.94f, bitrateBps = 6_000_000),
            VideoTrackCandidate(groupIndex = 0, trackIndex = 1, heightPx = 1080, frameRate = 30.0f, bitrateBps = 3_500_000),
            VideoTrackCandidate(groupIndex = 0, trackIndex = 2, heightPx = 720, frameRate = 60.0f, bitrateBps = 4_500_000),
            VideoTrackCandidate(groupIndex = 0, trackIndex = 3, heightPx = 720, frameRate = -1f, bitrateBps = 2_500_000),
        )

        val options = StreamPlayerController.buildQualityOptions(candidates)

        assertEquals(5, options.size)
        assertEquals(VideoQualityOption.AUTO_ID, options[0].id)

        assertEquals("1080p60 (6000 kbps)", options[1].label)
        assertEquals(1080, options[1].maxHeightPx)
        assertEquals(60, options[1].fpsBucket)
        assertEquals(0, options[1].groupIndex)
        assertEquals(0, options[1].trackIndex)

        assertEquals("1080p30 (3500 kbps)", options[2].label)
        assertEquals(1080, options[2].maxHeightPx)
        assertEquals(30, options[2].fpsBucket)
        assertEquals(0, options[2].groupIndex)
        assertEquals(1, options[2].trackIndex)

        assertEquals("720p60 (4500 kbps)", options[3].label)
        assertEquals(60, options[3].fpsBucket)
        assertEquals(2, options[3].trackIndex)

        assertEquals("720p (2500 kbps)", options[4].label)
        assertEquals(null, options[4].fpsBucket)
        assertEquals(3, options[4].trackIndex)
    }
}
