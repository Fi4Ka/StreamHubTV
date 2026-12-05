package tv.streamhub.core.player

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi

sealed interface AdBreakSignal {
    data class Started(val expectedDurationSec: Int = DEFAULT_AD_TIMEOUT_SEC) : AdBreakSignal
    data object Ended : AdBreakSignal

    companion object {
        const val DEFAULT_AD_TIMEOUT_SEC = 45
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

    @OptIn(UnstableApi::class)
    fun inspectMetadata(metadata: Metadata): AdBreakSignal? {
        for (index in 0 until metadata.length()) {
            val entryText = metadata[index].toString()
            inspectRawText(entryText)?.let { return it }
        }
        return null
    }
}
