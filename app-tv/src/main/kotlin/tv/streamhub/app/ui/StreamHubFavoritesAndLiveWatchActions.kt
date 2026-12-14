package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FamilyProfileFilter
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.canonicalChannelKey

private const val UNDO_FAVORITE_TIMEOUT_MS = 5_000L
private const val LIVE_WATCHER_INTERVAL_MS = 180_000L
private const val LIVE_TOAST_DURATION_MS = 8_000L

/** Toggle whether [channel] is pinned at the front of Favorites. */
fun StreamHubViewModel.togglePinFavorite(channel: Channel) {
    val key = channel.compositeKey
    viewModelScope.launch {
        if (!favoritesRepository.isFavorite(channel.platform, channel.id)) {
            favoritesRepository.addFavorite(
                FavoriteChannel(
                    platform = channel.platform,
                    channelId = channel.id,
                    slug = channel.slug,
                    displayName = channel.displayName,
                    avatarUrl = channel.avatarUrl,
                    externalUserId = channel.externalUserId,
                ),
            )
            syncAddedFavoriteLiveStatus(channel)
        }
        settingsRepository.updateSettings { current ->
            val updated = if (key in current.pinnedFavoriteKeys) {
                current.pinnedFavoriteKeys - key
            } else {
                current.pinnedFavoriteKeys + key
            }
            current.copy(pinnedFavoriteKeys = updated)
        }
    }
}

/** Remove favorite with a 5-second undo toast banner. */
fun StreamHubViewModel.removeFavoriteWithUndo(platform: Platform, channelId: String) {
    val key = canonicalChannelKey(platform, channelId)
    val snapshot = uiState.value.favorites.firstOrNull { it.compositeKey == key }
    removeFavorite(platform, channelId)
    if (snapshot == null) return
    undoRemovalJob?.cancel()
    mutablePendingUndoFavorite.value = snapshot
    undoRemovalJob = viewModelScope.launch {
        delay(UNDO_FAVORITE_TIMEOUT_MS)
        if (mutablePendingUndoFavorite.value?.compositeKey == snapshot.compositeKey) {
            mutablePendingUndoFavorite.value = null
        }
    }
}

fun StreamHubViewModel.undoRemoveFavorite() {
    val pending = mutablePendingUndoFavorite.value ?: return
    undoRemovalJob?.cancel()
    mutablePendingUndoFavorite.value = null
    viewModelScope.launch {
        favoritesRepository.addFavorite(pending)
        syncAddedFavoriteLiveStatus(pending.toChannel())
    }
}

fun StreamHubViewModel.toggleFavoriteWithUndo(channel: Channel) {
    if (channel.compositeKey in uiState.value.favoriteKeys) {
        removeFavoriteWithUndo(channel.platform, channel.canonicalId)
    } else {
        toggleFavorite(channel)
    }
}

/** Open [target] as secondary Multistream window, or start it as primary if player isn't active yet. */
internal fun StreamHubViewModel.openAsSecondWindowFromContext(target: ChannelContextMenuTarget) {
    val stream = target.stream ?: StreamInfo(
        channel = target.channel,
        title = target.channel.liveTitle ?: target.channel.displayName,
        categoryName = target.channel.liveCategoryName.orEmpty(),
        viewerCount = target.channel.liveViewerCount ?: 0,
        thumbnailUrl = target.channel.previewImageUrl,
    )
    if (activePlayback.value != null) {
        openSecondaryStream(stream)
    } else {
        openStream(stream)
    }
}

fun StreamHubViewModel.dismissLiveFavoriteNotification() {
    liveToastClearJob?.cancel()
    mutableLiveFavoriteToast.value = null
}

/**
 * Foreground-only 3-minute watcher (no background Services): takes a baseline snapshot of
 * currently online favorites first, then notifies on offline -> live transitions for 8s.
 */
internal suspend fun StreamHubViewModel.runForegroundFavoriteLiveWatcher() {
    while (true) {
        pollAndNotifyNewlyLiveFavorites()
        delay(LIVE_WATCHER_INTERVAL_MS)
    }
}

private suspend fun StreamHubViewModel.pollAndNotifyNewlyLiveFavorites() {
    val favorites = runCatching { favoritesRepository.observeFavorites().first() }
        .getOrDefault(emptyList())
    if (favorites.isEmpty()) return
    val liveNow = pollFavoritesLiveSnapshot(favorites)
    val liveKeys = liveNow.mapTo(HashSet(liveNow.size)) { it.channel.compositeKey }
    val previous = lastLiveFavoriteKeys
    lastLiveFavoriteKeys = liveKeys
    if (previous == null) return
    val activeProfile = activeFamilyProfile.value
    val activeKey = activePlayback.value?.channel?.compositeKey
    val newlyLive = liveNow.firstOrNull { stream ->
        stream.channel.compositeKey !in previous &&
            stream.channel.compositeKey != activeKey &&
            FamilyProfileFilter.isStreamAllowed(stream, activeProfile)
    } ?: return
    showLiveFavoriteOnlineToast(newlyLive)
}

private fun StreamHubViewModel.showLiveFavoriteOnlineToast(stream: StreamInfo) {
    liveToastClearJob?.cancel()
    mutableLiveFavoriteToast.value = stream
    liveToastClearJob = viewModelScope.launch {
        delay(LIVE_TOAST_DURATION_MS)
        if (mutableLiveFavoriteToast.value?.channel?.compositeKey == stream.channel.compositeKey) {
            mutableLiveFavoriteToast.value = null
        }
    }
}

private suspend fun StreamHubViewModel.pollFavoritesLiveSnapshot(
    favorites: List<FavoriteChannel>,
): List<StreamInfo> {
    val result = ArrayList<StreamInfo>()
    favorites.groupBy { it.platform }.forEach { (platform, items) ->
        val provider = providers.firstOrNull { it.platform == platform } ?: return@forEach
        val ids = items.map { it.slug.ifBlank { it.channelId } }
        result += provider.getLiveStreamsForChannels(ids).getOrDefault(emptyList())
    }
    return result
}

/** Resolve playback sources for a Mosaic 2x2 active cell without touching primary player state. */
suspend fun StreamHubViewModel.resolveMosaicSlotSources(stream: StreamInfo): List<PlaybackSource> {
    val provider = providers.firstOrNull { it.platform == stream.channel.platform } ?: return emptyList()
    return provider.resolvePlaybackSources(stream.channel).getOrDefault(emptyList())
}

/** Sort favorites with pinned channels first while keeping relative order in each group. */
internal fun sortFavoritesWithPinnedFirst(
    favorites: List<FavoriteChannel>,
    pinnedKeys: Set<String>,
): List<FavoriteChannel> {
    if (pinnedKeys.isEmpty() || favorites.size <= 1) return favorites
    val (pinned, rest) = favorites.partition { it.compositeKey in pinnedKeys }
    return if (pinned.isEmpty()) favorites else pinned + rest
}

internal fun sortStreamsWithPinnedFirst(
    streams: List<StreamInfo>,
    pinnedKeys: Set<String>,
): List<StreamInfo> {
    if (pinnedKeys.isEmpty() || streams.size <= 1) return streams
    val (pinned, rest) = streams.partition { it.channel.compositeKey in pinnedKeys }
    return if (pinned.isEmpty()) streams else pinned + rest
}
