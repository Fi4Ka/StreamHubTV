package tv.streamhub.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamProtocol

class PlayerBufferConfigTest {

    @Test
    fun `profiles enforce 2GB 4K-safe RAM ceilings, live backBufferMs, and initial bitrate estimates`() {
        val lowRam = PlayerBufferConfig.parametersFor(PlayerBufferProfile.LOW_RAM_1_5GB)
        val balanced = PlayerBufferConfig.parametersFor(PlayerBufferProfile.BALANCED)
        val lowLatency = PlayerBufferConfig.parametersFor(PlayerBufferProfile.LOW_LATENCY)

        assertTrue(lowRam.maxBufferMs < balanced.maxBufferMs)
        assertTrue(lowRam.minBufferMs < lowRam.maxBufferMs)
        assertEquals(20_000, balanced.maxBufferMs)

        assertEquals(12_000, lowRam.backBufferMs)
        assertEquals(30_000, balanced.backBufferMs)
        assertEquals(8_000, lowLatency.backBufferMs)

        assertEquals(20 * 1024 * 1024, lowRam.targetBufferBytes)
        assertEquals(36 * 1024 * 1024, balanced.targetBufferBytes)
        assertEquals(16 * 1024 * 1024, lowLatency.targetBufferBytes)

        assertEquals(6_000_000L, PlayerBufferConfig.initialBitrateEstimateBpsFor(PlayerBufferProfile.LOW_RAM_1_5GB))
        assertEquals(12_000_000L, PlayerBufferConfig.initialBitrateEstimateBpsFor(PlayerBufferProfile.BALANCED))
        assertEquals(12_000_000L, PlayerBufferConfig.initialBitrateEstimateBpsFor(PlayerBufferProfile.LOW_LATENCY))
    }

    @Test
    fun `isUserRelay stays first even in LOW_LATENCY profile and VOD fallback preserves currentPosition`() {
        val directLowLatency = PlaybackSource(
            url = "https://usher.ttvnw.net/api/channel/hls/streamer.m3u8",
            protocol = StreamProtocol.HLS,
            qualityLabel = "Auto (Twitch HLS)",
            isLowLatency = true,
            isUserRelay = false,
        )
        val userRelay = PlaybackSource(
            url = "https://relay.example.com/hls/twitch/streamer.m3u8",
            protocol = StreamProtocol.HLS,
            qualityLabel = "Custom HLS Relay",
            isLowLatency = false,
            isUserRelay = true,
        )

        val sortedLowLatency = StreamPlayerController.sortPlaybackSources(
            playbackSources = listOf(directLowLatency, userRelay),
            isLive = true,
            bufferProfile = PlayerBufferProfile.LOW_LATENCY,
        )
        assertEquals(listOf(userRelay, directLowLatency), sortedLowLatency)

        // VOD fallback keeps currentPositionMs (45 min) rather than resetting to initialStartPositionMs (2 min)
        assertEquals(
            2_700_000L,
            StreamPlayerController.resolveVodResumePositionMs(
                currentPositionMs = 2_700_000L,
                initialStartPositionMs = 120_000L,
            ),
        )
        assertEquals(
            120_000L,
            StreamPlayerController.resolveVodResumePositionMs(
                currentPositionMs = 0L,
                initialStartPositionMs = 120_000L,
            ),
        )
    }

    @Test
    fun `buildQualityOptions differentiates 1080p60 vs 1080p30 and preserves exact group and track indices`() {
        val candidates = listOf(
            VideoTrackCandidate(groupIndex = 0, trackIndex = 0, heightPx = 1080, frameRate = 59.94f, bitrateBps = 6_000_000),
            VideoTrackCandidate(groupIndex = 0, trackIndex = 1, heightPx = 1080, frameRate = 30.0f, bitrateBps = 3_500_000),
            VideoTrackCandidate(groupIndex = 0, trackIndex = 2, heightPx = 720, frameRate = 60.0f, bitrateBps = 4_500_000),
            VideoTrackCandidate(groupIndex = 0, trackIndex = 3, heightPx = 720, frameRate = -1f, bitrateBps = 2_500_000),
        )

        val options = VideoQualitySelector.buildQualityOptions(candidates)

        assertEquals(5, options.size)
        assertEquals(VideoQualityOption.AUTO_ID, options[0].id)

        assertEquals("1080p60", options[1].label)
        assertEquals(1080, options[1].maxHeightPx)
        assertEquals(60, options[1].fpsBucket)
        assertEquals(6000, options[1].bitrateKbps)
        assertEquals(0, options[1].groupIndex)
        assertEquals(0, options[1].trackIndex)

        assertEquals("1080p30", options[2].label)
        assertEquals(1080, options[2].maxHeightPx)
        assertEquals(30, options[2].fpsBucket)
        assertEquals(0, options[2].groupIndex)
        assertEquals(1, options[2].trackIndex)

        assertEquals("720p60", options[3].label)
        assertEquals(60, options[3].fpsBucket)
        assertEquals(2, options[3].trackIndex)

        assertEquals("720p", options[4].label)
        assertEquals(null, options[4].fpsBucket)
        assertEquals(3, options[4].trackIndex)
    }

    @Test
    fun `matchSavedManualOption preserves manual quality across reconnect track reindexing`() {
        val saved = VideoQualityOption(
            id = "v_1080_60_g0_t0",
            label = "1080p60",
            maxHeightPx = 1080,
            fpsBucket = 60,
            groupIndex = 0,
            trackIndex = 0,
            codecLabel = VideoQualitySelector.CODEC_H264,
        )

        // While reconnecting (Tracks.EMPTY -> only Auto exists), returns null so controller keeps saved option
        assertNull(VideoQualitySelector.matchSavedManualOption(listOf(VideoQualityOption.Auto), saved))

        // Once reconnected manifest arrives with different track index t2, matches exact 1080p60 tier
        val reconnectedOptions = VideoQualitySelector.buildQualityOptions(
            listOf(
                VideoTrackCandidate(
                    groupIndex = 0,
                    trackIndex = 0,
                    heightPx = 720,
                    frameRate = 60f,
                    bitrateBps = 4_500_000,
                ),
                VideoTrackCandidate(
                    groupIndex = 0,
                    trackIndex = 2,
                    heightPx = 1080,
                    frameRate = 60f,
                    bitrateBps = 6_200_000,
                ),
            ),
        )
        val matched = VideoQualitySelector.matchSavedManualOption(reconnectedOptions, saved)
        assertEquals("v_1080_60_g0_t2", matched?.id)
        assertEquals(1080, matched?.maxHeightPx)
        assertEquals(60, matched?.fpsBucket)
    }
}
