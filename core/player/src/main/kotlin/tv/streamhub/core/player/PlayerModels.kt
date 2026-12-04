package tv.streamhub.core.player

data class VideoQualityOption(
    val id: String,
    val label: String,
    val maxHeightPx: Int? = null,
    val fpsBucket: Int? = null,
    val bitrateKbps: Int? = null,
    val groupIndex: Int? = null,
    val trackIndex: Int? = null,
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

data class PlayerUiState(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = true,
    val errorMessage: String? = null,
    val activeSourceLabel: String = "",
    val qualities: List<VideoQualityOption> = listOf(VideoQualityOption.Auto),
    val selectedQualityId: String = VideoQualityOption.AUTO_ID,
    val stats: PlayerStatsSnapshot = PlayerStatsSnapshot(),
)
