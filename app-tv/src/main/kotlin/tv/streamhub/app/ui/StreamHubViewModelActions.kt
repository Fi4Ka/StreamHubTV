package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tv.streamhub.app.system.OtaReleaseInfo
import tv.streamhub.app.system.OtaUpdateUiState
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.DnsOverHttpsMode
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.feature.companion.CompanionPlayerAction
import tv.streamhub.feature.companion.CompanionRemoteCommand

fun StreamHubViewModel.toggleTunneledPlayback() {
    viewModelScope.launch {
        val current = settingsRepository.observeSettings().first()
        settingsRepository.updateSettings(
            current.copy(tunneledPlaybackEnabled = !current.tunneledPlaybackEnabled),
        )
    }
}

fun StreamHubViewModel.cycleAudioBoostDb() {
    val steps = listOf(0, 3, 6, 9, 12)
    viewModelScope.launch {
        val current = settingsRepository.observeSettings().first()
        val next = steps.firstOrNull { it > current.audioBoostDb } ?: 0
        settingsRepository.updateSettings(current.copy(audioBoostDb = next))
    }
}

fun StreamHubViewModel.toggleClockOverlay() {
    viewModelScope.launch {
        val current = settingsRepository.observeSettings().first()
        settingsRepository.updateSettings(
            current.copy(showClockOverlay = !current.showClockOverlay),
        )
    }
}

fun StreamHubViewModel.toggleHideChatBots() {
    viewModelScope.launch {
        val current = settingsRepository.observeSettings().first()
        settingsRepository.updateSettings(current.copy(hideChatBots = !current.hideChatBots))
    }
}

fun StreamHubViewModel.toggleHideChatCommands() {
    viewModelScope.launch {
        val current = settingsRepository.observeSettings().first()
        settingsRepository.updateSettings(current.copy(hideChatCommands = !current.hideChatCommands))
    }
}

fun StreamHubViewModel.selectHomeCategory(category: String?) {
    selectedHomeCategory.value = if (selectedHomeCategory.value.equals(category, ignoreCase = true)) {
        null
    } else {
        category
    }
}

fun StreamHubViewModel.cycleDnsOverHttpsMode() {
    val modes = DnsOverHttpsMode.entries
    viewModelScope.launch {
        val current = settingsRepository.observeSettings().first()
        val next = modes[(current.dnsOverHttpsMode.ordinal + 1) % modes.size]
        settingsRepository.updateSettings(current.copy(dnsOverHttpsMode = next))
    }
}

fun StreamHubViewModel.openSecondaryStream(stream: StreamInfo) {
    secondaryResolveJob?.cancel()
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
}

fun StreamHubViewModel.closeSecondaryStream() {
    secondaryResolveJob?.cancel()
    secondaryResolveJob = null
    mutableSecondaryPlayback.value = null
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
        CompanionPlayerAction.PLAY_PAUSE -> mutableRemotePlayerActions.tryEmit(action)
        CompanionPlayerAction.CHAT_CYCLE -> cycleChatDisplayMode()
        CompanionPlayerAction.ZAP_PREV -> zapChannel(-1)
        CompanionPlayerAction.ZAP_NEXT -> zapChannel(1)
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
        val token = tokenRepo.observeTokens().first()[active.channel.platform]
        if (token == null || token.token.isBlank()) {
            showTransientPlayerToast("Сохраните токен ${active.channel.platform.displayName} в QR-компаньоне")
            return@launch
        }
        val provider = providers.firstOrNull { it.platform == active.channel.platform }
        if (provider == null) {
            showTransientPlayerToast("Провайдер недоступен")
            return@launch
        }
        provider.sendChatMessage(active.channel, cleanText, token).fold(
            onSuccess = { showTransientPlayerToast("Отправлено: $cleanText") },
            onFailure = { err -> showTransientPlayerToast(err.message ?: "Ошибка отправки") },
        )
    }
}

private fun StreamHubViewModel.showTransientPlayerToast(message: String) {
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
