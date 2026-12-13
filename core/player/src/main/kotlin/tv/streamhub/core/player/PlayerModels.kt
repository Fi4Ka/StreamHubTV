package tv.streamhub.core.player

import androidx.media3.common.Player
import tv.streamhub.core.domain.model.PlaybackSource

data class VideoQualityOption(
    val id: String,
    val label: String,
    val maxHeightPx: Int? = null,
    val fpsBucket: Int? = null,
    val bitrateKbps: Int? = null,
    val groupIndex: Int? = null,
    val trackIndex: Int? = null,
    val codecLabel: String? = null,
    val exceedsCapabilities: Boolean = false,
) {
    companion object {
        const val AUTO_ID = "auto"

        val Auto = VideoQualityOption(
            id = AUTO_ID,
            label = "Авто",
            maxHeightPx = null,
            fpsBucket = null,
            bitrateKbps = null,
        )
    }
}

data class PlayerStatsSnapshot(
    val resolution: String = "—",
    val fps: String = "—",
    val videoFrameRateRaw: Float = 0f,
    val videoBitrateKbps: Int = 0,
    val videoCodec: String = "—",
    val audioCodec: String = "—",
    val droppedFrames: Int = 0,
    val bufferedMs: Long = 0L,
    val liveLatencyMs: Long? = null,
    val playbackStateLabel: String = "IDLE",
)

enum class VideoResizeMode(val label: String) {
    FIT("Вписать"),
    ZOOM("Зум"),
    FILL("Растянуть"),
}

enum class MultistreamLayoutMode(val label: String) {
    SPLIT_50_50("50/50"),
    PIP_80_20("PiP 80/20"),
    AUDIO_MIX("Аудио-микс"),
}

data class PlayerUiState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = true,
    val hasRenderedFirstFrame: Boolean = false,
    val isAudioOnly: Boolean = false,
    val isRewoundBehindLive: Boolean = false,
    val liveOffsetDeltaMs: Long = 0L,
    val programDateTimeMs: Long? = null,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isSeekable: Boolean = false,
    val isAdBreakActive: Boolean = false,
    val adBreakRemainingSec: Int = 0,
    val errorMessage: String? = null,
    val activeSourceLabel: String = "",
    val availableSources: List<PlaybackSource> = emptyList(),
    val activeSourceIndex: Int = 0,
    val qualities: List<VideoQualityOption> = listOf(VideoQualityOption.Auto),
    val selectedQualityId: String = VideoQualityOption.AUTO_ID,
    val playbackSpeed: Float = 1f,
    val playbackState: Int = Player.STATE_IDLE,
    val reconnectAttempt: Int = 0,
    val stats: PlayerStatsSnapshot = PlayerStatsSnapshot(),
)
