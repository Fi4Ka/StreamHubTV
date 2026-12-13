package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.PlaybackContentKind
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.domain.model.VodProgressEntry

private const val VOD_PROGRESS_SAVE_STEP_MS = 10_000L
private const val VOD_RESUME_MIN_MS = 15_000L
private const val VOD_END_RESET_MARGIN_MS = 30_000L

fun StreamHubViewModel.openChannelProfile(channel: Channel) {
    closePlayer()
    vodProfileJob?.cancel()
    mutableChannelProfile.value = ChannelProfileUiState(channel = channel, isLoading = true)
    val provider = providers.firstOrNull { it.platform == channel.platform }
    if (provider == null) {
        mutableChannelProfile.value = ChannelProfileUiState(
            channel = channel,
            isLoading = false,
            errorMessage = "Провайдер ${channel.platform.displayName} недоступен",
        )
        return
    }
    vodProfileJob = viewModelScope.launch {
        val (vodsRes, clipsRes) = supervisorScope {
            val vodsDef = async { provider.getChannelVods(channel, limit = 16) }
            val clipsDef = async { provider.getChannelClips(channel, limit = 16) }
            vodsDef.await() to clipsDef.await()
        }
        val vods = vodsRes.getOrDefault(emptyList())
        val clips = clipsRes.getOrDefault(emptyList())
        val progressMap = loadVodProgressMap(vods)
        val err = if (vods.isEmpty() && clips.isEmpty()) {
            vodsRes.exceptionOrNull()?.localizedMessage ?: clipsRes.exceptionOrNull()?.localizedMessage
        } else {
            null
        }
        mutableChannelProfile.value = ChannelProfileUiState(
            channel = channel,
            isLoading = false,
            vods = vods,
            clips = clips,
            vodProgressByKey = progressMap,
            errorMessage = err,
        )
    }
}

private suspend fun StreamHubViewModel.loadVodProgressMap(
    vods: List<VodInfo>,
): Map<String, VodProgressEntry> {
    val repo = vodProgressRepository ?: return emptyMap()
    if (vods.isEmpty()) return emptyMap()
    return withContext(Dispatchers.IO) {
        val map = LinkedHashMap<String, VodProgressEntry>(vods.size)
        vods.forEach { vod ->
            runCatching { repo.getProgress(vod.compositeKey) }.getOrNull()?.let { entry ->
                if (entry.positionMs > 0L && entry.durationMs > 0L) {
                    map[vod.compositeKey] = entry
                }
            }
        }
        map
    }
}

fun StreamHubViewModel.closeChannelProfile() {
    vodProfileJob?.cancel()
    vodProfileJob = null
    returnChannelProfile = null
    mutableChannelProfile.value = null
}

fun StreamHubViewModel.openVod(vod: VodInfo) {
    val savedProfile = mutableChannelProfile.value
    vodProfileJob?.cancel()
    vodProfileJob = null
    mutableChannelProfile.value = null
    closePlayer()
    returnChannelProfile = savedProfile
    diagnostics?.record("Open VOD: ${vod.platform.shortBadge}/${vod.id}")
    activePlayback.value = ActivePlaybackState(
        channel = vod.channel,
        title = vod.title,
        categoryName = vod.categoryName,
        isLoading = true,
        contentKind = PlaybackContentKind.VOD,
        vodInfo = vod,
    )
    val provider = providers.firstOrNull { it.platform == vod.platform }
    if (provider == null) {
        activePlayback.update { it?.copy(isLoading = false, errorMessage = "Провайдер не найден") }
        return
    }
    vodReplayEngine = VodChatReplayEngine { offsetSec, cursor ->
        provider.fetchVodChatChunk(vod, offsetSec, cursor)
    }
    lastSavedVodPosMs = 0L
    lastVodHeatmapBufferVersion = -1L
    emoteLoadJob?.cancel()
    emoteLoadJob = viewModelScope.launch {
        runCatching { emoteRegistry.loadChannelEmotes(vod.channel) }
    }
    resolveSourcesJob = viewModelScope.launch {
        val savedPos = runCatching {
            vodProgressRepository?.getProgress(vod.compositeKey)
        }.getOrNull()?.let { progress ->
            val nearEnd = progress.durationMs > 0L &&
                progress.positionMs + VOD_END_RESET_MARGIN_MS >= progress.durationMs
            if (progress.positionMs >= VOD_RESUME_MIN_MS && !nearEnd) progress.positionMs else 0L
        } ?: 0L

        provider.resolveVodSources(vod)
            .onSuccess { sources ->
                activePlayback.update { current ->
                    if (current?.vodInfo?.compositeKey != vod.compositeKey) {
                        current
                    } else {
                        current.copy(
                            isLoading = false,
                            sources = sources,
                            startPositionMs = savedPos,
                            errorMessage = null,
                        )
                    }
                }
            }
            .onFailure { err ->
                activePlayback.update { current ->
                    if (current?.vodInfo?.compositeKey != vod.compositeKey) {
                        current
                    } else {
                        current.copy(
                            isLoading = false,
                            errorMessage = err.localizedMessage ?: "Не удалось открыть запись",
                        )
                    }
                }
            }
    }
}

fun StreamHubViewModel.openClip(clip: ClipInfo) {
    val url = clip.playbackUrl?.takeIf { it.startsWith("https://") }
    if (url == null) {
        showTransientPlayerToast("Видеопоток клипа недоступен")
        return
    }
    val savedProfile = mutableChannelProfile.value
    vodProfileJob?.cancel()
    vodProfileJob = null
    mutableChannelProfile.value = null
    closePlayer()
    returnChannelProfile = savedProfile
    diagnostics?.record("Open Clip: ${clip.platform.shortBadge}/${clip.id}")
    val protocol = when {
        url.contains(".m3u8", ignoreCase = true) -> StreamProtocol.HLS
        url.contains(".mpd", ignoreCase = true) -> StreamProtocol.DASH
        else -> StreamProtocol.MP4
    }
    val source = PlaybackSource(
        url = url,
        protocol = protocol,
        qualityLabel = "${clip.platform.shortBadge} Клип",
        isLowLatency = false,
    )
    activePlayback.value = ActivePlaybackState(
        channel = clip.channel,
        title = clip.title,
        categoryName = clip.creatorName.takeIf { it.isNotBlank() }?.let { "Клип от $it" }.orEmpty(),
        isLoading = false,
        sources = listOf(source),
        contentKind = PlaybackContentKind.CLIP,
    )
}

fun StreamHubViewModel.onVodPositionTick(positionMs: Long, durationMs: Long) {
    val playback = activePlayback.value ?: return
    if (playback.contentKind != PlaybackContentKind.VOD) return
    val vod = playback.vodInfo ?: return
    val engine = vodReplayEngine
    if (engine != null && vodChatSyncJob?.isActive != true) {
        vodChatSyncJob = viewModelScope.launch {
            val visible = engine.syncToPositionMs(positionMs)
            val version = engine.bufferVersion
            val heatmap = if (version != lastVodHeatmapBufferVersion) {
                lastVodHeatmapBufferVersion = version
                val snapshot = engine.snapshotBufferedMessages()
                withContext(Dispatchers.Default) {
                    VodHypeHeatmapBuilder.build(messages = snapshot, durationMs = durationMs)
                }
            } else {
                null
            }
            if (activePlayback.value?.vodInfo?.compositeKey == vod.compositeKey) {
                mutableActiveChatMessages.value = visible
                if (heatmap != null && heatmap.isNotEmpty()) {
                    mutableVodHypeHeatmap.value = heatmap
                }
            }
        }
    }
    if (kotlin.math.abs(positionMs - lastSavedVodPosMs) >= VOD_PROGRESS_SAVE_STEP_MS && positionMs > 0L) {
        lastSavedVodPosMs = positionMs
        val repo = vodProgressRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                repo.saveProgress(
                    VodProgressEntry(
                        vodKey = vod.compositeKey,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }
}
