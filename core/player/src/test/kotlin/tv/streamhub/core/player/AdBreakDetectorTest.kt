package tv.streamhub.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdBreakDetectorTest {

    @Test
    fun `extractAdTimeRanges aligns stitched ad to PDT and excludes trailing live gameplay`() {
        val adStart = AdBreakDetector.parseIsoUtcEpochMs("2026-12-11T10:00:00.000Z")!!
        val liveResume = adStart + 30_000L
        val tags = listOf(
            """#EXT-X-DATERANGE:ID="stitched-ad-1",CLASS="twitch-stitched-ad",START-DATE="2026-12-11T10:00:00.000Z",DURATION=30.000""",
            """#EXT-X-DATERANGE:ID="q0",CLASS="twitch-ad-quartile",START-DATE="2026-12-11T10:00:28.000Z",DURATION=2.000,X-TV-TWITCH-AD-QUARTILE="4"""",
            """#EXT-X-DATERANGE:ID="src-live",CLASS="twitch-stream-source",START-DATE="2026-12-11T10:00:30.000Z",X-TV-TWITCH-STREAM-SOURCE="live"""",
        )
        val segments = listOf(
            PlaylistSegmentWindow(adStart + 26_000L, adStart + 28_000L, title = "Amazon|ad-1"),
            PlaylistSegmentWindow(adStart + 28_000L, liveResume, title = "Amazon|ad-2"),
            PlaylistSegmentWindow(liveResume, liveResume + 2_000L, title = "live"),
            PlaylistSegmentWindow(liveResume + 2_000L, liveResume + 4_000L, title = "live"),
        )

        val ranges = AdBreakDetector.extractAdTimeRanges(tags, segments)
        assertEquals(1, ranges.size)
        assertEquals(adStart, ranges[0].startPdtMs)
        assertEquals(liveResume, ranges[0].endPdtMs)

        // During ad -> active; right after live resumes -> NOT active even though stitched-ad tag lingers!
        assertNotNull(AdBreakDetector.findActiveAdRange(ranges, adStart + 15_000L))
        assertNull(AdBreakDetector.findActiveAdRange(ranges, adStart - 5_000L))
        assertNull(AdBreakDetector.findActiveAdRange(ranges, liveResume + 500L))
    }

    @Test
    fun `ignores quartile tags, empty zero-duration pods, and bare SCTE35-OUT without ad segments`() {
        val tags = listOf(
            """#EXT-X-DATERANGE:ID="empty",CLASS="twitch-stitched-ad",START-DATE="2026-12-11T10:00:00Z",DURATION=0.000""",
            """#EXT-X-DATERANGE:ID="unfilled",CLASS="twitch-stitched-ad",START-DATE="2026-12-11T10:01:00Z",DURATION=30.0,X-TV-TWITCH-AD-POD-FILLED-DURATION="0"""",
            """#EXT-X-DATERANGE:ID="q1",CLASS="twitch-ad-quartile",START-DATE="2026-12-11T10:02:00Z",DURATION=2.0,X-TV-TWITCH-AD-QUARTILE="1"""",
            """#EXT-X-DATERANGE:ID="scte",SCTE35-OUT=0xFC30,START-DATE="2026-12-11T10:03:00Z",PLANNED-DURATION=60.0""",
        )
        val liveStart = AdBreakDetector.parseIsoUtcEpochMs("2026-12-11T10:00:00Z")!!
        val segments = listOf(
            PlaylistSegmentWindow(liveStart, liveStart + 2_000L, title = "live"),
        )
        assertTrue(AdBreakDetector.extractAdTimeRanges(tags, segments).isEmpty())
        assertNull(AdBreakDetector.inspectRawText("""CLASS="twitch-ad-quartile",DURATION=2.0,X-TV-TWITCH-AD-QUARTILE="2""""))
        assertNull(AdBreakDetector.inspectRawText("""CLASS="twitch-stitched-ad",DURATION=0.0"""))
    }

    @Test
    fun `trims stitched-ad tag if live segments already replaced the slot`() {
        val start = AdBreakDetector.parseIsoUtcEpochMs("2026-12-11T11:00:00Z")!!
        val tags = listOf(
            """#EXT-X-DATERANGE:ID="ad-1",CLASS="twitch-stitched-ad",START-DATE="2026-12-11T11:00:00Z",DURATION=30.0""",
        )
        val segments = listOf(
            PlaylistSegmentWindow(start, start + 30_000L, title = "live"),
        )
        assertTrue(AdBreakDetector.extractAdTimeRanges(tags, segments).isEmpty())
    }

    @Test
    fun `detects stitched ads from segment URL markers even if segment title is live or blank`() {
        val start = AdBreakDetector.parseIsoUtcEpochMs("2026-12-11T12:00:00Z")!!
        val segments = listOf(
            PlaylistSegmentWindow(
                startPdtMs = start,
                endPdtMs = start + 10_000L,
                title = "live",
                url = "https://video-edge.ttvnw.net/v1/segment/stitched-ad-001.ts",
            ),
            PlaylistSegmentWindow(
                startPdtMs = start + 10_000L,
                endPdtMs = start + 20_000L,
                title = "",
                url = "https://s.amazon-adsystem.com/v2/ad-pod/seg2.ts",
            ),
            PlaylistSegmentWindow(
                startPdtMs = start + 20_000L,
                endPdtMs = start + 24_000L,
                title = "live",
                url = "https://video-edge.ttvnw.net/v1/segment/gameplay.ts",
            ),
        )
        val ranges = AdBreakDetector.extractAdTimeRanges(emptyList(), segments)
        assertEquals(1, ranges.size)
        assertEquals(start, ranges[0].startPdtMs)
        assertEquals(start + 20_000L, ranges[0].endPdtMs)
    }
}
