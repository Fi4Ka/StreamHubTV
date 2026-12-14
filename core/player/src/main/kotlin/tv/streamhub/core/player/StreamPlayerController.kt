package tv.streamhub.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.session.MediaSession
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.PreferredVideoQuality
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.network.AppVersionConstants

@OptIn(UnstableApi::class)
class StreamPlayerController(
    context: Context,
    internal val bufferProfile: PlayerBufferProfile = PlayerBufferProfile.BALANCED,
    internal val okHttpClient: OkHttpClient? = null,
    handleAudioFocus: Boolean = true,
    enableMediaSession: Boolean = true,
    internal val detectAdBreaks: Boolean = true,
) {
    internal val audioTapProcessor = PcmAudioTapProcessor()
    val exoPlayer: ExoPlayer = StreamPlayerFactory.create(
        context = context,
        profile = bufferProfile,
        handleAudioFocus = handleAudioFocus,
        audioTapProcessor = audioTapProcessor,
    )
    private val mediaSession: MediaSession? = if (enableMediaSession) {
        runCatching {
            MediaSession.Builder(context.applicationContext, exoPlayer)
                .setId("streamhub_tv_${System.nanoTime()}")
                .build()
        }.getOrNull()
    } else {
        null
    }
    private val audioBoostController = AudioBoostController()
    internal val adBreakTracker = LiveAdBreakTracker(detectAdBreaks)

    internal val mutableUiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = mutableUiState.asStateFlow()

    internal var sources: List<PlaybackSource> = emptyList()
    internal var currentSourceIndex: Int = 0
    private var totalDroppedFrames: Int = 0
    private var maxVideoHeightCap: Int? = null
    private var maxVideoFpsCap: Int? = null
    internal var preferredVideoQuality: PreferredVideoQuality = PreferredVideoQuality.AUTO
    internal var hasManualQualityOverride: Boolean = false
    internal var selectedQualityOption: VideoQualityOption = VideoQualityOption.Auto
    internal var extraLiveOffsetMs: Long = 0L
    internal var initialStartPositionMs: Long = 0L
    private var pausedLiveAtMs: Long = 0L
    internal var isLivePlayback: Boolean = true
    private val timelineWindow = androidx.media3.common.Timeline.Window()

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableUiState.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onRenderedFirstFrame() {
            mutableUiState.update {
                it.copy(
                    hasRenderedFirstFrame = true,
                    reconnectAttempt = 0,
                )
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            mutableUiState.update {
                it.copy(
                    playbackState = playbackState,
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    reconnectAttempt = if (playbackState == Player.STATE_READY) 0 else it.reconnectAttempt,
                    stats = buildPlayerStatsSnapshot(exoPlayer, totalDroppedFrames),
                )
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val extracted = VideoQualitySelector.extractVideoQualityOptions(tracks)
            val resolvedTarget = resolveTrackChangeQualityTarget(extracted)
            if (resolvedTarget != null) {
                applyVideoTrackSelection(
                    exoPlayer = exoPlayer,
                    chosen = resolvedTarget,
                    bufferProfile = bufferProfile,
                    maxHeightCap = maxVideoHeightCap,
                    maxFpsCap = maxVideoFpsCap,
                    preferredQuality = preferredVideoQuality,
                )
            }
            mutableUiState.update { state ->
                val targetId = resolvedTarget?.id ?: state.selectedQualityId
                val validSelection = when {
                    extracted.any { it.id == targetId } -> targetId
                    hasManualQualityOverride && extracted.size <= 1 -> selectedQualityOption.id
                    else -> VideoQualityOption.AUTO_ID
                }
                state.copy(
                    qualities = extracted,
                    selectedQualityId = validSelection,
                    stats = buildPlayerStatsSnapshot(exoPlayer, totalDroppedFrames),
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                mutableUiState.update { it.copy(isBuffering = true, errorMessage = null) }
                exoPlayer.seekToDefaultPosition()
                exoPlayer.prepare()
                exoPlayer.playWhenReady = true
            } else if (currentSourceIndex + 1 < sources.size) {
                val resumePositionMs = if (!isLivePlayback) {
                    resolveVodResumePositionMs(exoPlayer.currentPosition, initialStartPositionMs)
                } else {
                    0L
                }
                currentSourceIndex += 1
                prepareCurrentSource(resumePositionMs = resumePositionMs)
            } else {
                mutableUiState.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        playbackState = exoPlayer.playbackState,
                        errorMessage = error.localizedMessage ?: "Ошибка воспроизведения потока",
                        stats = buildPlayerStatsSnapshot(exoPlayer, totalDroppedFrames),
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

        override fun onAudioSessionIdChanged(
            eventTime: AnalyticsListener.EventTime,
            audioSessionId: Int,
        ) {
            audioBoostController.onAudioSessionIdChanged(audioSessionId)
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: androidx.media3.common.Format,
            decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
        ) {
            mutableUiState.update { it.copy(stats = buildPlayerStatsSnapshot(exoPlayer, totalDroppedFrames)) }
        }
    }

    init {
        exoPlayer.addListener(playerListener)
        exoPlayer.addAnalyticsListener(analyticsListener)
    }

    fun play(
        playbackSources: List<PlaybackSource>,
        startPositionMs: Long = 0L,
        isLive: Boolean = true,
        preserveManualQuality: Boolean = false,
    ) {
        if (playbackSources.isEmpty()) {
            mutableUiState.update {
                it.copy(
                    isBuffering = false,
                    availableSources = emptyList(),
                    activeSourceIndex = 0,
                    errorMessage = "Нет доступных HLS/DASH потоков для воспроизведения",
                )
            }
            return
        }
        isLivePlayback = isLive
        if (!preserveManualQuality) {
            hasManualQualityOverride = false
            selectedQualityOption = VideoQualityOption.Auto
        }
        val activeQuality = if (hasManualQualityOverride) {
            selectedQualityOption
        } else {
            VideoQualityOption.Auto
        }
        sources = sortPlaybackSources(
            playbackSources = playbackSources,
            isLive = isLive,
            bufferProfile = bufferProfile,
        )
        currentSourceIndex = 0
        totalDroppedFrames = 0
        initialStartPositionMs = startPositionMs.coerceAtLeast(0L)
        exoPlayer.setPlaybackSpeed(DEFAULT_PLAYBACK_SPEED)
        applyVideoTrackSelection(
            exoPlayer = exoPlayer,
            chosen = activeQuality,
            bufferProfile = bufferProfile,
            maxHeightCap = maxVideoHeightCap,
            maxFpsCap = maxVideoFpsCap,
            preferredQuality = preferredVideoQuality,
        )
        mutableUiState.update {
            it.copy(
                availableSources = sources,
                activeSourceIndex = 0,
                selectedQualityId = activeQuality.id,
                playbackSpeed = DEFAULT_PLAYBACK_SPEED,
                reconnectAttempt = 0,
            )
        }
        prepareCurrentSource(resumePositionMs = initialStartPositionMs)
    }

    fun selectSourceIndex(index: Int) {
        if (index !in sources.indices || index == currentSourceIndex) return
        val resumePositionMs = if (!isLivePlayback) {
            resolveVodResumePositionMs(exoPlayer.currentPosition, initialStartPositionMs)
        } else {
            0L
        }
        currentSourceIndex = index
        prepareCurrentSource(resumePositionMs = resumePositionMs)
    }

    fun setPreferredVideoQuality(pref: PreferredVideoQuality) {
        preferredVideoQuality = pref
        hasManualQualityOverride = false
        selectedQualityOption = VideoQualityOption.Auto
        val currentOptions = mutableUiState.value.qualities
        val target = if (currentOptions.size > 1) {
            VideoQualitySelector.selectBestOption(currentOptions, pref)
        } else {
            VideoQualityOption.Auto
        }
        applyVideoTrackSelection(
            exoPlayer = exoPlayer,
            chosen = target,
            bufferProfile = bufferProfile,
            maxHeightCap = maxVideoHeightCap,
            maxFpsCap = maxVideoFpsCap,
            preferredQuality = pref,
        )
        mutableUiState.update { it.copy(selectedQualityId = target.id) }
    }

    fun seekByMs(deltaMs: Long, fromLiveEdge: Boolean = false): Boolean {
        if (!exoPlayer.isCurrentMediaItemSeekable) return false
        val duration = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L }
        val anchor = if (fromLiveEdge && duration != null) duration else exoPlayer.currentPosition
        val rawTarget = (anchor + deltaMs).coerceAtLeast(0L)
        val clamped = if (duration != null) rawTarget.coerceAtMost(duration) else rawTarget
        exoPlayer.seekTo(clamped)
        mutableUiState.update {
            it.copy(
                currentPositionMs = clamped,
                durationMs = duration ?: it.durationMs,
                isSeekable = true,
                isRewoundBehindLive = if (fromLiveEdge && deltaMs < 0L) true else it.isRewoundBehindLive,
            )
        }
        return true
    }

    fun setAudioOnly(enabled: Boolean) {
        if (mutableUiState.value.isAudioOnly == enabled) return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, enabled)
            .build()
        mutableUiState.update { it.copy(isAudioOnly = enabled) }
    }

    fun rewindLive30s(): Boolean {
        val currentPos = exoPlayer.currentPosition
        if (!exoPlayer.isCurrentMediaItemSeekable || currentPos <= MIN_REWINDABLE_POS_MS) {
            return false
        }
        val targetPos = (currentPos - HIGHLIGHT_REWIND_MS).coerceAtLeast(0L)
        exoPlayer.seekTo(targetPos)
        exoPlayer.setPlaybackSpeed(DEFAULT_PLAYBACK_SPEED)
        mutableUiState.update {
            it.copy(
                isRewoundBehindLive = true,
                playbackSpeed = DEFAULT_PLAYBACK_SPEED,
            )
        }
        return true
    }

    fun returnToLiveEdge(fastCatchup: Boolean = false) {
        if (fastCatchup && mutableUiState.value.isRewoundBehindLive) {
            exoPlayer.setPlaybackSpeed(FAST_CATCHUP_SPEED)
            mutableUiState.update { it.copy(playbackSpeed = FAST_CATCHUP_SPEED) }
            return
        }
        pausedLiveAtMs = 0L
        extraLiveOffsetMs = 0L
        exoPlayer.setPlaybackSpeed(DEFAULT_PLAYBACK_SPEED)
        if (isLivePlayback || exoPlayer.isCurrentMediaItemLive) {
            exoPlayer.seekToDefaultPosition()
        }
        if (!exoPlayer.playWhenReady) {
            exoPlayer.play()
        }
        mutableUiState.update {
            it.copy(
                isRewoundBehindLive = false,
                liveOffsetDeltaMs = 0L,
                playbackSpeed = DEFAULT_PLAYBACK_SPEED,
            )
        }
    }

    fun adjustLiveOffsetMs(deltaMs: Long) {
        val nextOffset = (extraLiveOffsetMs + deltaMs).coerceIn(MIN_SYNC_OFFSET_MS, MAX_SYNC_OFFSET_MS)
        extraLiveOffsetMs = nextOffset
        mutableUiState.update { it.copy(liveOffsetDeltaMs = nextOffset) }
        if (exoPlayer.isCurrentMediaItemSeekable && deltaMs != 0L) {
            val shifted = (exoPlayer.currentPosition - deltaMs).coerceAtLeast(0L)
            exoPlayer.seekTo(shifted)
        }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) {
            if (isLivePlayback) {
                pausedLiveAtMs = System.currentTimeMillis()
            }
            exoPlayer.pause()
        } else {
            val pausedForMs = if (isLivePlayback && pausedLiveAtMs > 0L) {
                System.currentTimeMillis() - pausedLiveAtMs
            } else {
                0L
            }
            pausedLiveAtMs = 0L
            if (pausedForMs >= PAUSE_BEHIND_LIVE_THRESHOLD_MS) {
                mutableUiState.update { it.copy(isRewoundBehindLive = true) }
            }
            exoPlayer.play()
        }
    }

    fun selectQuality(qualityId: String) {
        val chosen = mutableUiState.value.qualities.firstOrNull { it.id == qualityId }
            ?: VideoQualityOption.Auto
        hasManualQualityOverride = true
        selectedQualityOption = chosen
        applyVideoTrackSelection(
            exoPlayer = exoPlayer,
            chosen = chosen,
            bufferProfile = bufferProfile,
            maxHeightCap = maxVideoHeightCap,
            maxFpsCap = maxVideoFpsCap,
            preferredQuality = preferredVideoQuality,
        )
        mutableUiState.update { it.copy(selectedQualityId = chosen.id) }
    }

    fun setTunneledPlaybackEnabled(enabled: Boolean) {
        val selector = exoPlayer.trackSelector as? DefaultTrackSelector ?: return
        if (selector.parameters.tunnelingEnabled != enabled) {
            selector.parameters = selector.buildUponParameters()
                .setTunnelingEnabled(enabled)
                .build()
        }
    }

    fun setAudioBoostDb(boostDb: Int) {
        audioBoostController.setBoostDb(exoPlayer.audioSessionId, boostDb)
    }

    fun setVolume(volume: Float) {
        exoPlayer.volume = volume.coerceIn(0f, 1f)
    }

    fun setPrivateAudioTap(enabled: Boolean, onPacket: ((ByteArray) -> Unit)? = null) {
        audioTapProcessor.setTap(enabled, onPacket)
    }

    fun setMaxVideoCap(maxHeightPx: Int?, maxFps: Int? = null) {
        maxVideoHeightCap = maxHeightPx?.takeIf { it > 0 }
        maxVideoFpsCap = maxFps?.takeIf { it > 0 }
        val currentSelected = mutableUiState.value.qualities.firstOrNull {
            it.id == mutableUiState.value.selectedQualityId
        } ?: VideoQualityOption.Auto
        if (currentSelected.maxHeightPx == null) {
            applyVideoTrackSelection(
                exoPlayer = exoPlayer,
                chosen = VideoQualityOption.Auto,
                bufferProfile = bufferProfile,
                maxHeightCap = maxVideoHeightCap,
                maxFpsCap = maxVideoFpsCap,
                preferredQuality = preferredVideoQuality,
            )
        }
    }

    fun refreshStats(includeFullStats: Boolean = true) {
        val currentState = mutableUiState.value
        val observedRanges = adBreakTracker.observedRanges
        val hasAdWork = isLivePlayback && detectAdBreaks &&
            (observedRanges.isNotEmpty() || currentState.isAdBreakActive)
        if (!includeFullStats && !hasAdWork) return

        val pdtMs = resolveProgramDateTimeMs(exoPlayer, timelineWindow)
        val (adStillActive, adRemainingSec) = evaluateAdBreakState(hasAdWork, observedRanges, pdtMs)
        if (!includeFullStats) {
            if (currentState.isAdBreakActive != adStillActive || currentState.adBreakRemainingSec != adRemainingSec) {
                mutableUiState.update { it.copy(isAdBreakActive = adStillActive, adBreakRemainingSec = adRemainingSec) }
            }
            return
        }
        val durationMs = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        mutableUiState.update {
            it.copy(
                playbackState = exoPlayer.playbackState,
                stats = buildPlayerStatsSnapshot(exoPlayer, totalDroppedFrames),
                programDateTimeMs = pdtMs,
                currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
                durationMs = durationMs,
                isSeekable = exoPlayer.isCurrentMediaItemSeekable,
                isAdBreakActive = adStillActive,
                adBreakRemainingSec = adRemainingSec,
            )
        }
    }

    fun pause() {
        exoPlayer.pause()
    }

    fun resumeToLiveEdge() {
        if (sources.isEmpty()) return
        exoPlayer.setPlaybackSpeed(DEFAULT_PLAYBACK_SPEED)
        if (exoPlayer.isCurrentMediaItemLive) {
            exoPlayer.seekToDefaultPosition()
        }
        exoPlayer.playWhenReady = true
        if (exoPlayer.playbackState == Player.STATE_IDLE) {
            exoPlayer.prepare()
        }
        mutableUiState.update {
            it.copy(
                isRewoundBehindLive = false,
                playbackSpeed = DEFAULT_PLAYBACK_SPEED,
            )
        }
    }

    fun release() {
        audioTapProcessor.setTap(false, null)
        audioBoostController.release()
        runCatching { mediaSession?.release() }
        exoPlayer.removeListener(playerListener)
        exoPlayer.removeAnalyticsListener(analyticsListener)
        exoPlayer.release()
    }

    companion object {
        const val USER_RELAY_CONNECT_TIMEOUT_MS = 3_500L
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        internal const val DEFAULT_PLAYBACK_SPEED = 1f
        internal const val MIN_PLAYBACK_SPEED = 0.25f
        internal const val MAX_PLAYBACK_SPEED = 3.0f
        private const val HIGHLIGHT_REWIND_MS = 30_000L
        private const val MIN_REWINDABLE_POS_MS = 4_000L
        private const val PAUSE_BEHIND_LIVE_THRESHOLD_MS = 5_000L
        private const val FAST_CATCHUP_SPEED = 1.25f
        private const val MIN_SYNC_OFFSET_MS = -15_000L
        private const val MAX_SYNC_OFFSET_MS = 15_000L
        private const val SYNC_DEADBAND_MS = 400L

        fun computeCoStreamSyncDeltaMs(
            primaryPdtMs: Long?,
            secondaryPdtMs: Long?,
        ): Long? {
            if (primaryPdtMs == null || secondaryPdtMs == null) return null
            val rawDelta = secondaryPdtMs - primaryPdtMs
            return if (kotlin.math.abs(rawDelta) < SYNC_DEADBAND_MS) {
                0L
            } else {
                rawDelta.coerceIn(MIN_SYNC_OFFSET_MS, MAX_SYNC_OFFSET_MS)
            }
        }

        internal fun sortPlaybackSources(
            playbackSources: List<PlaybackSource>,
            isLive: Boolean,
            bufferProfile: PlayerBufferProfile,
        ): List<PlaybackSource> = if (isLive && bufferProfile == PlayerBufferProfile.LOW_LATENCY) {
            playbackSources.sortedWith(
                compareByDescending<PlaybackSource> { it.isUserRelay }
                    .thenByDescending { it.isLowLatency },
            )
        } else {
            playbackSources.sortedByDescending { it.isUserRelay }
        }

        internal fun resolveVodResumePositionMs(
            currentPositionMs: Long,
            initialStartPositionMs: Long,
        ): Long = currentPositionMs.takeIf { it > 0L } ?: initialStartPositionMs.coerceAtLeast(0L)
    }
}

fun StreamPlayerController.setPlaybackSpeed(speed: Float) {
    val safeSpeed = speed.coerceIn(
        StreamPlayerController.MIN_PLAYBACK_SPEED,
        StreamPlayerController.MAX_PLAYBACK_SPEED,
    )
    exoPlayer.setPlaybackSpeed(safeSpeed)
    mutableUiState.update { it.copy(playbackSpeed = safeSpeed) }
}

fun StreamPlayerController.toggleAudioOnly() {
    setAudioOnly(!uiState.value.isAudioOnly)
}

fun StreamPlayerController.setMuted(muted: Boolean) {
    setVolume(if (muted) 0f else 1f)
}

fun StreamPlayerController.setReconnectAttempt(attempt: Int) {
    mutableUiState.update { it.copy(reconnectAttempt = attempt.coerceAtLeast(0)) }
}

private fun StreamPlayerController.resolveTrackChangeQualityTarget(
    extracted: List<VideoQualityOption>,
): VideoQualityOption? = when {
    hasManualQualityOverride -> {
        if (selectedQualityOption.id == VideoQualityOption.AUTO_ID || extracted.size <= 1) {
            null
        } else {
            VideoQualitySelector.matchSavedManualOption(extracted, selectedQualityOption)
                ?.also { selectedQualityOption = it }
        }
    }
    preferredVideoQuality != PreferredVideoQuality.AUTO -> {
        VideoQualitySelector.selectBestOption(extracted, preferredVideoQuality)
            .takeIf { it.id != VideoQualityOption.AUTO_ID && it.id != mutableUiState.value.selectedQualityId }
    }
    else -> null
}

private fun StreamPlayerController.prepareCurrentSource(resumePositionMs: Long = initialStartPositionMs) {
    val source = sources.getOrNull(currentSourceIndex) ?: return
    extraLiveOffsetMs = 0L
    val generation = adBreakTracker.nextGeneration()
    mutableUiState.update {
        it.copy(
            isBuffering = true,
            hasRenderedFirstFrame = false,
            isRewoundBehindLive = false,
            isAdBreakActive = false,
            adBreakRemainingSec = 0,
            liveOffsetDeltaMs = 0L,
            errorMessage = null,
            availableSources = sources,
            activeSourceIndex = currentSourceIndex,
            activeSourceLabel = source.qualityLabel,
        )
    }
    val mediaSource = buildLiveMediaSource(
        source = source,
        bufferProfile = bufferProfile,
        okHttpClient = okHttpClient,
        userAgent = AppVersionConstants.USER_AGENT,
        isLive = isLivePlayback,
        detectAdBreaks = detectAdBreaks,
        onAdRangesObserved = { ranges, endPdtMs ->
            adBreakTracker.onObserved(generation, isLivePlayback, ranges, endPdtMs)
        },
    )
    exoPlayer.setMediaSource(mediaSource)
    if (resumePositionMs > 0L) {
        exoPlayer.seekTo(resumePositionMs)
    }
    exoPlayer.prepare()
    exoPlayer.playWhenReady = true
}

private fun evaluateAdBreakState(
    hasAdWork: Boolean,
    observedAdRanges: List<AdTimeRange>,
    pdtMs: Long?,
): Pair<Boolean, Int> {
    val activeAdRange = if (hasAdWork && pdtMs != null) {
        AdBreakDetector.findActiveAdRange(observedAdRanges, pdtMs)
    } else {
        null
    }
    val remaining = if (activeAdRange != null && pdtMs != null) {
        ((activeAdRange.endPdtMs - pdtMs) / 1_000L).toInt().coerceAtLeast(1)
    } else {
        0
    }
    return (activeAdRange != null) to remaining
}

private fun resolveProgramDateTimeMs(
    exoPlayer: ExoPlayer,
    timelineWindow: androidx.media3.common.Timeline.Window,
): Long? {
    val timeline = exoPlayer.currentTimeline
    if (timeline.isEmpty) return null
    val windowIdx = exoPlayer.currentMediaItemIndex
    if (windowIdx !in 0 until timeline.windowCount) return null
    timeline.getWindow(windowIdx, timelineWindow)
    val startMs = timelineWindow.windowStartTimeMs
    return if (startMs != C.TIME_UNSET && startMs > 0L) startMs + exoPlayer.currentPosition else null
}

@OptIn(UnstableApi::class)
private fun buildPlayerStatsSnapshot(
    exoPlayer: ExoPlayer,
    totalDroppedFrames: Int,
): PlayerStatsSnapshot {
    val video = exoPlayer.videoFormat
    val audio = exoPlayer.audioFormat
    val rawFrameRate = (video?.frameRate ?: 0f).takeIf { it.isFinite() && it > 0f } ?: 0f
    val bufferedMs = (exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L)
    val liveLatencyMs = if (exoPlayer.isCurrentMediaItemLive) {
        exoPlayer.currentLiveOffset.takeIf { it != C.TIME_UNSET && it >= 0L }
    } else {
        null
    }
    return PlayerStatsSnapshot(
        resolution = formatVideoResolution(video?.width ?: 0, video?.height ?: 0),
        fps = formatVideoFps(rawFrameRate),
        videoFrameRateRaw = rawFrameRate,
        videoBitrateKbps = (video?.bitrate ?: 0).coerceAtLeast(0) / 1000,
        videoCodec = video?.codecs ?: video?.sampleMimeType ?: "—",
        audioCodec = audio?.codecs ?: audio?.sampleMimeType ?: "—",
        droppedFrames = totalDroppedFrames,
        bufferedMs = bufferedMs,
        liveLatencyMs = liveLatencyMs,
        playbackStateLabel = mapPlaybackStateLabel(exoPlayer.playbackState, exoPlayer.isPlaying),
    )
}

@OptIn(UnstableApi::class)
private fun buildHttpDataSourceFactory(
    source: PlaybackSource,
    okHttpClient: OkHttpClient?,
    userAgent: String,
): DataSource.Factory {
    if (okHttpClient != null) {
        val effectiveClient = if (source.isUserRelay) {
            okHttpClient.newBuilder()
                .connectTimeout(StreamPlayerController.USER_RELAY_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
        } else {
            okHttpClient
        }
        return OkHttpDataSource.Factory(effectiveClient)
            .setUserAgent(userAgent)
            .apply {
                if (source.headers.isNotEmpty()) {
                    setDefaultRequestProperties(source.headers)
                }
            }
    }
    val connectTimeoutMs = if (source.isUserRelay) {
        StreamPlayerController.USER_RELAY_CONNECT_TIMEOUT_MS.toInt()
    } else {
        StreamPlayerController.DEFAULT_CONNECT_TIMEOUT_MS
    }
    return DefaultHttpDataSource.Factory()
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(connectTimeoutMs)
        .setReadTimeoutMs(20_000)
        .setUserAgent(userAgent)
        .apply {
            if (source.headers.isNotEmpty()) {
                setDefaultRequestProperties(source.headers)
            }
        }
}

@OptIn(UnstableApi::class)
private fun buildLiveMediaSource(
    source: PlaybackSource,
    bufferProfile: PlayerBufferProfile,
    okHttpClient: OkHttpClient?,
    userAgent: String,
    isLive: Boolean = true,
    detectAdBreaks: Boolean = true,
    onAdRangesObserved: (List<AdTimeRange>, Long) -> Unit = { _, _ -> },
): MediaSource {
    val dataSourceFactory = buildHttpDataSourceFactory(source, okHttpClient, userAgent)
    val mediaItemBuilder = MediaItem.Builder().setUri(source.url)
    if (isLive) {
        val baseTargetMs = PlayerBufferConfig.liveTargetOffsetMsFor(bufferProfile)
        val targetOffsetMs = if (source.isLowLatency) {
            baseTargetMs
        } else {
            baseTargetMs.coerceAtLeast(PlayerBufferConfig.LIVE_OFFSET_BALANCED_MS)
        }
        mediaItemBuilder.setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(targetOffsetMs)
                .setMinPlaybackSpeed(PlayerBufferConfig.LIVE_CATCHUP_MIN_SPEED)
                .setMaxPlaybackSpeed(PlayerBufferConfig.LIVE_CATCHUP_MAX_SPEED)
                .build(),
        )
    }
    val mediaItem = mediaItemBuilder.build()
    return when (source.protocol) {
        StreamProtocol.HLS -> HlsMediaSource.Factory(dataSourceFactory)
            .setAllowChunklessPreparation(true)
            .apply {
                if (isLive && detectAdBreaks) {
                    setPlaylistParserFactory(AdBreakHlsPlaylistParserFactory(onAdRangesObserved))
                }
            }
            .createMediaSource(mediaItem)

        StreamProtocol.DASH -> DashMediaSource.Factory(dataSourceFactory)
            .createMediaSource(mediaItem)

        StreamProtocol.MP4 -> ProgressiveMediaSource.Factory(dataSourceFactory)
            .createMediaSource(mediaItem)
    }
}

private fun formatVideoResolution(width: Int, height: Int): String =
    if (width > 0 && height > 0) "${width}x$height" else "—"

private fun formatVideoFps(frameRate: Float): String =
    if (frameRate > 0f) "${frameRate.roundToInt()} fps" else "—"

private fun mapPlaybackStateLabel(state: Int, isPlaying: Boolean): String = when (state) {
    Player.STATE_IDLE -> "IDLE"
    Player.STATE_BUFFERING -> "BUFFERING"
    Player.STATE_READY -> if (isPlaying) "PLAYING" else "PAUSED"
    Player.STATE_ENDED -> "ENDED"
    else -> "UNKNOWN"
}
