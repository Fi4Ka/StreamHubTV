package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import tv.streamhub.app.system.OtaReleaseInfo
import tv.streamhub.app.system.OtaUpdateUiState
import tv.streamhub.core.domain.model.AdBreakBehavior
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.DnsOverHttpsMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamLanguageFilter
import tv.streamhub.core.domain.provider.CatalogBrowseCapableProvider
import tv.streamhub.core.domain.provider.CatalogFilterCapableProvider
import tv.streamhub.feature.companion.CompanionPlayerAction
import tv.streamhub.feature.companion.CompanionRemoteCommand

fun StreamHubViewModel.cycleAudioBoostDb() {
    val steps = listOf(0, 3, 6, 9, 12)
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = steps.firstOrNull { it > current.audioBoostDb } ?: 0
            current.copy(audioBoostDb = next)
        }
    }
}

fun StreamHubViewModel.toggleClockOverlay() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(showClockOverlay = !current.showClockOverlay)
        }
    }
}

fun StreamHubViewModel.toggleHideChatBots() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(hideChatBots = !current.hideChatBots)
        }
    }
}

fun StreamHubViewModel.toggleHideChatCommands() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(hideChatCommands = !current.hideChatCommands)
        }
    }
}

fun StreamHubViewModel.selectHomeLanguage(language: StreamLanguageFilter) {
    if (selectedHomeLanguage.value == language) return
    selectedHomeLanguage.value = language
    categoryFetchJob?.cancel()
    categoryCatalogStreams.value = null
    mutableIsCategoryLoading.value = false
    viewModelScope.launch {
        settingsRepository.updateSettings { it.copy(preferredHomeLanguage = language) }
    }
    refreshCatalog()
}

fun StreamHubViewModel.selectHomeCategory(category: String?) {
    val next = if (category.isNullOrBlank() || selectedHomeCategory.value.equals(category, ignoreCase = true)) {
        null
    } else {
        category.trim()
    }
    selectedHomeCategory.value = next
    categoryFetchJob?.cancel()
    categoryCatalogStreams.value = null
    if (next == null) {
        mutableIsCategoryLoading.value = false
    } else {
        loadStreamsForCategory(next)
    }
}

internal fun StreamHubViewModel.loadStreamsForCategory(category: String) {
    categoryFetchJob?.cancel()
    categoryFetchJob = viewModelScope.launch {
        mutableIsCategoryLoading.value = true
        val langIso = selectedHomeLanguage.value.isoCode
        val nextCursors = LinkedHashMap<Platform, String>()
        val remoteResults = supervisorScope {
            providers.map { provider ->
                async {
                    when (provider) {
                        is CatalogBrowseCapableProvider -> provider.platform to provider.getStreamsPage(
                            limit = CATALOG_PAGE_SIZE,
                            language = langIso,
                            category = category,
                            cursor = null,
                        ).getOrNull()
                        is CatalogFilterCapableProvider -> {
                            val list = provider.getFilteredStreams(
                                limit = CATALOG_PAGE_SIZE,
                                language = langIso,
                                category = category,
                            ).getOrDefault(emptyList())
                            provider.platform to tv.streamhub.core.domain.model.StreamPage(list, null)
                        }
                        else -> provider.platform to null
                    }
                }
            }.awaitAll()
        }
        val fetched = mutableListOf<StreamInfo>()
        remoteResults.forEach { (platform, page) ->
            if (page != null) {
                fetched += page.streams
                page.nextCursor?.takeIf { it.isNotBlank() }?.let { nextCursors[platform] = it }
            }
        }
        val localMatches = catalogState.value.liveStreams.filter {
            StreamCategoryMatcher.matches(it.categoryName, category)
        }
        val merged = mergeUniqueStreams(fetched, localMatches, MAX_CATALOG_STREAMS_IN_RAM)
        if (selectedHomeCategory.value.equals(category, ignoreCase = true)) {
            homeCategoryNextCursors = nextCursors
            categoryCatalogStreams.value = merged
            mutableCanLoadMoreHome.value = nextCursors.isNotEmpty() && merged.size < MAX_CATALOG_STREAMS_IN_RAM
        }
        mutableIsCategoryLoading.value = false
    }
}

fun StreamHubViewModel.cycleDnsOverHttpsMode() {
    val modes = DnsOverHttpsMode.entries
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = modes[(current.dnsOverHttpsMode.ordinal + 1) % modes.size]
            current.copy(dnsOverHttpsMode = next)
        }
    }
}

fun StreamHubViewModel.cycleAdBreakBehavior() {
    val modes = AdBreakBehavior.entries
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = modes[(current.adBreakBehavior.ordinal + 1) % modes.size]
            current.copy(adBreakBehavior = next)
        }
    }
}

fun StreamHubViewModel.clearCustomHlsRelayUrl() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(customHlsRelayUrl = "")
        }
    }
}

fun StreamHubViewModel.zapChannel(delta: Int): Boolean {
    val current = uiState.value.activePlayback ?: return false
    val favLive = uiState.value.favoriteLiveStreams
    val pool = if (favLive.size >= 2 && favLive.any { it.channel.compositeKey == current.channel.compositeKey }) {
        favLive
    } else {
        uiState.value.liveStreams.ifEmpty { favLive }
    }
    val next = resolveNextZappedStream(pool, current.channel.compositeKey, delta) ?: return false
    openStream(next)
    return true
}

internal fun resolveNextZappedStream(
    streams: List<StreamInfo>,
    currentCompositeKey: String,
    delta: Int,
): StreamInfo? {
    if (streams.size < 2 || delta == 0) return null
    val currentIdx = streams.indexOfFirst { it.channel.compositeKey == currentCompositeKey }
    val targetIdx = if (currentIdx < 0) {
        if (delta > 0) 0 else streams.lastIndex
    } else {
        (currentIdx + delta).mod(streams.size)
    }
    return streams.getOrNull(targetIdx)
}

internal fun StreamHubViewModel.handleCompanionCommand(command: CompanionRemoteCommand) {
    when (command) {
        is CompanionRemoteCommand.RunSearch -> {
            selectDestination(TvDestination.SEARCH)
            performSearch(command.query)
        }
        is CompanionRemoteCommand.OpenChannel -> openChannel(
            Channel(
                id = command.slug,
                platform = command.platform,
                slug = command.slug,
                displayName = command.displayName,
                isLive = true,
            ),
        )
        is CompanionRemoteCommand.PlayerControl -> handleRemotePlayerControl(command.action)
    }
}

private fun StreamHubViewModel.handleRemotePlayerControl(action: CompanionPlayerAction) {
    diagnostics?.record("Remote control: ${action.name}")
    when (action) {
        CompanionPlayerAction.PLAY_PAUSE,
        CompanionPlayerAction.REWIND_30S,
        -> mutableRemotePlayerActions.tryEmit(action)
        CompanionPlayerAction.CHAT_CYCLE -> cycleChatDisplayMode()
        CompanionPlayerAction.ZAP_PREV -> zapChannel(-1)
        CompanionPlayerAction.ZAP_NEXT -> zapChannel(1)
        CompanionPlayerAction.LAST_CHANNEL -> switchToLastChannel()
        CompanionPlayerAction.PHONE_OFFLOAD_TOGGLE -> togglePhoneOffloadChat()
        CompanionPlayerAction.PRIVATE_LISTENING_TOGGLE -> {
            companionController?.togglePrivateListening()
        }
        CompanionPlayerAction.STATS_TOGGLE -> toggleStatsForNerds()
        CompanionPlayerAction.AUDIO_BOOST -> cycleAudioBoostDb()
        CompanionPlayerAction.CLOSE_PLAYER -> closePlayer()
    }
}

fun StreamHubViewModel.sendQuickChatReaction(text: String) {
    val active = uiState.value.activePlayback ?: return
    val cleanText = text.trim()
    if (cleanText.isEmpty()) return
    val tokenRepo = authTokenRepository
    if (tokenRepo == null) {
        showTransientPlayerToast("Хранилище токенов недоступно")
        return
    }
    viewModelScope.launch {
        val targetChatChannel = active.chatChannel
        val rawToken = tokenRepo.observeTokens().first()[targetChatChannel.platform]
        if (rawToken == null || rawToken.token.isBlank()) {
            showTransientPlayerToast("Сохраните токен ${targetChatChannel.platform.displayName} в QR-компаньоне")
            return@launch
        }
        val token = authTokenRefresher?.refreshIfNeeded(rawToken) ?: rawToken
        val provider = providers.firstOrNull { it.platform == targetChatChannel.platform }
        if (provider == null) {
            showTransientPlayerToast("Провайдер недоступен")
            return@launch
        }
        provider.sendChatMessage(targetChatChannel, cleanText, token).fold(
            onSuccess = { showTransientPlayerToast("Отправлено: $cleanText") },
            onFailure = { err -> showTransientPlayerToast(err.message ?: "Ошибка отправки") },
        )
    }
}

internal fun StreamHubViewModel.showTransientPlayerToast(message: String) {
    toastClearJob?.cancel()
    mutablePlayerToast.value = message
    toastClearJob = viewModelScope.launch {
        delay(2_800L)
        mutablePlayerToast.value = null
    }
}

fun StreamHubViewModel.checkForOtaUpdate() {
    val updater = otaUpdater ?: return
    otaJob?.cancel()
    otaJob = viewModelScope.launch {
        mutableOtaState.value = OtaUpdateUiState.Checking
        val now = System.currentTimeMillis()
        runCatching { settingsRepository.updateSettings { it.copy(lastOtaCheckEpochMs = now) } }
        updater.checkForUpdates().fold(
            onSuccess = { release ->
                mutableOtaState.value = if (release != null) {
                    OtaUpdateUiState.Available(release)
                } else {
                    OtaUpdateUiState.UpToDate(updater.currentVersionName)
                }
            },
            onFailure = { err ->
                mutableOtaState.value = OtaUpdateUiState.Error(
                    err.message ?: "Не удалось проверить обновления",
                )
            },
        )
    }
}

fun StreamHubViewModel.downloadOtaUpdate(release: OtaReleaseInfo) {
    val updater = otaUpdater ?: return
    otaJob?.cancel()
    otaJob = viewModelScope.launch {
        mutableOtaState.value = OtaUpdateUiState.Downloading(release, 0)
        updater.downloadAndVerify(release) { percent ->
            mutableOtaState.value = OtaUpdateUiState.Downloading(release, percent)
        }.fold(
            onSuccess = { apkFile ->
                mutableOtaState.value = OtaUpdateUiState.ReadyToInstall(release, apkFile)
            },
            onFailure = { err ->
                mutableOtaState.value = OtaUpdateUiState.Error(
                    err.message ?: "Не удалось скачать обновление",
                )
            },
        )
    }
}
