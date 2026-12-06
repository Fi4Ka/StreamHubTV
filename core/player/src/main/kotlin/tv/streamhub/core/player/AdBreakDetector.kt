package tv.streamhub.core.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.InputStream

sealed interface AdBreakSignal {
    data class Started(val expectedDurationSec: Int = DEFAULT_AD_TIMEOUT_SEC) : AdBreakSignal
    data object Ended : AdBreakSignal

    companion object {
        const val DEFAULT_AD_TIMEOUT_SEC = 30
    }
}

/**
 * Pure detector for HLS stitched ad-break metadata tags (`EXT-X-DATERANGE` / SCTE-35 / ID3).
 * Used to drive optional user-controlled Auto-Mute / Auto-Dim / Multistream audio switch UX.
 */
object AdBreakDetector {
    private val AD_START_MARKERS = listOf(
        "twitch-stitched-ad",
        "stitched-ad",
        "scte35-out",
        "amazon-ad",
        "ad-pod",
        "commercial-break-start",
        "x-tv-twitch-ad",
    )
    private val AD_END_MARKERS = listOf(
        "scte35-in",
        "twitch-ad-end",
        "commercial-break-end",
        "ad-break-end",
    )
    private val DURATION_REGEX = Regex(
        """(?:DURATION|PLANNED-DURATION)=([0-9]+(?:\.[0-9]+)?)""",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_AD_TIMEOUT_SEC = 180
    private const val MIN_AD_TIMEOUT_SEC = 10

    fun inspectRawText(rawText: String): AdBreakSignal? {
        if (rawText.isBlank()) return null
        val lower = rawText.lowercase()
        if (AD_END_MARKERS.any { it in lower }) {
            return AdBreakSignal.Ended
        }
        if (AD_START_MARKERS.any { it in lower }) {
            val parsedDuration = DURATION_REGEX.find(rawText)?.groupValues?.getOrNull(1)
                ?.toDoubleOrNull()?.toInt()
                ?.coerceIn(MIN_AD_TIMEOUT_SEC, MAX_AD_TIMEOUT_SEC)
                ?: AdBreakSignal.DEFAULT_AD_TIMEOUT_SEC
            return AdBreakSignal.Started(parsedDuration)
        }
        return null
    }

    fun inspectPlaylistLines(lines: List<String>, wasAdActive: Boolean): AdBreakSignal? {
        var foundStart: AdBreakSignal.Started? = null
        var foundEnd = false
        for (line in lines) {
            when (val sig = inspectRawText(line)) {
                is AdBreakSignal.Started -> foundStart = sig
                AdBreakSignal.Ended -> foundEnd = true
                null -> Unit
            }
        }
        return when {
            foundStart != null -> foundStart
            foundEnd || wasAdActive -> AdBreakSignal.Ended
            else -> null
        }
    }

    @OptIn(UnstableApi::class)
    fun inspectMetadata(metadata: Metadata): AdBreakSignal? {
        for (index in 0 until metadata.length()) {
            val entryText = metadata[index].toString()
            inspectRawText(entryText)?.let { return it }
        }
        return null
    }
}

/**
 * Media3 HLS playlist parser wrapper that inspects `#EXT-X-DATERANGE` tags and segment titles
 * on every media playlist refresh to detect server-side Twitch/HLS ad breaks accurately.
 */
@OptIn(UnstableApi::class)
internal class AdBreakHlsPlaylistParserFactory(
    private val onSignal: (AdBreakSignal) -> Unit,
    private val delegate: HlsPlaylistParserFactory = DefaultHlsPlaylistParserFactory(),
) : HlsPlaylistParserFactory {

    @Volatile
    private var lastObservedAdActive: Boolean = false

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
        if (playlist is HlsMediaPlaylist) {
            val lines = ArrayList<String>(playlist.tags.size + 6)
            lines.addAll(playlist.tags)
            playlist.segments.takeLast(4).forEach { seg ->
                if (seg.title.isNotBlank()) lines.add(seg.title)
                if (seg.url.isNotBlank()) lines.add(seg.url)
            }
            val signal = AdBreakDetector.inspectPlaylistLines(lines, lastObservedAdActive)
            if (signal != null) {
                lastObservedAdActive = signal is AdBreakSignal.Started
                onSignal(signal)
            }
        }
        playlist
    }
}
