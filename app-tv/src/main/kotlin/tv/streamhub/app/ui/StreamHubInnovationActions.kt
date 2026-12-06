package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.network.CustomHlsRelayResolver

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
    val currentId = uiState.value.settings.activeProfileId
    val currentIdx = profiles.indexOfFirst { it.id == currentId }.coerceAtLeast(0)
    val nextProfile = profiles[(currentIdx + 1) % profiles.size]
    viewModelScope.launch {
        onActiveProfileChanged(nextProfile.id)
        settingsRepository.updateSettings { current ->
            current.copy(activeProfileId = nextProfile.id)
        }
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

internal fun StreamHubViewModel.launchChannelSourceResolution(
    provider: StreamPlatformProvider,
    channel: Channel,
) = viewModelScope.launch {
    val relaySource = CustomHlsRelayResolver.buildRelayPlaybackSource(
        rawTemplate = uiState.value.settings.customHlsRelayUrl,
        platform = channel.platform,
        channelSlug = channel.canonicalId,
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

private fun StreamHubViewModel.updateActivePlaybackIfMatching(
    channel: Channel,
    transform: (ActivePlaybackState) -> ActivePlaybackState,
) {
    val current = activePlayback.value ?: return
    if (current.channel.compositeKey == channel.compositeKey) {
        activePlayback.value = transform(current)
    }
}
