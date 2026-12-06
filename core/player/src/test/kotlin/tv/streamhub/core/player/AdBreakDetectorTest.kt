package tv.streamhub.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBreakDetectorTest {

    @Test
    fun `detects HLS stitched-ad and SCTE35-OUT start markers with duration`() {
        val twitchAd = AdBreakDetector.inspectRawText(
            """EXT-X-DATERANGE:ID="stitched-ad-1",CLASS="twitch-stitched-ad",DURATION=30.0""",
        )
        assertTrue(twitchAd is AdBreakSignal.Started)
        assertEquals(30, (twitchAd as AdBreakSignal.Started).expectedDurationSec)

        val scteAd = AdBreakDetector.inspectRawText("SCTE35-OUT=0xFC30,PLANNED-DURATION=60.5")
        assertTrue(scteAd is AdBreakSignal.Started)
        assertEquals(60, (scteAd as AdBreakSignal.Started).expectedDurationSec)
    }

    @Test
    fun `detects ad end markers and ignores regular stream metadata`() {
        assertEquals(AdBreakSignal.Ended, AdBreakDetector.inspectRawText("SCTE35-IN=0xFC30"))
        assertEquals(AdBreakSignal.Ended, AdBreakDetector.inspectRawText("twitch-ad-end"))
        assertNull(AdBreakDetector.inspectRawText("TIT2: Now Playing Lo-Fi Beats"))
        assertNull(AdBreakDetector.inspectRawText(""))
    }

    @Test
    fun `inspectPlaylistLines detects twitch-stitched-ad start and clears when ad leaves sliding window`() {
        val start = AdBreakDetector.inspectPlaylistLines(
            lines = listOf(
                "#EXT-X-PROGRAM-DATE-TIME:2026-12-06T09:00:00Z",
                """#EXT-X-DATERANGE:ID="stitched-ad-42",CLASS="twitch-stitched-ad",DURATION=15.0""",
            ),
            wasAdActive = false,
        )
        assertTrue(start is AdBreakSignal.Started)
        assertEquals(15, (start as AdBreakSignal.Started).expectedDurationSec)

        val end = AdBreakDetector.inspectPlaylistLines(
            lines = listOf("#EXT-X-PROGRAM-DATE-TIME:2026-12-06T09:00:20Z", "live-segment-100.ts"),
            wasAdActive = true,
        )
        assertEquals(AdBreakSignal.Ended, end)
    }
}
