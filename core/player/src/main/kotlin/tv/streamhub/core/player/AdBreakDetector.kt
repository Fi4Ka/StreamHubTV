package tv.streamhub.core.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.InputStream
import java.util.Calendar
import java.util.TimeZone

data class AdTimeRange(
    val startPdtMs: Long,
    val endPdtMs: Long,
) {
    val durationSec: Int
        get() = ((endPdtMs - startPdtMs) / 1_000L).toInt().coerceAtLeast(0)
}

data class PlaylistSegmentWindow(
    val startPdtMs: Long,
    val endPdtMs: Long,
    val title: String,
    val url: String = "",
)

sealed interface AdBreakSignal {
    data class Started(val expectedDurationSec: Int = DEFAULT_AD_TIMEOUT_SEC) : AdBreakSignal
    data object Ended : AdBreakSignal

    companion object {
        const val DEFAULT_AD_TIMEOUT_SEC = 30
    }
}

private val AD_DATERANGE_CLASSES = listOf("twitch-stitched-ad", "stitched-ad", "commercial-break")
private val IGNORED_DATERANGE_CLASSES = listOf("twitch-ad-quartile", "twitch-trigger")
private val AD_END_MARKERS = listOf("scte35-in", "twitch-ad-end", "commercial-break-end", "ad-break-end")
private val AD_SEGMENT_TITLE_MARKERS = listOf("amazon|", "stitched-ad", "commercial", "ad-pod")
private val AD_SEGMENT_URL_MARKERS = listOf("stitched-ad", "amazon-adsystem", "doubleclick")
private val DURATION_REGEX = Regex(
    """(?:^|,)[^,]*?(?:PLANNED-)?DURATION=([0-9]+(?:\.[0-9]+)?)""",
    RegexOption.IGNORE_CASE,
)
private val START_DATE_REGEX = Regex("""START-DATE="([^"]+)"""", RegexOption.IGNORE_CASE)
private val END_DATE_REGEX = Regex("""END-DATE="([^"]+)"""", RegexOption.IGNORE_CASE)
private val CLASS_REGEX = Regex("""CLASS="([^"]+)"""", RegexOption.IGNORE_CASE)
private val FILLED_DURATION_REGEX = Regex(
    """X-TV-TWITCH-AD-POD-FILLED-DURATION="([^"]+)"""",
    RegexOption.IGNORE_CASE,
)
private val LIVE_SOURCE_REGEX = Regex("""X-TV-TWITCH-STREAM-SOURCE="live"""", RegexOption.IGNORE_CASE)
private val ISO_UTC_REGEX = Regex(
    """^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,3}))?(?:Z|\+00:00)$""",
)
private const val MAX_AD_DURATION_MS = 180_000L
private const val MIN_VALID_AD_DURATION_SEC = 1.0

/**
 * Accurate PDT-interval detector for HLS stitched ad breaks (`#EXT-X-DATERANGE` + `#EXTINF` segments).
 * Matches ad intervals against the player's actual playback Program-Date-Time so ad banners and
 * auto-mute activate frame-accurately.
 */
object AdBreakDetector {

    fun extractAdTimeRanges(
        tags: List<String>,
        segments: List<PlaylistSegmentWindow>,
    ): List<AdTimeRange> {
        val segmentAdRanges = extractSegmentAdRanges(segments)
        val liveSegments = segments.filter { seg ->
            seg.title.trim().equals("live", ignoreCase = true) && !hasAdUrlMarker(seg.url)
        }
        val liveSourceCutoffs = tags.mapNotNull { tag ->
            if (LIVE_SOURCE_REGEX.containsMatchIn(tag)) parseIsoStartDateMs(tag) else null
        }
        val tagAdRanges = tags.mapNotNull { parseDateRangeAdInterval(it, liveSourceCutoffs) }
            .flatMap { range -> subtractLiveSegments(range, liveSegments) }
        return mergeAdjacentRanges(segmentAdRanges + tagAdRanges)
    }

    fun findActiveAdRange(ranges: List<AdTimeRange>, currentPdtMs: Long): AdTimeRange? =
        ranges.firstOrNull { currentPdtMs in it.startPdtMs until it.endPdtMs }

    fun mergeRecentRanges(
        existing: List<AdTimeRange>,
        incoming: List<AdTimeRange>,
        referencePdtMs: Long,
        retentionMs: Long = 300_000L,
    ): List<AdTimeRange> {
        val cutoff = referencePdtMs - retentionMs
        val kept = (existing + incoming).filter { it.endPdtMs >= cutoff && it.endPdtMs > it.startPdtMs }
        return mergeAdjacentRanges(kept)
    }

    fun inspectRawText(rawText: String): AdBreakSignal? {
        val lower = rawText.lowercase()
        val parsedSec = DURATION_REGEX.find(rawText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        return when {
            rawText.isBlank() || IGNORED_DATERANGE_CLASSES.any { it in lower } -> null
            AD_END_MARKERS.any { it in lower } -> AdBreakSignal.Ended
            AD_DATERANGE_CLASSES.any { it in lower } && !isZeroFilledPod(rawText) &&
                parsedSec != null && parsedSec >= MIN_VALID_AD_DURATION_SEC ->
                AdBreakSignal.Started(parsedSec.toInt().coerceAtMost(180))
            else -> null
        }
    }

    internal fun parseIsoUtcEpochMs(raw: String): Long? {
        val m = ISO_UTC_REGEX.matchEntire(raw.trim()) ?: return null
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(Calendar.YEAR, m.groupValues[1].toInt())
            set(Calendar.MONTH, m.groupValues[2].toInt() - 1)
            set(Calendar.DAY_OF_MONTH, m.groupValues[3].toInt())
            set(Calendar.HOUR_OF_DAY, m.groupValues[4].toInt())
            set(Calendar.MINUTE, m.groupValues[5].toInt())
            set(Calendar.SECOND, m.groupValues[6].toInt())
            val msPart = m.groupValues[7]
            set(Calendar.MILLISECOND, if (msPart.isEmpty()) 0 else msPart.padEnd(3, '0').toInt())
        }
        return cal.timeInMillis
    }
}

private fun hasAdUrlMarker(rawUrl: String): Boolean {
    val lowerUrl = rawUrl.trim().lowercase()
    return lowerUrl.isNotEmpty() && AD_SEGMENT_URL_MARKERS.any { it in lowerUrl }
}

private fun extractSegmentAdRanges(segments: List<PlaylistSegmentWindow>): List<AdTimeRange> =
    segments.mapNotNull { seg ->
        val lowerTitle = seg.title.trim().lowercase()
        val hasTitleMarker = lowerTitle.isNotEmpty() && AD_SEGMENT_TITLE_MARKERS.any { it in lowerTitle }
        val isAd = seg.endPdtMs > seg.startPdtMs && (hasTitleMarker || hasAdUrlMarker(seg.url))
        if (isAd) AdTimeRange(seg.startPdtMs, seg.endPdtMs) else null
    }

private fun parseDateRangeAdInterval(tag: String, liveSourceCutoffs: List<Long>): AdTimeRange? {
    val cls = CLASS_REGEX.find(tag)?.groupValues?.getOrNull(1)?.trim()?.lowercase().orEmpty()
    val isAdClass = cls.isNotEmpty() &&
        IGNORED_DATERANGE_CLASSES.none { it in cls } &&
        AD_DATERANGE_CLASSES.any { it in cls }
    if (!isAdClass || isZeroFilledPod(tag)) return null
    val startMs = parseIsoStartDateMs(tag) ?: return null
    val endMs = resolveDateRangeEndMs(tag, startMs) ?: return null
    val clampedEnd = liveSourceCutoffs.filter { it in (startMs + 500L) until endMs }.minOrNull() ?: endMs
    return if (clampedEnd - startMs >= 1_000L) AdTimeRange(startMs, clampedEnd) else null
}

private fun resolveDateRangeEndMs(tag: String, startMs: Long): Long? {
    val parsedEnd = END_DATE_REGEX.find(tag)?.groupValues?.getOrNull(1)?.let(AdBreakDetector::parseIsoUtcEpochMs)
    if (parsedEnd != null && parsedEnd > startMs) {
        return parsedEnd.coerceAtMost(startMs + MAX_AD_DURATION_MS)
    }
    val durationSec = DURATION_REGEX.find(tag)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: return null
    if (durationSec < MIN_VALID_AD_DURATION_SEC) return null
    return startMs + (durationSec * 1_000.0).toLong().coerceAtMost(MAX_AD_DURATION_MS)
}

private fun subtractLiveSegments(
    range: AdTimeRange,
    liveSegments: List<PlaylistSegmentWindow>,
): List<AdTimeRange> {
    var remaining = listOf(range)
    for (live in liveSegments) {
        if (live.endPdtMs > live.startPdtMs && remaining.isNotEmpty()) {
            remaining = remaining.flatMap { cur -> subtractSingleLiveWindow(cur, live) }
        }
    }
    return remaining.filter { it.endPdtMs - it.startPdtMs >= 1_000L }
}

private fun subtractSingleLiveWindow(cur: AdTimeRange, live: PlaylistSegmentWindow): List<AdTimeRange> = when {
    live.endPdtMs <= cur.startPdtMs || live.startPdtMs >= cur.endPdtMs -> listOf(cur)
    live.startPdtMs <= cur.startPdtMs && live.endPdtMs >= cur.endPdtMs -> emptyList()
    live.startPdtMs <= cur.startPdtMs -> listOf(AdTimeRange(live.endPdtMs, cur.endPdtMs))
    live.endPdtMs >= cur.endPdtMs -> listOf(AdTimeRange(cur.startPdtMs, live.startPdtMs))
    else -> listOf(AdTimeRange(cur.startPdtMs, live.startPdtMs), AdTimeRange(live.endPdtMs, cur.endPdtMs))
}

private fun mergeAdjacentRanges(ranges: List<AdTimeRange>): List<AdTimeRange> {
    if (ranges.size <= 1) return ranges
    val sorted = ranges.sortedBy { it.startPdtMs }
    val merged = ArrayList<AdTimeRange>(sorted.size)
    var current = sorted.first()
    for (idx in 1 until sorted.size) {
        val next = sorted[idx]
        if (next.startPdtMs <= current.endPdtMs + 1_500L) {
            current = AdTimeRange(current.startPdtMs, maxOf(current.endPdtMs, next.endPdtMs))
        } else {
            merged += current
            current = next
        }
    }
    merged += current
    return merged
}

private fun isZeroFilledPod(tag: String): Boolean {
    val filled = FILLED_DURATION_REGEX.find(tag)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    return filled != null && filled < MIN_VALID_AD_DURATION_SEC
}

private fun parseIsoStartDateMs(tag: String): Long? =
    START_DATE_REGEX.find(tag)?.groupValues?.getOrNull(1)?.let(AdBreakDetector::parseIsoUtcEpochMs)

/**
 * Media3 HLS playlist parser wrapper that extracts exact PDT-aligned ad time intervals
 * (`#EXT-X-DATERANGE` + `#EXTINF` segments) on every media playlist refresh.
 */
@OptIn(UnstableApi::class)
internal class AdBreakHlsPlaylistParserFactory(
    private val onAdRangesObserved: (ranges: List<AdTimeRange>, playlistEndPdtMs: Long) -> Unit,
    private val delegate: HlsPlaylistParserFactory = DefaultHlsPlaylistParserFactory(),
) : HlsPlaylistParserFactory {

    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> =
        wrapParser(delegate.createPlaylistParser())

    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> =
        wrapParser(delegate.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist))

    private fun wrapParser(
        inner: ParsingLoadable.Parser<HlsPlaylist>,
    ): ParsingLoadable.Parser<HlsPlaylist> = ParsingLoadable.Parser { uri: Uri, inputStream: InputStream ->
        val playlist = inner.parse(uri, inputStream)
        if (playlist is HlsMediaPlaylist && playlist.startTimeUs != C.TIME_UNSET && playlist.startTimeUs > 0L) {
            val baseStartUs = playlist.startTimeUs
            val segWindows = playlist.segments.map { seg ->
                val startMs = (baseStartUs + seg.relativeStartTimeUs) / 1_000L
                val endMs = startMs + (seg.durationUs / 1_000L).coerceAtLeast(0L)
                PlaylistSegmentWindow(startPdtMs = startMs, endPdtMs = endMs, title = seg.title, url = seg.url)
            }
            val ranges = AdBreakDetector.extractAdTimeRanges(playlist.tags, segWindows)
            val endPdtMs = segWindows.lastOrNull()?.endPdtMs ?: (baseStartUs / 1_000L)
            onAdRangesObserved(ranges, endPdtMs)
        }
        playlist
    }
}

internal class LiveAdBreakTracker(
    private val enabled: Boolean,
) {
    private val lock = Any()

    @Volatile
    private var generation: Long = 0L

    @Volatile
    var observedRanges: List<AdTimeRange> = emptyList()
        private set

    fun nextGeneration(): Long = synchronized(lock) {
        generation += 1L
        observedRanges = emptyList()
        generation
    }

    fun onObserved(
        expectedGeneration: Long,
        isLivePlayback: Boolean,
        ranges: List<AdTimeRange>,
        playlistEndPdtMs: Long,
    ) {
        if (!enabled || !isLivePlayback || expectedGeneration != generation) return
        synchronized(lock) {
            if (expectedGeneration != generation) return
            observedRanges = AdBreakDetector.mergeRecentRanges(
                existing = observedRanges,
                incoming = ranges,
                referencePdtMs = playlistEndPdtMs,
            )
        }
    }
}
