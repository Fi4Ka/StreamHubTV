package tv.streamhub.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.ImageLoader
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    val chatMessages: List<ChatMessage> = emptyList(),
    val errorMessage: String? = null,
)

data class PlayerChatModel(
    val messages: List<ChatMessage>,
    val emoteRegistry: EmoteRegistry,
    val settings: AppSettings,
    val imageLoader: ImageLoader? = null,
)

data class PlayerScreenCallbacks(
    val onToggleFavorite: () -> Unit,
    val onToggleStatsForNerds: () -> Unit,
    val onCycleChatDisplayMode: () -> Unit = {},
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
    val liveStreams: List<StreamInfo> = emptyList(),
    val favoriteLiveStreams: List<StreamInfo> = emptyList(),
    val favorites: List<FavoriteChannel> = emptyList(),
    val search: SearchUiState = SearchUiState(),
    val settings: AppSettings = AppSettings(),
    val isRefreshing: Boolean = false,
    val catalogError: String? = null,
    val activePlayback: ActivePlaybackState? = null,
    val companion: CompanionServerState = CompanionServerState(),
) {
    val favoriteKeys: Set<String>
        get() = favorites.mapTo(mutableSetOf()) { it.compositeKey }
}

private data class CatalogState(
    val liveStreams: List<StreamInfo> = emptyList(),
    val favoriteLiveStreams: List<StreamInfo> = emptyList(),
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
)

class StreamHubViewModel(
    private val favoritesRepository: FavoritesRepository,
    private val settingsRepository: SettingsRepository,
    private val providers: List<StreamPlatformProvider>,
    internal val emoteRegistry: EmoteRegistry = InMemoryEmoteRegistry(),
    private val companionController: CompanionServerController? = null,
) : ViewModel() {

    private var chatJob: Job? = null

    private val selectedDestination = MutableStateFlow(TvDestination.LIVE)
    private val catalogState = MutableStateFlow(CatalogState())
    private val searchState = MutableStateFlow(SearchUiState())
    private val activePlayback = MutableStateFlow<ActivePlaybackState?>(null)

    private val navAndCatalog = combine(
        selectedDestination,
        catalogState,
        searchState,
        activePlayback,
    ) { destination, catalog, search, playback ->
        NavAndCatalogState(destination, catalog, search, playback)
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
            liveStreams = state.catalog.liveStreams,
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
        if (controller.state.value.isRunning) {
            controller.stop()
        } else {
            controller.start()
        }
    }

    override fun onCleared() {
        companionController?.stop()
        super.onCleared()
    }

    fun selectDestination(destination: TvDestination) {
        selectedDestination.value = destination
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
        searchState.update { it.copy(query = query, errorMessage = null) }
        if (trimmed.isBlank()) {
            searchState.update { it.copy(results = emptyList(), isSearching = false) }
            return
        }

        viewModelScope.launch {
            searchState.update { it.copy(isSearching = true, errorMessage = null) }
            val selectedPlatform = searchState.value.selectedPlatform
            val targetProviders = providers.filter { selectedPlatform == null || it.platform == selectedPlatform }
            val results = mutableListOf<Channel>()
            var lastError: String? = null

            for (provider in targetProviders) {
                provider.searchChannels(trimmed, limit = 20)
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
        viewModelScope.launch {
            catalogState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val topStreams = mutableListOf<StreamInfo>()
            var lastError: String? = null

            for (provider in providers) {
                provider.getTopStreams(limit = 24)
                    .onSuccess { topStreams += it }
                    .onFailure { lastError = it.localizedMessage }
            }

            val favorites = runCatching { favoritesRepository.observeFavorites().first() }
                .getOrDefault(emptyList())
            val liveFavorites = loadLiveFavorites(providers, favorites)

            catalogState.value = CatalogState(
                liveStreams = topStreams.sortedByDescending { it.viewerCount },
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
        activePlayback.value = ActivePlaybackState(
            channel = channel,
            title = title,
            categoryName = categoryName,
            isLoading = true,
        )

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

        viewModelScope.launch {
            provider.resolvePlaybackSources(channel)
                .onSuccess { sources ->
                    activePlayback.update {
                        it?.copy(
                            isLoading = false,
                            sources = sources,
                            errorMessage = null,
                        )
                    }
                }
                .onFailure { err ->
                    activePlayback.update {
                        it?.copy(
                            isLoading = false,
                            errorMessage = err.localizedMessage ?: "Не удалось получить поток трансляции",
                        )
                    }
                }
        }

        chatJob = startChatCollection(
            scope = viewModelScope,
            provider = provider,
            channel = channel,
            emoteRegistry = emoteRegistry,
            activePlayback = activePlayback,
        )
    }

    fun closePlayer() {
        chatJob?.cancel()
        chatJob = null
        activePlayback.value = null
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

    fun toggleChatOverlay() {
        val enabled = !uiState.value.settings.chatOverlayEnabled
        viewModelScope.launch {
            settingsRepository.setChatOverlayEnabled(enabled)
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
    }
}

fun StreamHubViewModel.openStream(stream: StreamInfo) {
    openChannel(
        channel = stream.channel,
        title = stream.title,
        categoryName = stream.categoryName,
    )
}

private fun startChatCollection(
    scope: kotlinx.coroutines.CoroutineScope,
    provider: StreamPlatformProvider,
    channel: Channel,
    emoteRegistry: EmoteRegistry,
    activePlayback: MutableStateFlow<ActivePlaybackState?>,
): Job = scope.launch {
    launch {
        runCatching { emoteRegistry.loadChannelEmotes(channel) }
    }
    provider.observeChat(channel)
        .catch { /* Ignore transient chat stream errors so playback continues */ }
        .collect { message ->
            activePlayback.update { current ->
                if (current == null || current.channel.compositeKey != channel.compositeKey) {
                    current
                } else {
                    val updated = (current.chatMessages + message)
                        .takeLast(StreamHubViewModel.MAX_CHAT_MESSAGES)
                    current.copy(chatMessages = updated)
                }
            }
        }
}

private suspend fun loadLiveFavorites(
    providers: List<StreamPlatformProvider>,
    favorites: List<FavoriteChannel>,
): List<StreamInfo> {
    if (favorites.isEmpty()) return emptyList()
    val byPlatform = favorites.groupBy { it.platform }
    val live = mutableListOf<StreamInfo>()
    for ((platform, items) in byPlatform) {
        val provider = providers.firstOrNull { it.platform == platform } ?: continue
        provider.getLiveStreamsForChannels(items.map { it.slug.ifBlank { it.channelId } })
            .onSuccess { live += it }
    }
    return live
}

private data class NavAndCatalogState(
    val destination: TvDestination,
    val catalog: CatalogState,
    val search: SearchUiState,
    val playback: ActivePlaybackState?,
)
