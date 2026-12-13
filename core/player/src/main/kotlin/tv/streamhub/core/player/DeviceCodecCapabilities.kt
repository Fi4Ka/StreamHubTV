package tv.streamhub.core.player

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import java.util.Locale
import tv.streamhub.core.domain.model.VideoCodecPreference

internal data class CodecDescriptorSnapshot(
    val name: String,
    val isEncoder: Boolean,
    val supportedTypes: List<String>,
    val isHardwareAcceleratedApi29: Boolean? = null,
    val isSoftwareOnlyApi29: Boolean? = null,
)

/**
 * Detects hardware AV1 (`video/av01`) and HEVC (`video/hevc`) decoders via standard Android
 * [MediaCodecList] (API 23+ safe, 0 GMS) to unlock 1440p60/2160p60 streams cleanly.
 */
data class DeviceCodecCapabilities(
    val supportsHardwareAv1: Boolean,
    val supportsHardwareHevc: Boolean,
) {
    fun resolveTwitchSupportedCodecs(
        pref: VideoCodecPreference = VideoCodecPreference.AUTO,
    ): String = when (pref) {
        VideoCodecPreference.H264_ONLY -> "h264"
        VideoCodecPreference.PREFER_HEVC_AV1 -> "av1,h265,h264"
        VideoCodecPreference.AUTO -> buildList {
            if (supportsHardwareAv1) add("av1")
            if (supportsHardwareHevc) add("h265")
            add("h264")
        }.joinToString(",")
    }

    companion object {
        const val MIME_AV1 = "video/av01"
        const val MIME_HEVC = "video/hevc"

        private val SOFTWARE_CODEC_PREFIXES = listOf(
            "omx.google.",
            "c2.android.",
            "omx.ffmpeg.",
            "c2.ffmpeg.",
            "omx.sec.avc.sw.",
            "omx.sec.hevc.sw.",
            "omx.qcom.video.decoder.hevcswvdec",
        )

        fun detect(): DeviceCodecCapabilities = runCatching {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val snapshots = codecList.codecInfos.map(::toSnapshot)
            fromSnapshots(snapshots)
        }.getOrElse {
            DeviceCodecCapabilities(
                supportsHardwareAv1 = false,
                supportsHardwareHevc = false,
            )
        }

        private fun toSnapshot(info: MediaCodecInfo): CodecDescriptorSnapshot {
            val hwApi29 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isHardwareAccelerated
            } else {
                null
            }
            val swApi29 = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isSoftwareOnly
            } else {
                null
            }
            return CodecDescriptorSnapshot(
                name = info.name.orEmpty(),
                isEncoder = info.isEncoder,
                supportedTypes = info.supportedTypes?.toList().orEmpty(),
                isHardwareAcceleratedApi29 = hwApi29,
                isSoftwareOnlyApi29 = swApi29,
            )
        }

        internal fun fromSnapshots(snapshots: List<CodecDescriptorSnapshot>): DeviceCodecCapabilities {
            var hasAv1 = false
            var hasHevc = false
            for (codec in snapshots) {
                if (codec.isEncoder || !isHardwareCodec(codec)) continue
                for (mime in codec.supportedTypes) {
                    if (mime.equals(MIME_AV1, ignoreCase = true)) hasAv1 = true
                    if (mime.equals(MIME_HEVC, ignoreCase = true)) hasHevc = true
                }
            }
            return DeviceCodecCapabilities(
                supportsHardwareAv1 = hasAv1,
                supportsHardwareHevc = hasHevc,
            )
        }

        internal fun isHardwareCodec(codec: CodecDescriptorSnapshot): Boolean {
            val nameOk = isHardwareDecoderName(codec.name)
            return when {
                codec.isSoftwareOnlyApi29 == true -> false
                codec.isHardwareAcceleratedApi29 != null -> codec.isHardwareAcceleratedApi29 && nameOk
                else -> nameOk
            }
        }

        internal fun isHardwareDecoderName(rawName: String): Boolean {
            val lower = rawName.trim().lowercase(Locale.ROOT)
            if (lower.isEmpty()) return false
            val hasSwPrefix = SOFTWARE_CODEC_PREFIXES.any { lower.startsWith(it) }
            val hasSwToken = lower.contains(".sw.") || lower.endsWith(".sw") || lower.contains("ffmpeg")
            return !hasSwPrefix && !hasSwToken
        }
    }
}
