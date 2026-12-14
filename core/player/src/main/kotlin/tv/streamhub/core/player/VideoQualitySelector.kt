package tv.streamhub.core.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.util.Locale
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.PreferredVideoQuality

internal data class VideoTrackCandidate(
    val groupIndex: Int,
    val trackIndex: Int,
    val heightPx: Int,
    val frameRate: Float,
    val bitrateBps: Int,
    val codecLabel: String? = null,
    val exceedsCapabilities: Boolean = false,
)

private data class QualityVariantKey(
    val heightPx: Int,
    val fpsBucket: Int?,
    val codecLabel: String?,
)

object VideoQualitySelector {
    const val CODEC_AV1 = "AV1"
    const val CODEC_HEVC = "HEVC"
    const val CODEC_VP9 = "VP9"
    const val CODEC_H264 = "H.264"

    const val LOW_RAM_AUTO_MAX_HEIGHT_PX = 1080
    private const val HEIGHT_4K_PX = 2160
    private const val HEIGHT_2K_PX = 1440
    private const val HIGH_FPS_THRESHOLD = 48f
    private const val FPS_BUCKET_HIGH = 60
    private const val FPS_BUCKET_STANDARD = 30

    fun isFormatSupportAcceptable(support: Int): Boolean =
        support == C.FORMAT_HANDLED || support == C.FORMAT_EXCEEDS_CAPABILITIES

    fun normalizeFpsBucket(frameRate: Float): Int? = when {
        frameRate <= 0f -> null
        frameRate >= HIGH_FPS_THRESHOLD -> FPS_BUCKET_HIGH
        else -> FPS_BUCKET_STANDARD
    }

    fun resolveCodecLabel(codecs: String?, sampleMimeType: String?): String? {
        val tokens = codecs.orEmpty()
            .split(',')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
        val fromCodecAttr = tokens.firstNotNullOfOrNull(::mapSingleCodecToken)
        if (fromCodecAttr != null) return fromCodecAttr
        return when (sampleMimeType?.trim()?.lowercase(Locale.ROOT)) {
            MimeTypes.VIDEO_AV1, "video/av01" -> CODEC_AV1
            MimeTypes.VIDEO_H265, "video/hevc" -> CODEC_HEVC
            MimeTypes.VIDEO_VP9, "video/x-vnd.on2.vp9" -> CODEC_VP9
            MimeTypes.VIDEO_H264, "video/avc" -> CODEC_H264
            else -> null
        }
    }

    fun formatQualityLabel(
        heightPx: Int,
        fpsBucket: Int? = null,
        codecLabel: String? = null,
        exceedsCapabilities: Boolean = false,
        forceShowCodec: Boolean = false,
    ): String {
        val resolution = if (fpsBucket != null) "${heightPx}p$fpsBucket" else "${heightPx}p"
        val tierPrefix = when {
            heightPx >= HEIGHT_4K_PX -> "4K "
            heightPx >= HEIGHT_2K_PX -> "2K "
            else -> ""
        }
        val showCodec = codecLabel != null &&
            (codecLabel != CODEC_H264 || heightPx >= HEIGHT_2K_PX || forceShowCodec)
        val codecSuffix = if (showCodec) " • $codecLabel" else ""
        val warnSuffix = if (exceedsCapabilities) " ⚠" else ""
        return "$tierPrefix$resolution$codecSuffix$warnSuffix"
    }

    internal fun buildQualityOptions(candidates: List<VideoTrackCandidate>): List<VideoQualityOption> {
        val bestByVariant = LinkedHashMap<QualityVariantKey, VideoTrackCandidate>()
        candidates.forEach { candidate ->
            val key = QualityVariantKey(
                heightPx = candidate.heightPx,
                fpsBucket = normalizeFpsBucket(candidate.frameRate),
                codecLabel = candidate.codecLabel,
            )
            val existing = bestByVariant[key]
            if (existing == null || isBetterCandidate(candidate, existing)) {
                bestByVariant[key] = candidate
            }
        }

        val codecCountByResFps = HashMap<Pair<Int, Int?>, Int>()
        bestByVariant.keys.forEach { key ->
            val pair = key.heightPx to key.fpsBucket
            codecCountByResFps[pair] = (codecCountByResFps[pair] ?: 0) + 1
        }

        val options = bestByVariant.entries
            .sortedWith(
                compareByDescending<Map.Entry<QualityVariantKey, VideoTrackCandidate>> { it.key.heightPx }
                    .thenByDescending { it.key.fpsBucket ?: 0 }
                    .thenBy { it.value.exceedsCapabilities }
                    .thenByDescending { codecRank(it.key.codecLabel) }
                    .thenByDescending { it.value.bitrateBps },
            )
            .map { (key, candidate) ->
                val bitrateKbps = candidate.bitrateBps / 1000
                val fpsSuffix = key.fpsBucket ?: 0
                val multiCodecAtSameTier = (codecCountByResFps[key.heightPx to key.fpsBucket] ?: 0) > 1
                VideoQualityOption(
                    id = "v_${key.heightPx}_${fpsSuffix}_g${candidate.groupIndex}_t${candidate.trackIndex}",
                    label = formatQualityLabel(
                        heightPx = key.heightPx,
                        fpsBucket = key.fpsBucket,
                        codecLabel = key.codecLabel,
                        exceedsCapabilities = candidate.exceedsCapabilities,
                        forceShowCodec = multiCodecAtSameTier,
                    ),
                    maxHeightPx = key.heightPx,
                    fpsBucket = key.fpsBucket,
                    bitrateKbps = bitrateKbps.takeIf { it > 0 },
                    groupIndex = candidate.groupIndex,
                    trackIndex = candidate.trackIndex,
                    codecLabel = key.codecLabel,
                    exceedsCapabilities = candidate.exceedsCapabilities,
                )
            }

        return listOf(VideoQualityOption.Auto) + options
    }

    @OptIn(UnstableApi::class)
    fun extractVideoQualityOptions(tracks: Tracks): List<VideoQualityOption> {
        val candidates = mutableListOf<VideoTrackCandidate>()
        tracks.groups.forEachIndexed { groupIdx, group ->
            if (group.type == C.TRACK_TYPE_VIDEO) {
                collectSupportedVideoCandidates(groupIdx, group, candidates)
            }
        }
        return buildQualityOptions(candidates)
    }

    fun maxHeightForPreference(preference: PreferredVideoQuality): Int? = when (preference) {
        PreferredVideoQuality.AUTO -> null
        PreferredVideoQuality.MAX_AVAILABLE -> Int.MAX_VALUE
        PreferredVideoQuality.CAP_2160P -> 2160
        PreferredVideoQuality.CAP_1440P -> 1440
        PreferredVideoQuality.CAP_1080P -> 1080
        PreferredVideoQuality.CAP_720P -> 720
    }

    fun selectBestOption(
        options: List<VideoQualityOption>,
        preference: PreferredVideoQuality,
    ): VideoQualityOption {
        val cap = maxHeightForPreference(preference) ?: return VideoQualityOption.Auto
        val manual = options.filter { it.id != VideoQualityOption.AUTO_ID && it.maxHeightPx != null }
        if (manual.isEmpty()) return VideoQualityOption.Auto
        val withinCap = manual.filter { (it.maxHeightPx ?: 0) <= cap }
        return withinCap.firstOrNull()
            ?: manual.minByOrNull { it.maxHeightPx ?: Int.MAX_VALUE }
            ?: VideoQualityOption.Auto
    }

    fun matchSavedManualOption(
        options: List<VideoQualityOption>,
        saved: VideoQualityOption,
    ): VideoQualityOption? {
        if (saved.id == VideoQualityOption.AUTO_ID) return VideoQualityOption.Auto
        val manual = options.filter { it.id != VideoQualityOption.AUTO_ID && it.maxHeightPx != null }
        if (manual.isEmpty()) return null
        return manual.firstOrNull { it.id == saved.id }
            ?: manual.firstOrNull {
                it.maxHeightPx == saved.maxHeightPx &&
                    it.fpsBucket == saved.fpsBucket &&
                    (saved.codecLabel == null || it.codecLabel == saved.codecLabel)
            }
            ?: manual.firstOrNull {
                it.maxHeightPx == saved.maxHeightPx && it.fpsBucket == saved.fpsBucket
            }
            ?: manual.firstOrNull { it.maxHeightPx == saved.maxHeightPx }
    }

    @OptIn(UnstableApi::class)
    fun resolveVideoTrackOverride(
        tracks: Tracks,
        chosen: VideoQualityOption,
    ): TrackSelectionOverride? = findDirectVideoTrackOverride(tracks, chosen)
        ?: findFallbackVideoTrackOverride(tracks, chosen)
}

internal fun resolveAutoModeHeightCap(
    maxHeightCap: Int?,
    preferredQuality: PreferredVideoQuality,
    bufferProfile: PlayerBufferProfile,
): Int? {
    val prefCap = when (preferredQuality) {
        PreferredVideoQuality.AUTO,
        PreferredVideoQuality.MAX_AVAILABLE,
        -> null
        else -> VideoQualitySelector.maxHeightForPreference(preferredQuality)
    }
    val lowRamDefaultCap = if (
        preferredQuality == PreferredVideoQuality.AUTO &&
        bufferProfile == PlayerBufferProfile.LOW_RAM_1_5GB
    ) {
        VideoQualitySelector.LOW_RAM_AUTO_MAX_HEIGHT_PX
    } else {
        null
    }
    val combinedPrefCap = prefCap ?: lowRamDefaultCap
    return when {
        maxHeightCap != null && combinedPrefCap != null -> minOf(maxHeightCap, combinedPrefCap)
        maxHeightCap != null -> maxHeightCap
        else -> combinedPrefCap
    }
}

@OptIn(UnstableApi::class)
internal fun applyVideoTrackSelection(
    exoPlayer: ExoPlayer,
    chosen: VideoQualityOption,
    bufferProfile: PlayerBufferProfile,
    maxHeightCap: Int?,
    maxFpsCap: Int?,
    preferredQuality: PreferredVideoQuality,
) {
    val selector = exoPlayer.trackSelector as? DefaultTrackSelector ?: return
    val builder = selector.buildUponParameters()
        .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        .clearViewportSizeConstraints()
        .setExceedVideoConstraintsIfNecessary(true)
    if (chosen.maxHeightPx == null) {
        builder.setExceedRendererCapabilitiesIfNecessary(false)
        val effectiveCap = resolveAutoModeHeightCap(maxHeightCap, preferredQuality, bufferProfile)
        if (effectiveCap != null) {
            builder.setMaxVideoSize(Int.MAX_VALUE, effectiveCap)
        } else {
            builder.clearVideoSizeConstraints()
        }
        builder.setMaxVideoFrameRate(maxFpsCap ?: Int.MAX_VALUE)
    } else {
        builder.setExceedRendererCapabilitiesIfNecessary(chosen.exceedsCapabilities)
        val override = VideoQualitySelector.resolveVideoTrackOverride(exoPlayer.currentTracks, chosen)
        if (override != null) {
            builder
                .clearVideoSizeConstraints()
                .setMaxVideoFrameRate(Int.MAX_VALUE)
                .setOverrideForType(override)
        } else {
            builder
                .setMaxVideoSize(Int.MAX_VALUE, chosen.maxHeightPx)
                .setMinVideoSize(0, (chosen.maxHeightPx - 120).coerceAtLeast(0))
                .setMaxVideoFrameRate(chosen.fpsBucket ?: Int.MAX_VALUE)
        }
    }
    selector.parameters = builder.build()
}

private fun mapSingleCodecToken(token: String): String? = when {
    token.startsWith("av01") || token == "av1" -> VideoQualitySelector.CODEC_AV1
    token.startsWith("hev1") || token.startsWith("hvc1") ||
        token.startsWith("hevc") || token == "h265" -> VideoQualitySelector.CODEC_HEVC
    token.startsWith("vp09") || token.startsWith("vp9") -> VideoQualitySelector.CODEC_VP9
    token.startsWith("avc1") || token.startsWith("avc3") || token == "h264" -> VideoQualitySelector.CODEC_H264
    else -> null
}

private fun codecRank(codecLabel: String?): Int = when (codecLabel) {
    VideoQualitySelector.CODEC_AV1 -> 4
    VideoQualitySelector.CODEC_HEVC -> 3
    VideoQualitySelector.CODEC_VP9 -> 2
    VideoQualitySelector.CODEC_H264 -> 1
    else -> 0
}

private fun isBetterCandidate(
    candidate: VideoTrackCandidate,
    existing: VideoTrackCandidate,
): Boolean = when {
    !candidate.exceedsCapabilities && existing.exceedsCapabilities -> true
    candidate.exceedsCapabilities && !existing.exceedsCapabilities -> false
    else -> candidate.bitrateBps >= existing.bitrateBps
}

@OptIn(UnstableApi::class)
private fun collectSupportedVideoCandidates(
    groupIdx: Int,
    group: Tracks.Group,
    target: MutableList<VideoTrackCandidate>,
) {
    for (trackIdx in 0 until group.length) {
        val support = group.getTrackSupport(trackIdx)
        if (!VideoQualitySelector.isFormatSupportAcceptable(support)) continue
        val format = group.getTrackFormat(trackIdx)
        if (format.height > 0) {
            target += VideoTrackCandidate(
                groupIndex = groupIdx,
                trackIndex = trackIdx,
                heightPx = format.height,
                frameRate = format.frameRate,
                bitrateBps = format.bitrate.coerceAtLeast(0),
                codecLabel = VideoQualitySelector.resolveCodecLabel(format.codecs, format.sampleMimeType),
                exceedsCapabilities = support == C.FORMAT_EXCEEDS_CAPABILITIES,
            )
        }
    }
}

@OptIn(UnstableApi::class)
private fun findDirectVideoTrackOverride(
    tracks: Tracks,
    chosen: VideoQualityOption,
): TrackSelectionOverride? {
    val groupIdx = chosen.groupIndex ?: return null
    val trackIdx = chosen.trackIndex ?: return null
    val group = tracks.groups.getOrNull(groupIdx) ?: return null
    val matches = group.type == C.TRACK_TYPE_VIDEO &&
        trackIdx in 0 until group.length &&
        VideoQualitySelector.isFormatSupportAcceptable(group.getTrackSupport(trackIdx)) &&
        group.getTrackFormat(trackIdx).height == chosen.maxHeightPx
    return if (matches) TrackSelectionOverride(group.mediaTrackGroup, trackIdx) else null
}

@OptIn(UnstableApi::class)
private fun findFallbackVideoTrackOverride(
    tracks: Tracks,
    chosen: VideoQualityOption,
): TrackSelectionOverride? {
    var bestGroup: Tracks.Group? = null
    var bestTrackIndex = -1
    var bestBitrate = -1
    tracks.groups.forEach { group ->
        if (group.type != C.TRACK_TYPE_VIDEO) return@forEach
        for (trackIdx in 0 until group.length) {
            if (!VideoQualitySelector.isFormatSupportAcceptable(group.getTrackSupport(trackIdx))) continue
            val format: Format = group.getTrackFormat(trackIdx)
            val codecMatches = chosen.codecLabel == null ||
                VideoQualitySelector.resolveCodecLabel(format.codecs, format.sampleMimeType) == chosen.codecLabel
            val sameVariant = format.height == chosen.maxHeightPx &&
                VideoQualitySelector.normalizeFpsBucket(format.frameRate) == chosen.fpsBucket &&
                codecMatches
            if (sameVariant && format.bitrate >= bestBitrate) {
                bestGroup = group
                bestTrackIndex = trackIdx
                bestBitrate = format.bitrate
            }
        }
    }
    return bestGroup?.let { TrackSelectionOverride(it.mediaTrackGroup, bestTrackIndex) }
}
