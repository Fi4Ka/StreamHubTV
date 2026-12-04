package tv.streamhub.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel as CoroutineChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import tv.streamhub.app.system.GitHubReleaseUpdater
import tv.streamhub.app.system.NetworkConnectivityMonitor
import tv.streamhub.app.system.OtaReleaseInfo
import tv.streamhub.app.system.OtaUpdateUiState
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.emotes.EmoteRegistry
import tv.streamhub.core.emotes.InMemoryEmoteRegistry
import tv.streamhub.feature.companion.CompanionActiveChannel
import tv.streamhub.feature.companion.CompanionRemoteCommand
import tv.streamhub.feature.companion.CompanionServerController
import tv.streamhub.feature.companion.CompanionServerState

enum class TvDestination(val title: String) {
    LIVE("В эфире"),
    FAVORITES("Избранное"),
    SEARCH("Поиск"),
    SETTINGS("Настройки"),
}

data class ActivePlaybackState(
    val channel: Channel,
    val title: String,
    val categoryName: String = "",
    val isLoading: Boolean = true,
    val sources: List<PlaybackSource> = emptyList(),
    val errorMessage: String? = null,
)

data class PlayerChatModel(
    val messagesFlow: StateFlow<List<ChatMessage>>,
    val emoteRegistry: EmoteRegistry,
    val settings: AppSettings,
    val imageLoader: ImageLoader? = null,
)

data class PlayerScreenCallbacks(
    val onToggleFavorite: () -> Unit,
    val onToggleStatsForNerds: () -> Unit,
    val onCycleChatDisplayMode: () -> Unit = {},
    val onCycleAudioBoost: () -> Unit = {},
    val onZapChannel: (Int) -> Unit = {},
    val onRetry: () -> Unit,
    val onClose: () -> Unit,
)

data class SearchUiState(
    val query: String = "",
    val selectedPlatform: Platform? = null,
    val results: List<Channel> = emptyList(),
    val isSearching: Boolean = false,
    val errorMessage: String? = null,
)

data class StreamHubUiState(
    val selectedDestination: TvDestination = TvDestination.LIVE,
    val selectedHomePlatform: Platform? = null,
    val liveStreams: List<StreamInfo> = emptyList(),
    val favoriteLiveStreams: List<StreamInfo> = emptyList(),
    val favorites: List<FavoriteChannel> = emptyList(),
    val favoriteKeys: Set<String> = favorites.mapTo(HashSet(favorites.size)) { it.compositeKey },
    val search: SearchUiState = SearchUiState(),
    val settings: AppSettings = AppSettings(),
    val isRefreshing: Boolean = false,
    val catalogError: String? = null,
    val activePlayback: ActivePlaybackState? = null,
    val companion: CompanionServerState = CompanionServerState(),
)

private data class CatalogState(
    val liveStreams: List<StreamInfo> = emptyList(),
    val favoriteLiveStreams: List<StreamInfo> = emptyList(),
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
)

class StreamHubViewModel(
    private val favoritesRepository: FavoritesRepository,
    internal val settingsRepository: SettingsRepository,
    private val providers: List<StreamPlatformProvider>,
    internal val emoteRegistry: EmoteRegistry = InMemoryEmoteRegistry(),
    private val companionController: CompanionServerController? = null,
    private val networkMonitor: NetworkConnectivityMonitor? = null,
    internal val otaUpdater: GitHubReleaseUpdater? = null,
) : ViewModel() {

    private var chatJob: Job? = null
    private var resolveSourcesJob: Job? = null
    private var refreshJob: Job? = null
    private var searchJob: Job? = null
    internal var otaJob: Job? = null

    private val selectedDestination = MutableStateFlow(TvDestination.LIVE)
    private val selectedHomePlatform = MutableStateFlow<Platform?>(null)
    private val catalogState = MutableStateFlow(CatalogState())
    private val searchState = MutableStateFlow(SearchUiState())
    private val activePlayback = MutableStateFlow<ActivePlaybackState?>(null)
    private val mutableActiveChatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val activeChatMessages: StateFlow<List<ChatMessage>> = mutableActiveChatMessages.asStateFlow()

    internal val mutableOtaState = MutableStateFlow<OtaUpdateUiState>(OtaUpdateUiState.Idle)
    val otaUpdateState: StateFlow<OtaUpdateUiState> = mutableOtaState.asStateFlow()

    val isNetworkOnline: StateFlow<Boolean> =
        networkMonitor?.isOnline ?: MutableStateFlow(true).asStateFlow()
    val networkReconnectEvents: SharedFlow<Unit> =
        networkMonitor?.reconnectEvents ?: MutableSharedFlow<Unit>().asSharedFlow()

    private val navAndCatalog = combine(
        selectedDestination,
        selectedHomePlatform,
        catalogState,
        searchState,
        activePlayback,
    ) { destination, homePlatform, catalog, search, playback ->
        NavAndCatalogState(destination, homePlatform, catalog, search, playback)
    }

    private val companionState: StateFlow<CompanionServerState> =
        companionController?.state ?: MutableStateFlow(CompanionServerState())

    val uiState: StateFlow<StreamHubUiState> = combine(
        navAndCatalog,
        favoritesRepository.observeFavorites(),
        settingsRepository.observeSettings(),
        companionState,
    ) { state, favorites, settings, companion ->
        StreamHubUiState(
            selectedDestination = state.destination,
            selectedHomePlatform = state.homePlatform,
            liveStreams = filterAndInterleaveStreams(state.catalog.liveStreams, state.homePlatform),
            favoriteLiveStreams = state.catalog.favoriteLiveStreams,
            favorites = favorites,
            search = state.search,
            settings = settings,
            isRefreshing = state.catalog.isRefreshing,
            catalogError = state.catalog.errorMessage,
            activePlayback = state.playback,
            companion = companion,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = StreamHubUiState(),
    )

    init {
        refreshCatalog()
        viewModelScope.launch {
            runCatching { emoteRegistry.loadGlobalEmotes() }
        }
        networkMonitor?.let { monitor ->
            viewModelScope.launch {
                monitor.reconnectEvents.collect {
                    if (catalogState.value.liveStreams.isEmpty() || catalogState.value.errorMessage != null) {
                        refreshCatalog()
                    }
                }
            }
        }
        companionController?.let { controller ->
            viewModelScope.launch {
                controller.commands.collect { command ->
                    when (command) {
                        is CompanionRemoteCommand.RunSearch -> {
                            selectedDestination.value = TvDestination.SEARCH
                            performSearch(command.query)
                        }

                        is CompanionRemoteCommand.OpenChannel -> {
                            openChannel(
                                Channel(
                                    id = command.slug,
                                    platform = command.platform,
                                    slug = command.slug,
                                    displayName = command.displayName,
                                    isLive = true,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    fun toggleCompanionServer() {
        val controller = companionController ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (controller.state.value.isRunning) {
                controller.stop()
            } else {
                controller.start()
            }
        }
    }

    override fun onCleared() {
        companionController?.setActiveChannel(null)
        companionController?.stop()
        super.onCleared()
    }

    fun selectDestination(destination: TvDestination) {
        selectedDestination.value = destination
    }

    fun selectHomePlatform(platform: Platform?) {
        selectedHomePlatform.value = platform
    }

    fun selectSearchPlatform(platform: Platform?) {
        searchState.update { it.copy(selectedPlatform = platform) }
        if (searchState.value.query.isNotBlank()) {
            performSearch(searchState.value.query)
        }
    }

    fun updateSearchQuery(query: String) {
        searchState.update { it.copy(query = query) }
    }

    fun performSearch(query: String = searchState.value.query) {
        val trimmed = query.trim()
        searchJob?.cancel()
        searchState.update { it.copy(query = query, errorMessage = null) }
        if (trimmed.isBlank()) {
            searchState.update { it.copy(results = emptyList(), isSearching = false) }
            return
        }

        searchJob = viewModelScope.launch {
            searchState.update { it.copy(isSearching = true, errorMessage = null) }
            val selectedPlatform = searchState.value.selectedPlatform
            val targetProviders = providers.filter { selectedPlatform == null || it.platform == selectedPlatform }
            val providerResults = supervisorScope {
                targetProviders.map { provider ->
                    async { provider.searchChannels(trimmed, limit = 20) }
                }.awaitAll()
            }
            val results = mutableListOf<Channel>()
            var lastError: String? = null
            providerResults.forEach { outcome ->
                outcome
                    .onSuccess { results += it }
                    .onFailure { lastError = it.localizedMessage }
            }

            searchState.update {
                it.copy(
                    results = results.sortedByDescending { ch -> ch.isLive },
                    isSearching = false,
                    errorMessage = if (results.isEmpty()) lastError else null,
                )
            }
        }
    }

    fun refreshCatalog() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            catalogState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val topResults = supervisorScope {
                providers.map { provider ->
                    async { provider.getTopStreams(limit = 24) }
                }.awaitAll()
            }
            val topStreams = mutableListOf<StreamInfo>()
            var lastError: String? = null
            topResults.forEach { outcome ->
                outcome
                    .onSuccess { topStreams += it }
                    .onFailure { lastError = it.localizedMessage }
            }

            val favorites = runCatching { favoritesRepository.observeFavorites().first() }
                .getOrDefault(emptyList())
            val liveFavorites = loadLiveFavorites(providers, favorites)

            catalogState.value = CatalogState(
                liveStreams = topStreams,
                favoriteLiveStreams = liveFavorites.sortedByDescending { it.viewerCount },
                isRefreshing = false,
                errorMessage = if (topStreams.isEmpty()) lastError else null,
            )
        }
    }

    fun openChannel(
        channel: Channel,
        title: String = channel.displayName,
        categoryName: String = "",
    ) {
        chatJob?.cancel()
        resolveSourcesJob?.cancel()
        mutableActiveChatMessages.value = emptyList()
        activePlayback.value = ActivePlaybackState(
            channel = channel,
            title = title,
            categoryName = categoryName,
            isLoading = true,
        )
        companionController?.setActiveChannel(CompanionActiveChannel(channel, title))

        val provider = providers.firstOrNull { it.platform == channel.platform }
        if (provider == null) {
            activePlayback.update {
                it?.copy(
                    isLoading = false,
                    errorMessage = "Провайдер для ${channel.platform.displayName} не найден",
                )
            }
            return
        }

        resolveSourcesJob = viewModelScope.launch {
            provider.resolvePlaybackSources(channel)
                .onSuccess { sources ->
                    activePlayback.update { current ->
                        if (current == null || current.channel.compositeKey != channel.compositeKey) {
                            current
                        } else {
                            current.copy(
                                isLoading = false,
                                sources = sources,
                                errorMessage = null,
                            )
                        }
                    }
                }
                .onFailure { err ->
                    activePlayback.update { current ->
                        if (current == null || current.channel.compositeKey != channel.compositeKey) {
                            current
                        } else {
                            current.copy(
                                isLoading = false,
                                errorMessage = err.localizedMessage ?: "Не удалось получить поток трансляции",
                            )
                        }
                    }
                }
        }

        chatJob = startChatCollection(
            scope = viewModelScope,
            provider = provider,
            channel = channel,
            emoteRegistry = emoteRegistry,
            activePlayback = activePlayback,
            activeChatMessages = mutableActiveChatMessages,
        )
    }

    fun closePlayer() {
        chatJob?.cancel()
        chatJob = null
        resolveSourcesJob?.cancel()
        resolveSourcesJob = null
        mutableActiveChatMessages.value = emptyList()
        activePlayback.value = null
        companionController?.setActiveChannel(null)
    }

    fun toggleFavorite(channel: Channel) {
        viewModelScope.launch {
            if (favoritesRepository.isFavorite(channel.platform, channel.id)) {
                favoritesRepository.removeFavorite(channel.platform, channel.id)
            } else {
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
            }
        }
    }

    fun addFavorite(channel: FavoriteChannel) {
        viewModelScope.launch {
            favoritesRepository.addFavorite(channel)
        }
    }

    fun removeFavorite(platform: Platform, channelId: String) {
        viewModelScope.launch {
            favoritesRepository.removeFavorite(platform, channelId)
        }
    }

    fun cycleEmotePerformanceMode() {
        val modes = EmotePerformanceMode.entries
        val next = modes[(uiState.value.settings.emotePerformanceMode.ordinal + 1) % modes.size]
        viewModelScope.launch {
            settingsRepository.setEmotePerformanceMode(next)
        }
    }

    fun cycleBufferProfile() {
        val profiles = PlayerBufferProfile.entries
        val next = profiles[(uiState.value.settings.bufferProfile.ordinal + 1) % profiles.size]
        viewModelScope.launch {
            settingsRepository.setBufferProfile(next)
        }
    }

    fun cycleChatDisplayMode() {
        val next = when (uiState.value.settings.chatDisplayMode) {
            ChatDisplayMode.OVERLAY -> ChatDisplayMode.SIDEBAR
            ChatDisplayMode.SIDEBAR -> ChatDisplayMode.HIDDEN
            ChatDisplayMode.HIDDEN -> ChatDisplayMode.OVERLAY
        }
        viewModelScope.launch {
            settingsRepository.setChatDisplayMode(next)
        }
    }

    fun cycleChatOpacity() {
        val current = uiState.value.settings.chatOverlayOpacity
        val next = when {
            current < 0.60f -> 0.72f
            current < 0.85f -> 0.90f
            else -> 0.45f
        }
        viewModelScope.launch {
            settingsRepository.setChatOverlayOpacity(next)
        }
    }

    fun cycleChatFontScale() {
        val current = uiState.value.settings.chatFontScale
        val next = when {
            current < 0.95f -> 1.0f
            current < 1.10f -> 1.2f
            else -> 0.9f
        }
        viewModelScope.launch {
            settingsRepository.setChatFontScale(next)
        }
    }

    fun toggleStatsForNerds() {
        val enabled = !uiState.value.settings.showStatsForNerds
        viewModelScope.launch {
            settingsRepository.setShowStatsForNerds(enabled)
        }
    }

    companion object {
        internal const val MAX_CHAT_MESSAGES = 150
        internal const val CHAT_BATCH_WINDOW_MS = 150L
    }
}

fun StreamHubViewModel.openStream(stream: StreamInfo) {
    openChannel(
        channel = stream.channel,
        title = stream.title,
        categoryName = stream.categoryName,
    )
}

fun StreamHubViewModel.toggleChatOverlay() {
    val enabled = !uiState.value.settings.chatOverlayEnabled
    viewModelScope.launch {
        settingsRepository.setChatOverlayEnabled(enabled)
    }
}

fun StreamHubViewModel.toggleAutoFrameRate() {
    val enabled = !uiState.value.settings.autoFrameRateEnabled
    viewModelScope.launch {
        settingsRepository.setAutoFrameRateEnabled(enabled)
    }
}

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

private const val INCOMING_CHAT_BUFFER_CAPACITY = 512

private fun startChatCollection(
    scope: kotlinx.coroutines.CoroutineScope,
    provider: StreamPlatformProvider,
    channel: Channel,
    emoteRegistry: EmoteRegistry,
    activePlayback: MutableStateFlow<ActivePlaybackState?>,
    activeChatMessages: MutableStateFlow<List<ChatMessage>>,
): Job = scope.launch {
    launch {
        runCatching { emoteRegistry.loadChannelEmotes(channel) }
    }
    val incoming = CoroutineChannel<ChatMessage>(
        capacity = INCOMING_CHAT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    launch {
        try {
            provider.observeChat(channel)
                .catch { /* Ignore transient chat stream errors so playback continues */ }
                .collect { message -> incoming.trySend(message) }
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
        val currentPlayback = activePlayback.value
        if (currentPlayback != null && currentPlayback.channel.compositeKey == channel.compositeKey) {
            activeChatMessages.update { currentMessages ->
                (currentMessages + batch).takeLast(StreamHubViewModel.MAX_CHAT_MESSAGES)
            }
        }
    }
}

private suspend fun loadLiveFavorites(
    providers: List<StreamPlatformProvider>,
    favorites: List<FavoriteChannel>,
): List<StreamInfo> {
    if (favorites.isEmpty()) return emptyList()
    val targets = favorites.groupBy { it.platform }.mapNotNull { (platform, items) ->
        val provider = providers.firstOrNull { it.platform == platform } ?: return@mapNotNull null
        provider to items.map { it.slug.ifBlank { it.channelId } }
    }
    if (targets.isEmpty()) return emptyList()
    return supervisorScope {
        targets.map { (provider, channelIds) ->
            async {
                provider.getLiveStreamsForChannels(channelIds).getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
    }
}

internal fun filterAndInterleaveStreams(
    streams: List<StreamInfo>,
    selectedPlatform: Platform?,
): List<StreamInfo> {
    if (selectedPlatform != null) {
        return streams
            .filter { it.channel.platform == selectedPlatform }
            .sortedByDescending { it.viewerCount }
    }
    val buckets = Platform.entries.mapNotNull { platform ->
        val platformStreams = streams
            .filter { it.channel.platform == platform }
            .sortedByDescending { it.viewerCount }
        platformStreams.takeIf { it.isNotEmpty() }
    }
    if (buckets.isEmpty()) return emptyList()
    val maxBucketSize = buckets.maxOf { it.size }
    val interleaved = ArrayList<StreamInfo>(streams.size)
    for (index in 0 until maxBucketSize) {
        for (bucket in buckets) {
            if (index < bucket.size) {
                interleaved += bucket[index]
            }
        }
    }
    return interleaved
}

private data class NavAndCatalogState(
    val destination: TvDestination,
    val homePlatform: Platform?,
    val catalog: CatalogState,
    val search: SearchUiState,
    val playback: ActivePlaybackState?,
)
