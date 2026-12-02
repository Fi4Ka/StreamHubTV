package tv.streamhub.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.PlayerBufferProfile

class PlayerBufferConfigTest {

    @Test
    fun `low ram profile uses smaller max buffer than balanced`() {
        val lowRam = PlayerBufferConfig.parametersFor(PlayerBufferProfile.LOW_RAM_1_5GB)
        val balanced = PlayerBufferConfig.parametersFor(PlayerBufferProfile.BALANCED)

        assertTrue(lowRam.maxBufferMs < balanced.maxBufferMs)
        assertTrue(lowRam.minBufferMs < lowRam.maxBufferMs)
        assertTrue(lowRam.backBufferMs < balanced.backBufferMs)
    }

    @Test
    fun `quality label formats height and optional bitrate`() {
        assertEquals("1080p (6000 kbps)", StreamPlayerController.formatQualityLabel(1080, 6000))
        assertEquals("720p", StreamPlayerController.formatQualityLabel(720, 0))
    }
}
