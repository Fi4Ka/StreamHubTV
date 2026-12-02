package tv.streamhub.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamProtocol
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class StreamPlayerController(
    context: Context,
    bufferProfile: PlayerBufferProfile = PlayerBufferProfile.BALANCED,
) {
    val exoPlayer: ExoPlayer = StreamPlayerFactory.create(context, bufferProfile)

    private val mutableUiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = mutableUiState.asStateFlow()

    private var sources: List<PlaybackSource> = emptyList()
    private var currentSourceIndex: Int = 0
    private var totalDroppedFrames: Int = 0

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableUiState.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            mutableUiState.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    stats = buildStatsSnapshot(),
                )
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val extracted = extractQualityOptions(tracks)
            mutableUiState.update {
                it.copy(
                    qualities = extracted,
                    stats = buildStatsSnapshot(),
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (currentSourceIndex + 1 < sources.size) {
                currentSourceIndex += 1
                prepareCurrentSource()
            } else {
                mutableUiState.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        errorMessage = error.localizedMessage ?: "Ошибка воспроизведения потока",
                        stats = buildStatsSnapshot(),
                    )
                }
            }
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long,
        ) {
            totalDroppedFrames += droppedFrames
        }
    }

    init {
        exoPlayer.addListener(playerListener)
        exoPlayer.addAnalyticsListener(analyticsListener)
    }

    fun play(playbackSources: List<PlaybackSource>) {
        if (playbackSources.isEmpty()) {
            mutableUiState.update {
                it.copy(
                    isBuffering = false,
                    errorMessage = "Нет доступных HLS/DASH потоков для воспроизведения",
                )
            }
            return
        }
        sources = playbackSources
        currentSourceIndex = 0
        totalDroppedFrames = 0
        prepareCurrentSource()
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
    }

    fun selectQuality(qualityId: String) {
        val chosen = mutableUiState.value.qualities.firstOrNull { it.id == qualityId }
            ?: VideoQualityOption.Auto

        val paramsBuilder = exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)

        if (chosen.maxHeightPx == null) {
            paramsBuilder.clearVideoSizeConstraints()
        } else {
            paramsBuilder.setMaxVideoSize(Int.MAX_VALUE, chosen.maxHeightPx)
            paramsBuilder.setMinVideoSize(0, (chosen.maxHeightPx - 120).coerceAtLeast(0))
        }

        exoPlayer.trackSelectionParameters = paramsBuilder.build()
        mutableUiState.update { it.copy(selectedQualityId = chosen.id) }
    }

    fun refreshStats() {
        mutableUiState.update { it.copy(stats = buildStatsSnapshot()) }
    }

    fun pause() {
        exoPlayer.pause()
    }

    fun release() {
        exoPlayer.removeListener(playerListener)
        exoPlayer.removeAnalyticsListener(analyticsListener)
        exoPlayer.release()
    }

    private fun prepareCurrentSource() {
        val source = sources.getOrNull(currentSourceIndex) ?: return
        mutableUiState.update {
            it.copy(
                isBuffering = true,
                errorMessage = null,
                activeSourceLabel = source.qualityLabel,
            )
        }
        val mediaSource = createMediaSource(source)
        exoPlayer.setMediaSource(mediaSource)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    private fun createMediaSource(source: PlaybackSource): MediaSource {
        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setUserAgent(PLAYER_USER_AGENT)
            .apply {
                if (source.headers.isNotEmpty()) {
                    setDefaultRequestProperties(source.headers)
                }
            }

        val mediaItem = MediaItem.fromUri(source.url)
        return when (source.protocol) {
            StreamProtocol.HLS -> HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)

            StreamProtocol.DASH -> DashMediaSource.Factory(dataSourceFactory)
                .createMediaSource(mediaItem)
        }
    }

    private fun extractQualityOptions(tracks: Tracks): List<VideoQualityOption> {
        val discoveredHeights = mutableMapOf<Int, Int>()
        tracks.groups
            .filter { it.type == C.TRACK_TYPE_VIDEO }
            .forEach { group -> collectSupportedVideoHeights(group, discoveredHeights) }

        val options = discoveredHeights.entries
            .sortedByDescending { it.key }
            .map { (height, bitrate) ->
                VideoQualityOption(
                    id = "h_$height",
                    label = formatQualityLabel(height, bitrate),
                    maxHeightPx = height,
                    bitrateKbps = bitrate.takeIf { it > 0 },
                )
            }

        return listOf(VideoQualityOption.Auto) + options
    }

    private fun collectSupportedVideoHeights(
        group: Tracks.Group,
        target: MutableMap<Int, Int>,
    ) {
        for (index in 0 until group.length) {
            if (!group.isTrackSupported(index)) continue
            val format = group.getTrackFormat(index)
            if (format.height > 0) {
                val bitrateKbps = if (format.bitrate > 0) format.bitrate / 1000 else 0
                if (bitrateKbps >= (target[format.height] ?: 0)) {
                    target[format.height] = bitrateKbps
                }
            }
        }
    }

    private fun buildStatsSnapshot(): PlayerStatsSnapshot {
        val video = exoPlayer.videoFormat
        val audio = exoPlayer.audioFormat
        val bufferedMs = (exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L)
        return PlayerStatsSnapshot(
            resolution = formatResolution(video?.width ?: 0, video?.height ?: 0),
            fps = formatFps(video?.frameRate ?: -1f),
            videoBitrateKbps = (video?.bitrate ?: 0).coerceAtLeast(0) / 1000,
            videoCodec = video?.codecs ?: video?.sampleMimeType ?: "—",
            audioCodec = audio?.codecs ?: audio?.sampleMimeType ?: "—",
            droppedFrames = totalDroppedFrames,
            bufferedMs = bufferedMs,
            playbackStateLabel = playbackStateLabel(exoPlayer.playbackState, exoPlayer.isPlaying),
        )
    }

    private fun formatResolution(width: Int, height: Int): String =
        if (width > 0 && height > 0) "${width}x${height}" else "—"

    private fun formatFps(frameRate: Float): String =
        if (frameRate > 0f) "${frameRate.roundToInt()} fps" else "—"

    private fun playbackStateLabel(state: Int, isPlaying: Boolean): String = when (state) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> if (isPlaying) "PLAYING" else "PAUSED"
        Player.STATE_ENDED -> "ENDED"
        else -> "UNKNOWN"
    }

    companion object {
        private const val PLAYER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Android TV) AppleWebKit/537.36 StreamHubTV/0.1"

        internal fun formatQualityLabel(heightPx: Int, bitrateKbps: Int): String {
            return if (bitrateKbps > 0) {
                "${heightPx}p (${bitrateKbps} kbps)"
            } else {
                "${heightPx}p"
            }
        }
    }
}
