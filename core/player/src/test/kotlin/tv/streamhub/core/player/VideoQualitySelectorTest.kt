package tv.streamhub.core.player

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.PreferredVideoQuality

class VideoQualitySelectorTest {

    @Test
    fun `accepts FORMAT_HANDLED and FORMAT_EXCEEDS_CAPABILITIES and extracts codec labels`() {
        assertTrue(VideoQualitySelector.isFormatSupportAcceptable(C.FORMAT_HANDLED))
        assertTrue(VideoQualitySelector.isFormatSupportAcceptable(C.FORMAT_EXCEEDS_CAPABILITIES))
        assertFalse(VideoQualitySelector.isFormatSupportAcceptable(C.FORMAT_UNSUPPORTED_SUBTYPE))
        assertFalse(VideoQualitySelector.isFormatSupportAcceptable(C.FORMAT_UNSUPPORTED_TYPE))
        assertFalse(VideoQualitySelector.isFormatSupportAcceptable(C.FORMAT_UNSUPPORTED_DRM))

        assertEquals("AV1", VideoQualitySelector.resolveCodecLabel("av01.0.12M.08,mp4a.40.2", "video/mp2t"))
        assertEquals("HEVC", VideoQualitySelector.resolveCodecLabel("hvc1.1.6.L153.B0,mp4a.40.2", null))
        assertEquals("HEVC", VideoQualitySelector.resolveCodecLabel("hev1.1.6.L150.B0", "video/hevc"))
        assertEquals("VP9", VideoQualitySelector.resolveCodecLabel("vp09.00.50.08", "video/x-vnd.on2.vp9"))
        assertEquals("H.264", VideoQualitySelector.resolveCodecLabel("avc1.64002A,mp4a.40.2", "video/avc"))
        assertNull(VideoQualitySelector.resolveCodecLabel("mp4a.40.2", "audio/mp4a-latm"))
    }

    @Test
    fun `formats 4K, 2K, 1080p labels with codec tags and exceedsCapabilities warning`() {
        assertEquals(
            "4K 2160p60 • HEVC",
            VideoQualitySelector.formatQualityLabel(2160, fpsBucket = 60, codecLabel = "HEVC"),
        )
        assertEquals(
            "4K 2160p60 • HEVC ⚠",
            VideoQualitySelector.formatQualityLabel(
                heightPx = 2160,
                fpsBucket = 60,
                codecLabel = "HEVC",
                exceedsCapabilities = true,
            ),
        )
        assertEquals(
            "2K 1440p60 • AV1",
            VideoQualitySelector.formatQualityLabel(1440, fpsBucket = 60, codecLabel = "AV1"),
        )
        assertEquals(
            "1080p60",
            VideoQualitySelector.formatQualityLabel(1080, fpsBucket = 60, codecLabel = "H.264"),
        )
        assertEquals(
            "720p",
            VideoQualitySelector.formatQualityLabel(720, fpsBucket = null, codecLabel = null),
        )
    }

    @Test
    fun `buildQualityOptions preserves 2K and 4K multi-codec options and selects best match for preference`() {
        val candidates = listOf(
            VideoTrackCandidate(0, 0, 2160, 60f, 18_000_000, codecLabel = "HEVC", exceedsCapabilities = true),
            VideoTrackCandidate(0, 1, 1440, 60f, 9_000_000, codecLabel = "AV1", exceedsCapabilities = false),
            VideoTrackCandidate(0, 2, 1440, 60f, 11_000_000, codecLabel = "HEVC", exceedsCapabilities = false),
            VideoTrackCandidate(0, 3, 1080, 60f, 6_000_000, codecLabel = "H.264", exceedsCapabilities = false),
            VideoTrackCandidate(0, 4, 720, 60f, 3_500_000, codecLabel = "H.264", exceedsCapabilities = false),
        )

        val options = VideoQualitySelector.buildQualityOptions(candidates)
        assertEquals(6, options.size)
        assertEquals(VideoQualityOption.AUTO_ID, options[0].id)
        assertEquals("4K 2160p60 • HEVC ⚠", options[1].label)
        assertTrue(options[1].exceedsCapabilities)
        // AV1 ranks above HEVC at 1440p60 even with lower bitrate
        assertEquals("2K 1440p60 • AV1", options[2].label)
        assertEquals("2K 1440p60 • HEVC", options[3].label)
        assertEquals("1080p60", options[4].label)
        assertEquals("720p60", options[5].label)

        assertEquals(
            VideoQualityOption.AUTO_ID,
            VideoQualitySelector.selectBestOption(options, PreferredVideoQuality.AUTO).id,
        )
        assertEquals(
            options[1].id,
            VideoQualitySelector.selectBestOption(options, PreferredVideoQuality.MAX_AVAILABLE).id,
        )
        assertEquals(
            options[1].id,
            VideoQualitySelector.selectBestOption(options, PreferredVideoQuality.CAP_2160P).id,
        )
        assertEquals(
            options[2].id,
            VideoQualitySelector.selectBestOption(options, PreferredVideoQuality.CAP_1440P).id,
        )
        assertEquals(
            options[4].id,
            VideoQualitySelector.selectBestOption(options, PreferredVideoQuality.CAP_1080P).id,
        )
        assertEquals(
            options[5].id,
            VideoQualitySelector.selectBestOption(options, PreferredVideoQuality.CAP_720P).id,
        )

        // LOW_RAM_1_5GB defaults to 1080p auto-cap while BALANCED is uncapped for 2K/4K
        assertEquals(
            1080,
            resolveAutoModeHeightCap(
                maxHeightCap = null,
                preferredQuality = PreferredVideoQuality.AUTO,
                bufferProfile = PlayerBufferProfile.LOW_RAM_1_5GB,
            ),
        )
        assertNull(
            resolveAutoModeHeightCap(
                maxHeightCap = null,
                preferredQuality = PreferredVideoQuality.AUTO,
                bufferProfile = PlayerBufferProfile.BALANCED,
            ),
        )
    }
}
