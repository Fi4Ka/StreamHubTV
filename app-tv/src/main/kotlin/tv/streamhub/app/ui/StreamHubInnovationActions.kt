package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.network.CustomHlsRelayResolver
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.core.player.setMuted
import tv.streamhub.feature.companion.CompanionServerController

/** Enables or disables KF-1 "Звук в телефон 2.0" (24 kHz ADPCM tap -> companion server, muted TV output). */
fun applyPrivateAudioTap(
    enabled: Boolean,
    playerController: StreamPlayerController,
    companionController: CompanionServerController?,
) {
    if (enabled && companionController != null) {
        playerController.setPrivateAudioTap(true) { packet -> companionController.publishPrivateAudioPacket(packet) }
        playerController.setMuted(true)
    } else {
        playerController.setPrivateAudioTap(false, null)
        playerController.setMuted(false)
    }
}

/** Starts the companion HTTP/WS server if not already running so phones can connect for KF-1 private audio. */
fun StreamHubViewModel.ensureCompanionStartedForPrivateAudio() {
    val controller = companionController ?: return
    if (!controller.state.value.isRunning) {
        viewModelScope.launch { controller.start() }
    }
}

fun StreamHubViewModel.toggleSpoilerFreeVodMode() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(spoilerFreeVodMode = !current.spoilerFreeVodMode)
        }
    }
}

fun StreamHubViewModel.cycleActiveFamilyProfile() {
    val profiles = familyProfiles.value
    if (profiles.size <= 1) return
    viewModelScope.launch {
        var resolvedNextId = profiles.first().id
        settingsRepository.updateSettings { current ->
            val currentIdx = profiles.indexOfFirst { it.id == current.activeProfileId }.coerceAtLeast(0)
            val nextProfile = profiles[(currentIdx + 1) % profiles.size]
            resolvedNextId = nextProfile.id
            current.copy(activeProfileId = nextProfile.id)
        }
        onActiveProfileChanged(resolvedNextId)
        refreshCatalog()
    }
}

internal fun StreamHubViewModel.handleIncomingChatBatchForHype(batch: List<ChatMessage>) {
    val moment = chatHypeDetector.ingestBatch(batch) ?: return
    mutableLiveHypeMoments.value = chatHypeDetector.recentMoments()
    eventPillClearJob?.cancel()
    mutableInteractiveEventPill.value = "🔥 ХАЙП В ЧАТЕ: ${moment.topToken} • Нажмите OK → Хайлайты"
    eventPillClearJob = viewModelScope.launch {
        delay(6_000L)
        mutableInteractiveEventPill.value = null
    }
}

internal fun StreamHubViewModel.startCrossPlatformMirrorLookup(
    twitchChannel: Channel,
    title: String,
    categoryName: String,
) {
    if (twitchChannel.platform != Platform.TWITCH) return
    mirrorLookupJob?.cancel()
    val localPool = (catalogState.value.favoriteLiveStreams + catalogState.value.liveStreams)
        .distinctBy { it.channel.compositeKey }
    val localMatch = CrossPlatformMirrorMatcher.findMirrorInCandidates(
        twitchChannel = twitchChannel,
        twitchCategory = categoryName,
        twitchTitle = title,
        candidates = localPool,
    )
    if (localMatch != null) {
        mirrorLookupCache.put(twitchChannel.compositeKey, localMatch)
        updateMirrorIfSameChatChannel(twitchChannel, localMatch)
        return
    }
    val (cacheHit, cachedMirror) = mirrorLookupCache.getIfFresh(twitchChannel.compositeKey)
    if (cacheHit) {
        cachedMirror?.let { updateMirrorIfSameChatChannel(twitchChannel, it) }
        return
    }
    val vkProvider = providers.firstOrNull { it.platform == Platform.VK_VIDEO }
    val searchSlug = CrossPlatformMirrorMatcher.normalizeStreamerHandle(twitchChannel.slug)
    if (vkProvider == null || searchSlug.length < 3) return
    mirrorLookupJob = viewModelScope.launch {
        val channels = vkProvider.searchChannels(searchSlug, limit = 5).getOrDefault(emptyList())
        val matchedChannel = CrossPlatformMirrorMatcher.findLiveMirrorChannel(twitchChannel, channels)
        val mirrorStream = matchedChannel?.let { matched ->
            vkProvider.getLiveStreamsForChannels(listOf(matched.slug.ifBlank { matched.id }))
                .getOrDefault(emptyList())
                .firstOrNull()
                ?: StreamInfo(
                    channel = matched.copy(isLive = true),
                    title = title,
                    categoryName = categoryName,
                )
        }
        mirrorLookupCache.put(twitchChannel.compositeKey, mirrorStream)
        if (mirrorStream != null) {
            updateMirrorIfSameChatChannel(twitchChannel, mirrorStream)
        }
    }
}

fun StreamHubViewModel.switchToCrossPlatformMirrorVideo(mirror: StreamInfo) {
    val current = activePlayback.value ?: return
    val mirrorProvider = providers.firstOrNull { it.platform == mirror.channel.platform }
    if (mirrorProvider == null) {
        showTransientPlayerToast("Провайдер ${mirror.channel.platform.displayName} недоступен")
        return
    }
    resolveSourcesJob?.cancel()
    val originalVideo = current.hybridOriginalVideoChannel ?: current.channel
    activePlayback.value = current.copy(
        channel = mirror.channel,
        isLoading = true,
        sources = emptyList(),
        errorMessage = null,
        crossPlatformMirror = mirror,
        hybridOriginalVideoChannel = originalVideo,
    )
    diagnostics?.record(
        "Hybrid mirror: video=${mirror.channel.platform.shortBadge}/${mirror.channel.slug} " +
            "chat=${current.chatChannel.platform.shortBadge}/${current.chatChannel.slug}",
    )
    val videoBadge = mirror.channel.platform.shortBadge
    val chatBadge = current.chatChannel.platform.shortBadge
    showTransientPlayerToast("⚡ Видео: $videoBadge (без рекламы) + Чат: $chatBadge")
    resolveSourcesJob = launchChannelSourceResolution(mirrorProvider, mirror.channel)
}

fun StreamHubViewModel.restoreOriginalVideoFromHybrid() {
    val current = activePlayback.value ?: return
    val original = current.hybridOriginalVideoChannel ?: return
    val provider = providers.firstOrNull { it.platform == original.platform } ?: return
    resolveSourcesJob?.cancel()
    activePlayback.value = current.copy(
        channel = original,
        isLoading = true,
        sources = emptyList(),
        errorMessage = null,
        hybridOriginalVideoChannel = null,
    )
    showTransientPlayerToast("↩ Видео возвращено на ${original.platform.displayName}")
    resolveSourcesJob = launchChannelSourceResolution(provider, original)
}

internal fun StreamHubViewModel.findCachedLiveStream(channel: Channel): StreamInfo? {
    val catalog = catalogState.value
    val catStreams = categoryCatalogStreams.value.orEmpty()
    return (catalog.liveStreams + catalog.favoriteLiveStreams + catStreams)
        .firstOrNull { it.channel.compositeKey == channel.compositeKey }
}

fun StreamHubViewModel.refreshActiveLiveMetadata() {
    val current = activePlayback.value ?: return
    if (current.contentKind != tv.streamhub.core.domain.model.PlaybackContentKind.LIVE) return
    val channel = current.channel
    val provider = providers.firstOrNull { it.platform == channel.platform } ?: return
    viewModelScope.launch {
        val liveInfo = runCatching {
            provider.getLiveStreamsForChannels(listOf(channel.canonicalId)).getOrNull()?.firstOrNull()
        }.getOrNull() ?: return@launch
        updateActivePlaybackIfMatching(channel) { cur ->
            cur.copy(
                startedAtEpochMs = cur.startedAtEpochMs ?: liveInfo.startedAtEpochMs,
                viewerCount = if (liveInfo.viewerCount > 0) liveInfo.viewerCount else cur.viewerCount,
                categoryName = liveInfo.categoryName.ifBlank { cur.categoryName },
            )
        }
    }
}

internal fun StreamHubViewModel.launchChannelSourceResolution(
    provider: StreamPlatformProvider,
    channel: Channel,
) = viewModelScope.launch {
    val curPlayback = activePlayback.value
    if (curPlayback?.startedAtEpochMs == null || curPlayback.viewerCount <= 0) {
        launch {
            val liveInfo = runCatching {
                provider.getLiveStreamsForChannels(listOf(channel.canonicalId)).getOrNull()?.firstOrNull()
            }.getOrNull()
            if (liveInfo != null) {
                updateActivePlaybackIfMatching(channel) { cur ->
                    cur.copy(
                        startedAtEpochMs = cur.startedAtEpochMs ?: liveInfo.startedAtEpochMs,
                        viewerCount = if (liveInfo.viewerCount > 0) liveInfo.viewerCount else cur.viewerCount,
                        categoryName = cur.categoryName.ifBlank { liveInfo.categoryName },
                    )
                }
            }
        }
    }
    val currentSettings = uiState.value.settings
    val relaySource = CustomHlsRelayResolver.buildRelayPlaybackSource(
        rawTemplate = currentSettings.customHlsRelayUrl,
        platform = channel.platform,
        channelSlug = channel.canonicalId,
        scope = currentSettings.customHlsRelayScope,
        enabled = currentSettings.customHlsRelayEnabled,
    )
    provider.resolvePlaybackSources(channel)
        .onSuccess { directSources ->
            val mergedSources = if (relaySource != null) listOf(relaySource) + directSources else directSources
            updateActivePlaybackIfMatching(channel) {
                companionController?.setActivePlaybackSource(directSources.firstOrNull())
                it.copy(isLoading = false, sources = mergedSources, errorMessage = null)
            }
        }
        .onFailure { err ->
            updateActivePlaybackIfMatching(channel) {
                if (relaySource != null) {
                    companionController?.setActivePlaybackSource(relaySource)
                    it.copy(isLoading = false, sources = listOf(relaySource), errorMessage = null)
                } else {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.localizedMessage ?: "Не удалось получить поток трансляции",
                    )
                }
            }
        }
}

private fun StreamHubViewModel.updateMirrorIfSameChatChannel(
    twitchChannel: Channel,
    mirror: StreamInfo,
) {
    activePlayback.update { current ->
        if (current != null && current.chatChannel.compositeKey == twitchChannel.compositeKey) {
            current.copy(crossPlatformMirror = mirror)
        } else {
            current
        }
    }
}

private fun StreamHubViewModel.updateActivePlaybackIfMatching(
    channel: Channel,
    transform: (ActivePlaybackState) -> ActivePlaybackState,
) {
    val current = activePlayback.value ?: return
    if (current.channel.compositeKey == channel.compositeKey) {
        activePlayback.value = transform(current)
    }
}
