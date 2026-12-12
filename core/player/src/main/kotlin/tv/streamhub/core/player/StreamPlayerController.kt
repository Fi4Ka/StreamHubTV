package tv.streamhub.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamProtocol
import kotlin.math.roundToInt

internal data class VideoTrackCandidate(
    val groupIndex: Int,
    val trackIndex: Int,
    val heightPx: Int,
    val frameRate: Float,
    val bitrateBps: Int,
)

private data class QualityVariantKey(
    val heightPx: Int,
    val fpsBucket: Int?,
)

@OptIn(UnstableApi::class)
class StreamPlayerController(
    context: Context,
    private val bufferProfile: PlayerBufferProfile = PlayerBufferProfile.BALANCED,
    private val okHttpClient: OkHttpClient? = null,
    handleAudioFocus: Boolean = true,
    enableMediaSession: Boolean = true,
    private val detectAdBreaks: Boolean = true,
) {
    val exoPlayer: ExoPlayer = StreamPlayerFactory.create(
        context = context,
        profile = bufferProfile,
        handleAudioFocus = handleAudioFocus,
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

    private val mutableUiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = mutableUiState.asStateFlow()

    private var sources: List<PlaybackSource> = emptyList()
    private var currentSourceIndex: Int = 0
    private var totalDroppedFrames: Int = 0
    private var maxVideoHeightCap: Int? = null
    private var maxVideoFpsCap: Int? = null
    private var extraLiveOffsetMs: Long = 0L
    private var initialStartPositionMs: Long = 0L
    private var pausedLiveAtMs: Long = 0L
    private var isLivePlayback: Boolean = true
    private val adRangesLock = Any()
    @Volatile
    private var playbackGeneration: Long = 0L
    @Volatile
    private var observedAdRanges: List<AdTimeRange> = emptyList()
    private val timelineWindow = androidx.media3.common.Timeline.Window()

    private fun handleObservedAdRanges(
        generation: Long,
        ranges: List<AdTimeRange>,
        playlistEndPdtMs: Long,
    ) {
        if (!detectAdBreaks || !isLivePlayback || generation != playbackGeneration) return
        synchronized(adRangesLock) {
            if (generation != playbackGeneration) return
            observedAdRanges = AdBreakDetector.mergeRecentRanges(
                existing = observedAdRanges,
                incoming = ranges,
                referencePdtMs = playlistEndPdtMs,
            )
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableUiState.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onRenderedFirstFrame() {
            mutableUiState.update { it.copy(hasRenderedFirstFrame = true) }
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
            val extracted = extractVideoQualityOptions(tracks)
            mutableUiState.update { state ->
                val validSelection = if (extracted.any { it.id == state.selectedQualityId }) {
                    state.selectedQualityId
                } else {
                    VideoQualityOption.AUTO_ID
                }
                state.copy(
                    qualities = extracted,
                    selectedQualityId = validSelection,
                    stats = buildStatsSnapshot(),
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
            mutableUiState.update { it.copy(stats = buildStatsSnapshot()) }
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
    ) {
        if (playbackSources.isEmpty()) {
            mutableUiState.update {
                it.copy(
                    isBuffering = false,
                    errorMessage = "Нет доступных HLS/DASH потоков для воспроизведения",
                )
            }
            return
        }
        isLivePlayback = isLive
        sources = if (isLive && bufferProfile == PlayerBufferProfile.LOW_LATENCY) {
            playbackSources.sortedByDescending { it.isLowLatency }
        } else {
            playbackSources
        }
        currentSourceIndex = 0
        totalDroppedFrames = 0
        initialStartPositionMs = startPositionMs.coerceAtLeast(0L)
        val resetParams = exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        applyVideoCapConstraints(resetParams, maxVideoHeightCap, maxVideoFpsCap)
        exoPlayer.trackSelectionParameters = resetParams.build()
        mutableUiState.update { it.copy(selectedQualityId = VideoQualityOption.AUTO_ID) }
        prepareCurrentSource()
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
        exoPlayer.setPlaybackSpeed(1f)
        mutableUiState.update { it.copy(isRewoundBehindLive = true) }
        return true
    }

    fun returnToLiveEdge(fastCatchup: Boolean = false) {
        if (fastCatchup && mutableUiState.value.isRewoundBehindLive) {
            exoPlayer.setPlaybackSpeed(FAST_CATCHUP_SPEED)
            return
        }
        pausedLiveAtMs = 0L
        extraLiveOffsetMs = 0L
        exoPlayer.setPlaybackSpeed(1f)
        if (isLivePlayback || exoPlayer.isCurrentMediaItemLive) {
            exoPlayer.seekToDefaultPosition()
        }
        if (!exoPlayer.playWhenReady) {
            exoPlayer.play()
        }
        mutableUiState.update { it.copy(isRewoundBehindLive = false, liveOffsetDeltaMs = 0L) }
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

        val paramsBuilder = exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)

        if (chosen.maxHeightPx == null) {
            applyVideoCapConstraints(paramsBuilder, maxVideoHeightCap, maxVideoFpsCap)
        } else {
            val override = resolveVideoTrackOverride(exoPlayer.currentTracks, chosen)
            if (override != null) {
                paramsBuilder
                    .clearVideoSizeConstraints()
                    .setMaxVideoFrameRate(Int.MAX_VALUE)
                    .setOverrideForType(override)
            } else {
                paramsBuilder.setMaxVideoSize(Int.MAX_VALUE, chosen.maxHeightPx)
                paramsBuilder.setMinVideoSize(0, (chosen.maxHeightPx - 120).coerceAtLeast(0))
                paramsBuilder.setMaxVideoFrameRate(chosen.fpsBucket ?: Int.MAX_VALUE)
            }
        }

        exoPlayer.trackSelectionParameters = paramsBuilder.build()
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

    fun setMaxVideoCap(maxHeightPx: Int?, maxFps: Int? = null) {
        maxVideoHeightCap = maxHeightPx?.takeIf { it > 0 }
        maxVideoFpsCap = maxFps?.takeIf { it > 0 }
        val builder = exoPlayer.trackSelectionParameters.buildUpon()
        applyVideoCapConstraints(builder, maxVideoHeightCap, maxVideoFpsCap)
        exoPlayer.trackSelectionParameters = builder.build()
    }

    fun refreshStats(includeFullStats: Boolean = true) {
        val currentState = mutableUiState.value
        val hasAdWork = isLivePlayback && detectAdBreaks &&
            (observedAdRanges.isNotEmpty() || currentState.isAdBreakActive)
        if (!includeFullStats && !hasAdWork) return

        val pdtMs = resolveProgramDateTimeMs(exoPlayer, timelineWindow)
        val (adStillActive, adRemainingSec) = evaluateAdBreakState(hasAdWork, observedAdRanges, pdtMs)
        if (!includeFullStats) {
            if (currentState.isAdBreakActive != adStillActive || currentState.adBreakRemainingSec != adRemainingSec) {
                mutableUiState.update { it.copy(isAdBreakActive = adStillActive, adBreakRemainingSec = adRemainingSec) }
            }
            return
        }
        val durationMs = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        mutableUiState.update {
            it.copy(
                stats = buildStatsSnapshot(),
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
        exoPlayer.setPlaybackSpeed(1f)
        if (exoPlayer.isCurrentMediaItemLive) {
            exoPlayer.seekToDefaultPosition()
        }
        exoPlayer.playWhenReady = true
        if (exoPlayer.playbackState == Player.STATE_IDLE) {
            exoPlayer.prepare()
        }
        mutableUiState.update { it.copy(isRewoundBehindLive = false) }
    }

    fun release() {
        audioBoostController.release()
        runCatching { mediaSession?.release() }
        exoPlayer.removeListener(playerListener)
        exoPlayer.removeAnalyticsListener(analyticsListener)
        exoPlayer.release()
    }

    private fun prepareCurrentSource() {
        val source = sources.getOrNull(currentSourceIndex) ?: return
        extraLiveOffsetMs = 0L
        val generation = synchronized(adRangesLock) {
            playbackGeneration += 1L
            observedAdRanges = emptyList()
            playbackGeneration
        }
        mutableUiState.update {
            it.copy(
                isBuffering = true,
                hasRenderedFirstFrame = false,
                isRewoundBehindLive = false,
                isAdBreakActive = false,
                adBreakRemainingSec = 0,
                liveOffsetDeltaMs = 0L,
                errorMessage = null,
                activeSourceLabel = source.qualityLabel,
            )
        }
        val mediaSource = buildLiveMediaSource(
            source = source,
            bufferProfile = bufferProfile,
            okHttpClient = okHttpClient,
            userAgent = PLAYER_USER_AGENT,
            isLive = isLivePlayback,
            detectAdBreaks = detectAdBreaks,
            onAdRangesObserved = { ranges, endPdtMs -> handleObservedAdRanges(generation, ranges, endPdtMs) },
        )
        exoPlayer.setMediaSource(mediaSource)
        if (initialStartPositionMs > 0L) {
            exoPlayer.seekTo(initialStartPositionMs)
        }
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    private fun buildStatsSnapshot(): PlayerStatsSnapshot =
        buildPlayerStatsSnapshot(exoPlayer, totalDroppedFrames)

    companion object {
        private const val PLAYER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Android TV) AppleWebKit/537.36 StreamHubTV/1.2.2"
        private const val HIGH_FPS_THRESHOLD = 48f
        private const val FPS_BUCKET_HIGH = 60
        private const val FPS_BUCKET_STANDARD = 30
        private const val HIGHLIGHT_REWIND_MS = 30_000L
        private const val MIN_REWINDABLE_POS_MS = 4_000L
        private const val PAUSE_BEHIND_LIVE_THRESHOLD_MS = 5_000L
        private const val FAST_CATCHUP_SPEED = 1.25f
        private const val MIN_SYNC_OFFSET_MS = -15_000L
        private const val MAX_SYNC_OFFSET_MS = 15_000L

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

        private const val SYNC_DEADBAND_MS = 400L

        internal fun normalizeFpsBucket(frameRate: Float): Int? = when {
            frameRate <= 0f -> null
            frameRate >= HIGH_FPS_THRESHOLD -> FPS_BUCKET_HIGH
            else -> FPS_BUCKET_STANDARD
        }

        internal fun buildQualityOptions(candidates: List<VideoTrackCandidate>): List<VideoQualityOption> {
            val bestByVariant = LinkedHashMap<QualityVariantKey, VideoTrackCandidate>()
            candidates.forEach { candidate ->
                val key = QualityVariantKey(
                    heightPx = candidate.heightPx,
                    fpsBucket = normalizeFpsBucket(candidate.frameRate),
                )
                val existing = bestByVariant[key]
                if (existing == null || candidate.bitrateBps >= existing.bitrateBps) {
                    bestByVariant[key] = candidate
                }
            }

            val options = bestByVariant.entries
                .sortedWith(
                    compareByDescending<Map.Entry<QualityVariantKey, VideoTrackCandidate>> { it.key.heightPx }
                        .thenByDescending { it.key.fpsBucket ?: 0 }
                        .thenByDescending { it.value.bitrateBps },
                )
                .map { (key, candidate) ->
                    val bitrateKbps = candidate.bitrateBps / 1000
                    val fpsSuffix = key.fpsBucket ?: 0
                    VideoQualityOption(
                        id = "v_${key.heightPx}_${fpsSuffix}_g${candidate.groupIndex}_t${candidate.trackIndex}",
                        label = formatQualityLabel(
                            heightPx = key.heightPx,
                            bitrateKbps = bitrateKbps,
                            fpsBucket = key.fpsBucket,
                        ),
                        maxHeightPx = key.heightPx,
                        fpsBucket = key.fpsBucket,
                        bitrateKbps = bitrateKbps.takeIf { it > 0 },
                        groupIndex = candidate.groupIndex,
                        trackIndex = candidate.trackIndex,
                    )
                }

            return listOf(VideoQualityOption.Auto) + options
        }

        internal fun formatQualityLabel(
            heightPx: Int,
            bitrateKbps: Int,
            fpsBucket: Int? = null,
        ): String {
            val base = if (fpsBucket != null) "${heightPx}p${fpsBucket}" else "${heightPx}p"
            return if (bitrateKbps > 0) "$base (${bitrateKbps} kbps)" else base
        }
    }
}

fun StreamPlayerController.toggleAudioOnly() {
    setAudioOnly(!uiState.value.isAudioOnly)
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
private fun buildLiveMediaSource(
    source: PlaybackSource,
    bufferProfile: PlayerBufferProfile,
    okHttpClient: OkHttpClient?,
    userAgent: String,
    isLive: Boolean = true,
    detectAdBreaks: Boolean = true,
    onAdRangesObserved: (List<AdTimeRange>, Long) -> Unit = { _, _ -> },
): MediaSource {
    val dataSourceFactory: DataSource.Factory = if (okHttpClient != null) {
        OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent(userAgent)
            .apply {
                if (source.headers.isNotEmpty()) {
                    setDefaultRequestProperties(source.headers)
                }
            }
    } else {
        DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setUserAgent(userAgent)
            .apply {
                if (source.headers.isNotEmpty()) {
                    setDefaultRequestProperties(source.headers)
                }
            }
    }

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

@OptIn(UnstableApi::class)
private fun extractVideoQualityOptions(tracks: Tracks): List<VideoQualityOption> {
    val candidates = mutableListOf<VideoTrackCandidate>()
    tracks.groups.forEachIndexed { groupIdx, group ->
        if (group.type == C.TRACK_TYPE_VIDEO) {
            collectSupportedVideoCandidates(groupIdx, group, candidates)
        }
    }
    return StreamPlayerController.buildQualityOptions(candidates)
}

@OptIn(UnstableApi::class)
private fun collectSupportedVideoCandidates(
    groupIdx: Int,
    group: Tracks.Group,
    target: MutableList<VideoTrackCandidate>,
) {
    for (trackIdx in 0 until group.length) {
        if (!group.isTrackSupported(trackIdx)) continue
        val format = group.getTrackFormat(trackIdx)
        if (format.height > 0) {
            target += VideoTrackCandidate(
                groupIndex = groupIdx,
                trackIndex = trackIdx,
                heightPx = format.height,
                frameRate = format.frameRate,
                bitrateBps = format.bitrate.coerceAtLeast(0),
            )
        }
    }
}

@OptIn(UnstableApi::class)
private fun resolveVideoTrackOverride(
    tracks: Tracks,
    chosen: VideoQualityOption,
): TrackSelectionOverride? = findDirectVideoTrackOverride(tracks, chosen)
    ?: findFallbackVideoTrackOverride(tracks, chosen)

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
        group.isTrackSupported(trackIdx) &&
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
            if (!group.isTrackSupported(trackIdx)) continue
            val format = group.getTrackFormat(trackIdx)
            val sameVariant = format.height == chosen.maxHeightPx &&
                StreamPlayerController.normalizeFpsBucket(format.frameRate) == chosen.fpsBucket
            if (sameVariant && format.bitrate >= bestBitrate) {
                bestGroup = group
                bestTrackIndex = trackIdx
                bestBitrate = format.bitrate
            }
        }
    }
    return bestGroup?.let { TrackSelectionOverride(it.mediaTrackGroup, bestTrackIndex) }
}

private fun applyVideoCapConstraints(
    builder: androidx.media3.common.TrackSelectionParameters.Builder,
    maxHeightCap: Int?,
    maxFpsCap: Int?,
) {
    if (maxHeightCap != null) {
        builder.setMaxVideoSize(Int.MAX_VALUE, maxHeightCap)
    } else {
        builder.clearVideoSizeConstraints()
    }
    builder.setMaxVideoFrameRate(maxFpsCap ?: Int.MAX_VALUE)
}

private fun formatVideoResolution(width: Int, height: Int): String =
    if (width > 0 && height > 0) "${width}x${height}" else "—"

private fun formatVideoFps(frameRate: Float): String =
    if (frameRate > 0f) "${frameRate.roundToInt()} fps" else "—"

private fun mapPlaybackStateLabel(state: Int, isPlaying: Boolean): String = when (state) {
    Player.STATE_IDLE -> "IDLE"
    Player.STATE_BUFFERING -> "BUFFERING"
    Player.STATE_READY -> if (isPlaying) "PLAYING" else "PAUSED"
    Player.STATE_ENDED -> "ENDED"
    else -> "UNKNOWN"
}
