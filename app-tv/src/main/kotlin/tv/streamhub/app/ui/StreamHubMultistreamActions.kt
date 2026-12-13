package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel as CoroutineChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.WatchHistoryEntry
import tv.streamhub.core.domain.provider.StreamPlatformProvider

fun StreamHubViewModel.openSecondaryStream(stream: StreamInfo) {
    secondaryResolveJob?.cancel()
    secondaryChatJob?.cancel()
    onClearAllImageCaches()
    onClearTvEmoteCache()
    val channel = stream.channel
    mutableSecondaryPlayback.value = ActivePlaybackState(
        channel = channel,
        title = stream.title,
        categoryName = stream.categoryName,
        isLoading = true,
    )
    diagnostics?.record("Multistream open: ${channel.platform.shortBadge}/${channel.slug}")
    val provider = providers.firstOrNull { it.platform == channel.platform }
    if (provider == null) {
        mutableSecondaryPlayback.update { it?.copy(isLoading = false, errorMessage = "Провайдер не найден") }
        return
    }
    secondaryResolveJob = viewModelScope.launch {
        provider.resolvePlaybackSources(channel)
            .onSuccess { sources ->
                mutableSecondaryPlayback.update { cur ->
                    if (cur == null || cur.channel.compositeKey != channel.compositeKey) {
                        cur
                    } else {
                        cur.copy(isLoading = false, sources = sources, errorMessage = null)
                    }
                }
            }
            .onFailure { err ->
                mutableSecondaryPlayback.update { cur ->
                    if (cur == null || cur.channel.compositeKey != channel.compositeKey) {
                        cur
                    } else {
                        cur.copy(isLoading = false, errorMessage = err.localizedMessage ?: "Ошибка 2-го окна")
                    }
                }
            }
    }
    secondaryChatJob = startSecondaryCrossChat(provider, channel)
}

fun StreamHubViewModel.closeSecondaryStream() {
    secondaryResolveJob?.cancel()
    secondaryResolveJob = null
    secondaryChatJob?.cancel()
    secondaryChatJob = null
    mutableSecondaryPlayback.value = null
}

fun StreamHubViewModel.toggleUnifiedCrossChat() {
    val next = !mutableUnifiedCrossChat.value
    mutableUnifiedCrossChat.value = next
    showTransientPlayerToast(if (next) "Кросс-чат Multistream: ВКЛ" else "Кросс-чат Multistream: только 1-е окно")
}

fun StreamHubViewModel.swapMultistreamWindows() {
    val primary = activePlayback.value ?: return
    val secondary = mutableSecondaryPlayback.value ?: return
    if (secondary.isLoading) return
    val oldPrimaryAsStream = StreamInfo(
        channel = primary.channel,
        title = primary.title,
        categoryName = primary.categoryName,
    )
    openChannel(
        channel = secondary.channel,
        title = secondary.title,
        categoryName = secondary.categoryName,
    )
    openSecondaryStream(oldPrimaryAsStream)
    showTransientPlayerToast("Окна поменялись местами")
}

internal fun StreamHubViewModel.handleChatHighlightMessage(message: ChatMessage) {
    val raidSlug = message.raidTargetSlug
    if (!raidSlug.isNullOrBlank()) {
        raidClearJob?.cancel()
        mutableActiveRaidAlert.value = RaidAlertInfo(
            platform = message.platform,
            targetSlug = raidSlug,
            targetDisplayName = message.raidTargetDisplayName ?: raidSlug,
            viewerCount = message.raidViewerCount ?: 0,
        )
        raidClearJob = viewModelScope.launch {
            delay(RAID_ALERT_DURATION_MS)
            mutableActiveRaidAlert.value = null
        }
        return
    }
    if (message.isSystemHighlight) {
        if (uiState.value.settings.hideChatBots &&
            tv.streamhub.core.chatui.ChatMessageFilter.isKnownBot(message.authorName)
        ) {
            return
        }
        eventPillClearJob?.cancel()
        val label = "${message.authorName}: ${message.text}".take(MAX_EVENT_PILL_CHARS)
        mutableInteractiveEventPill.value = label
        eventPillClearJob = viewModelScope.launch {
            delay(EVENT_PILL_DURATION_MS)
            mutableInteractiveEventPill.value = null
        }
    }
}

fun StreamHubViewModel.acceptRaidAlert() {
    val raid = mutableActiveRaidAlert.value ?: return
    dismissRaidAlert()
    openChannel(
        channel = Channel(
            id = raid.targetSlug,
            platform = raid.platform,
            slug = raid.targetSlug,
            displayName = raid.targetDisplayName,
            isLive = true,
        ),
    )
    showTransientPlayerToast("Переход по рейду → ${raid.targetDisplayName}")
}

fun StreamHubViewModel.dismissRaidAlert() {
    raidClearJob?.cancel()
    mutableActiveRaidAlert.value = null
}

fun StreamHubViewModel.switchToLastChannel(): Boolean {
    val target = previousPlayback ?: return false
    openChannel(
        channel = target.channel,
        title = target.title,
        categoryName = target.categoryName,
    )
    showTransientPlayerToast("↩ ${target.channel.displayName}")
    return true
}

fun StreamHubViewModel.togglePhoneOffloadChat() {
    val controller = companionController ?: return
    val enableOffload = !controller.state.value.phoneOffloadEnabled
    controller.setPhoneOffloadEnabled(enableOffload)
    if (enableOffload) {
        val currentMode = uiState.value.settings.chatDisplayMode
        if (currentMode != ChatDisplayMode.HIDDEN) {
            preOffloadChatMode = currentMode
        }
        viewModelScope.launch {
            settingsRepository.setChatDisplayMode(ChatDisplayMode.HIDDEN)
        }
        onClearTvEmoteCache()
        diagnostics?.record("Zero-RAM Phone Offload enabled")
        showTransientPlayerToast("Чат выгружен на телефон (ОЗУ ТВ очищено)")
    } else {
        val restoredMode = if (preOffloadChatMode == ChatDisplayMode.HIDDEN) {
            ChatDisplayMode.OVERLAY
        } else {
            preOffloadChatMode
        }
        viewModelScope.launch {
            settingsRepository.setChatDisplayMode(restoredMode)
        }
        diagnostics?.record("Zero-RAM Phone Offload disabled")
        showTransientPlayerToast("Чат возвращён на экран ТВ")
    }
}

internal fun StreamHubViewModel.recordWatchHistoryAsync(
    channel: Channel,
    title: String,
    categoryName: String,
) {
    val historyRepo = watchHistoryRepository ?: return
    viewModelScope.launch {
        runCatching {
            historyRepo.recordWatched(
                WatchHistoryEntry(
                    platform = channel.platform,
                    channelId = channel.id,
                    slug = channel.slug,
                    displayName = channel.displayName,
                    title = title,
                    categoryName = categoryName,
                    avatarUrl = channel.avatarUrl,
                    lastWatchedAtEpochMs = System.currentTimeMillis(),
                    externalUserId = channel.externalUserId,
                ),
            )
        }
    }
}

private fun StreamHubViewModel.startSecondaryCrossChat(
    provider: StreamPlatformProvider,
    channel: Channel,
) = viewModelScope.launch {
    val incoming = CoroutineChannel<ChatMessage>(
        capacity = SECONDARY_CHAT_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    launch {
        try {
            provider.observeChat(channel)
                .catch { /* Ignore transient secondary chat errors */ }
                .collect { msg -> incoming.trySend(msg) }
        } finally {
            incoming.close()
        }
    }
    while (true) {
        val first = incoming.receiveCatching().getOrNull() ?: break
        delay(StreamHubViewModel.CHAT_BATCH_WINDOW_MS)
        val batch = mutableListOf(first)
        while (true) {
            val next = incoming.tryReceive().getOrNull() ?: break
            batch += next
        }
        val activeSecondary = mutableSecondaryPlayback.value
        val match = activeSecondary != null && activeSecondary.channel.compositeKey == channel.compositeKey
        if (match && mutableUnifiedCrossChat.value) {
            companionController?.relayChatMessages(batch)
            mutableActiveChatMessages.update { current ->
                mergeChatMessageBatch(current, batch, StreamHubViewModel.MAX_CHAT_MESSAGES)
            }
        }
    }
}

private const val SECONDARY_CHAT_BUFFER = 256
private const val RAID_ALERT_DURATION_MS = 18_000L
private const val EVENT_PILL_DURATION_MS = 8_000L
private const val MAX_EVENT_PILL_CHARS = 96
