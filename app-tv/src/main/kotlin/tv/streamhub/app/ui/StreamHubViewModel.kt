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
import tv.streamhub.app.system.AppDiagnosticsCollector
import tv.streamhub.app.system.GitHubReleaseUpdater
import tv.streamhub.app.system.NetworkConnectivityMonitor
import tv.streamhub.app.system.OtaReleaseInfo
import tv.streamhub.app.system.OtaUpdateUiState
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.BuiltInFamilyProfiles
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FamilyProfile
import tv.streamhub.core.domain.model.FamilyProfileFilter
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.HomeSortMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackContentKind
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamLanguageFilter
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.domain.model.WatchHistoryEntry
import tv.streamhub.core.domain.provider.CatalogBrowseCapableProvider
import tv.streamhub.core.domain.provider.CatalogFilterCapableProvider
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FamilyProfileRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.domain.repository.VodProgressRepository
import tv.streamhub.core.domain.repository.WatchHistoryRepository
import tv.streamhub.core.emotes.EmoteRegistry
import tv.streamhub.core.emotes.InMemoryEmoteRegistry
import tv.streamhub.core.network.CustomHlsRelayResolver
import tv.streamhub.feature.companion.CompanionActiveChannel
import tv.streamhub.feature.companion.CompanionPlayerAction
import tv.streamhub.feature.companion.CompanionRemoteCommand
import tv.streamhub.feature.companion.CompanionServerController
import tv.streamhub.feature.companion.CompanionServerState
import tv.streamhub.provider.twitch.TwitchDeviceAuthClient

enum class TvDestination(val title: String) {
    LIVE("В эфире"),
    CATEGORIES("Игры"),
    FAVORITES("Избранное"),
    SEARCH("Поиск"),
    SETTINGS("Настройки"),
}

data class ActivePlaybackState(
    val channel: Channel,
    val title: String,
    val categoryName: String = "",
    val startedAtEpochMs: Long? = null,
    val viewerCount: Int = 0,
    val isLoading: Boolean = true,
    val sources: List<PlaybackSource> = emptyList(),
    val errorMessage: String? = null,
    val contentKind: PlaybackContentKind = PlaybackContentKind.LIVE,
    val vodInfo: VodInfo? = null,
    val startPositionMs: Long = 0L,
    val chatChannel: Channel = channel,
    val crossPlatformMirror: StreamInfo? = null,
    val hybridOriginalVideoChannel: Channel? = null,
)

data class PlayerChatModel(
    val messagesFlow: StateFlow<List<ChatMessage>>,
    val emoteRegistry: EmoteRegistry,
    val settings: AppSettings,
    val imageLoader: ImageLoader? = null,
    val highlightNickname: String? = null,
)

data class RaidAlertInfo(
    val platform: Platform,
    val targetSlug: String,
    val targetDisplayName: String,
    val viewerCount: Int,
)

data class PlayerScreenCallbacks(
    val onToggleFavorite: () -> Unit,
    val onToggleStatsForNerds: () -> Unit,
    val onCycleChatDisplayMode: () -> Unit = {},
    val onCycleAudioBoost: () -> Unit = {},
    val onZapChannel: (Int) -> Unit = {},
    val onSwitchToLastChannel: () -> Unit = {},
    val onSendQuickReaction: (String) -> Unit = {},
    val onOpenSecondaryStream: (StreamInfo) -> Unit = {},
    val onCloseSecondaryStream: () -> Unit = {},
    val onSwapMultistreamWindows: () -> Unit = {},
    val onToggleUnifiedCrossChat: () -> Unit = {},
    val onAcceptRaidAlert: () -> Unit = {},
    val onDismissRaidAlert: () -> Unit = {},
    val onOpenChannelProfile: () -> Unit = {},
    val onVodPositionTick: (Long, Long) -> Unit = { _, _ -> },
    val onToggleSpoilerFreeVod: () -> Unit = {},
    val onSwitchToMirrorVideo: (StreamInfo) -> Unit = {},
    val onRestoreOriginalVideo: () -> Unit = {},
    val onOpenChannelFromDrawer: (StreamInfo) -> Unit = {},
    val onPlaybackEnded: () -> Unit = {},
    val onOpenMosaicQuad: () -> Unit = {},
    val onRefreshLiveMeta: () -> Unit = {},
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
    val selectedHomeLanguage: StreamLanguageFilter = StreamLanguageFilter.ALL,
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

internal data class CatalogState(
    val liveStreams: List<StreamInfo> = emptyList(),
    val favoriteLiveStreams: List<StreamInfo> = emptyList(),
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
)

class StreamHubViewModel(
    internal val favoritesRepository: FavoritesRepository,
    internal val settingsRepository: SettingsRepository,
    internal val providers: List<StreamPlatformProvider>,
    internal val emoteRegistry: EmoteRegistry = InMemoryEmoteRegistry(),
    internal val companionController: CompanionServerController? = null,
    private val networkMonitor: NetworkConnectivityMonitor? = null,
    internal val otaUpdater: GitHubReleaseUpdater? = null,
    internal val authTokenRepository: AuthTokenRepository? = null,
    internal val diagnostics: AppDiagnosticsCollector? = null,
    internal val watchHistoryRepository: WatchHistoryRepository? = null,
    internal val vodProgressRepository: VodProgressRepository? = null,
    internal val familyProfileRepository: FamilyProfileRepository? = null,
    internal val twitchAuthClient: TwitchDeviceAuthClient? = null,
    internal val authTokenRefresher: tv.streamhub.app.AuthTokenRefresher? = null,
    internal val onActiveProfileChanged: (String) -> Unit = {},
    internal val onClearTvEmoteCache: () -> Unit = {},
    internal val onClearAllImageCaches: () -> Unit = {},
    internal val httpClient: okhttp3.OkHttpClient? = null,
    private val onPublishHomeChannel: (List<StreamInfo>) -> Unit = {},
) : ViewModel() {

    private var chatJob: Job? = null
    internal var emoteLoadJob: Job? = null
    internal var mirrorLookupJob: Job? = null
    internal var secondaryChatJob: Job? = null
    internal var resolveSourcesJob: Job? = null
    internal var secondaryResolveJob: Job? = null
    private var refreshJob: Job? = null
    internal var categoryFetchJob: Job? = null
    internal var categoriesJob: Job? = null
    internal var categoryStreamsJob: Job? = null
    internal var relayTestJob: Job? = null
    private var searchJob: Job? = null
    internal var otaJob: Job? = null
    internal var oauthJob: Job? = null
    internal var toastClearJob: Job? = null
    internal var raidClearJob: Job? = null
    internal var eventPillClearJob: Job? = null
    internal var vodProfileJob: Job? = null
    internal var vodChatSyncJob: Job? = null
    internal var vodReplayEngine: VodChatReplayEngine? = null
    internal val mirrorLookupCache = MirrorLookupCache()
    internal var returnChannelProfile: ChannelProfileUiState? = null
    internal var homeNextCursors: Map<Platform, String> = emptyMap()
    internal var homeCategoryNextCursors: Map<Platform, String> = emptyMap()
    internal var categoryListNextCursors: Map<Platform, String> = emptyMap()
    internal var categoryStreamsNextCursors: Map<Platform, String> = emptyMap()
    internal var silentOtaTriggered: Boolean = false
    internal var lastSavedVodPosMs: Long = 0L
    internal var lastVodHeatmapBufferVersion: Long = -1L
    internal var previousPlayback: ActivePlaybackState? = null
    internal var preOffloadChatMode: ChatDisplayMode = ChatDisplayMode.OVERLAY
    internal var clipQueue: List<ClipInfo> = emptyList()
    internal var clipQueueIndex: Int = -1
    internal var lastLiveFavoriteKeys: Set<String>? = null
    internal var liveWatcherJob: Job? = null
    internal var liveToastClearJob: Job? = null
    internal var undoRemovalJob: Job? = null
    internal val mutablePendingUndoFavorite = MutableStateFlow<FavoriteChannel?>(null)
    val pendingUndoFavorite: StateFlow<FavoriteChannel?> = mutablePendingUndoFavorite.asStateFlow()
    internal val mutableLiveFavoriteToast = MutableStateFlow<StreamInfo?>(null)
    val liveFavoriteToast: StateFlow<StreamInfo?> = mutableLiveFavoriteToast.asStateFlow()
    internal val mutableMosaicQuadState = MutableStateFlow<MosaicQuadState?>(null)
    val mosaicQuadState: StateFlow<MosaicQuadState?> = mutableMosaicQuadState.asStateFlow()

    private val selectedDestination = MutableStateFlow(TvDestination.LIVE)
    private val selectedHomePlatform = MutableStateFlow<Platform?>(null)
    internal val selectedHomeLanguage = MutableStateFlow(StreamLanguageFilter.ALL)
    internal val selectedHomeCategory = MutableStateFlow<String?>(null)
    internal val categoryCatalogStreams = MutableStateFlow<List<StreamInfo>?>(null)
    internal val mutableIsCategoryLoading = MutableStateFlow(false)
    internal val mutableCanLoadMoreHome = MutableStateFlow(false)
    val canLoadMoreHome: StateFlow<Boolean> = mutableCanLoadMoreHome.asStateFlow()
    internal val mutableIsLoadingMoreHome = MutableStateFlow(false)
    val isLoadingMoreHome: StateFlow<Boolean> = mutableIsLoadingMoreHome.asStateFlow()
    internal val mutableCategoriesState = MutableStateFlow(CategoriesCatalogUiState())
    val categoriesState: StateFlow<CategoriesCatalogUiState> = mutableCategoriesState.asStateFlow()
    internal val mutableRelayTestStatus = MutableStateFlow<String?>(null)
    val relayTestStatus: StateFlow<String?> = mutableRelayTestStatus.asStateFlow()
    internal val catalogState = MutableStateFlow(CatalogState())
    private val searchState = MutableStateFlow(SearchUiState())
    internal val activePlayback = MutableStateFlow<ActivePlaybackState?>(null)
    internal val mutableChannelProfile = MutableStateFlow<ChannelProfileUiState?>(null)
    val channelProfile: StateFlow<ChannelProfileUiState?> = mutableChannelProfile.asStateFlow()
    internal val mutableTwitchOAuthState = MutableStateFlow<TwitchOAuthUiState>(TwitchOAuthUiState.Idle)
    val twitchOAuthState: StateFlow<TwitchOAuthUiState> = mutableTwitchOAuthState.asStateFlow()
    internal val mutableSecondaryPlayback = MutableStateFlow<ActivePlaybackState?>(null)
    val secondaryPlayback: StateFlow<ActivePlaybackState?> = mutableSecondaryPlayback.asStateFlow()
    internal val mutableHasPreviousChannel = MutableStateFlow(false)
    val hasPreviousChannel: StateFlow<Boolean> = mutableHasPreviousChannel.asStateFlow()

    internal val mutableActiveChatMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val activeChatMessages: StateFlow<List<ChatMessage>> = mutableActiveChatMessages.asStateFlow()

    internal val mutableUnifiedCrossChat = MutableStateFlow(true)
    val unifiedCrossChatEnabled: StateFlow<Boolean> = mutableUnifiedCrossChat.asStateFlow()

    internal val mutableActiveRaidAlert = MutableStateFlow<RaidAlertInfo?>(null)
    val activeRaidAlert: StateFlow<RaidAlertInfo?> = mutableActiveRaidAlert.asStateFlow()

    internal val mutableInteractiveEventPill = MutableStateFlow<String?>(null)
    val interactiveEventPill: StateFlow<String?> = mutableInteractiveEventPill.asStateFlow()

    internal val chatHypeDetector = ChatHypeDetector()
    internal val mutableLiveHypeMoments = MutableStateFlow<List<HypeMoment>>(emptyList())
    val liveHypeMoments: StateFlow<List<HypeMoment>> = mutableLiveHypeMoments.asStateFlow()

    internal val mutableVodHypeHeatmap = MutableStateFlow<List<Float>>(emptyList())
    val vodHypeHeatmap: StateFlow<List<Float>> = mutableVodHypeHeatmap.asStateFlow()

    val familyProfiles: StateFlow<List<FamilyProfile>> =
        (familyProfileRepository?.observeProfiles() ?: MutableStateFlow(BuiltInFamilyProfiles.ALL_DEFAULTS))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), BuiltInFamilyProfiles.ALL_DEFAULTS)

    val activeFamilyProfile: StateFlow<FamilyProfile> = combine(
        familyProfiles,
        settingsRepository.observeSettings(),
    ) { profiles, settings ->
        profiles.firstOrNull { it.id == settings.activeProfileId }
            ?: profiles.firstOrNull()
            ?: BuiltInFamilyProfiles.DEFAULT
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), BuiltInFamilyProfiles.DEFAULT)

    val watchHistory: StateFlow<List<WatchHistoryEntry>> = combine(
        watchHistoryRepository?.observeHistory(limit = 12) ?: MutableStateFlow(emptyList()),
        activeFamilyProfile,
    ) { entries, profile ->
        entries.filter { entry ->
            FamilyProfileFilter.isTextAllowed(
                title = "${entry.displayName} ${entry.title}",
                categoryName = entry.categoryName,
                profile = profile,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())

    val homeCategories: StateFlow<List<String>> = combine(
        catalogState,
        selectedHomePlatform,
        activeFamilyProfile,
    ) { catalog, platform, profile ->
        extractTopCategories(catalog.liveStreams, platform)
            .filter { FamilyProfileFilter.isCategoryAllowed(it, profile) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())

    val activeHomeCategory: StateFlow<String?> = selectedHomeCategory.asStateFlow()
    val activeHomeLanguage: StateFlow<StreamLanguageFilter> = selectedHomeLanguage.asStateFlow()

    internal val mutableOtaState = MutableStateFlow<OtaUpdateUiState>(OtaUpdateUiState.Idle)
    val otaUpdateState: StateFlow<OtaUpdateUiState> = mutableOtaState.asStateFlow()

    internal val mutableRemotePlayerActions = MutableSharedFlow<CompanionPlayerAction>(extraBufferCapacity = 8)
    val remotePlayerActions: SharedFlow<CompanionPlayerAction> = mutableRemotePlayerActions.asSharedFlow()

    internal val mutablePlayerToast = MutableStateFlow<String?>(null)
    val playerToastMessage: StateFlow<String?> = mutablePlayerToast.asStateFlow()

    private val mutableConfiguredNicknames = MutableStateFlow<Map<Platform, String>>(emptyMap())
    val configuredNicknames: StateFlow<Map<Platform, String>> = mutableConfiguredNicknames.asStateFlow()

    val isNetworkOnline: StateFlow<Boolean> =
        networkMonitor?.isOnline ?: MutableStateFlow(true).asStateFlow()
    val networkReconnectEvents: SharedFlow<Unit> =
        networkMonitor?.reconnectEvents ?: MutableSharedFlow<Unit>().asSharedFlow()

    private val homeFilters = combine(
        selectedHomePlatform,
        selectedHomeLanguage,
        selectedHomeCategory,
        categoryCatalogStreams,
        mutableIsCategoryLoading,
    ) { homePlatform, homeLanguage, homeCategory, categoryStreams, isCategoryLoading ->
        HomeFilterState(homePlatform, homeLanguage, homeCategory, categoryStreams, isCategoryLoading)
    }

    private val navAndCatalog = combine(
        selectedDestination,
        homeFilters,
        catalogState,
        searchState,
    ) { destination, filters, catalog, search ->
        NavAndCatalogState(destination, filters, catalog, search)
    }

    private val companionState: StateFlow<CompanionServerState> =
        companionController?.state ?: MutableStateFlow(CompanionServerState())

    val privateListeningActive: StateFlow<Boolean> =
        companionState.combine(activePlayback) { comp, playback ->
            comp.isRunning && comp.privateListeningEnabled && playback != null
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), false)

    private val favoritesAndProfile = combine(
        favoritesRepository.observeFavorites(),
        activeFamilyProfile,
    ) { favorites, profile -> favorites to profile }

    val uiState: StateFlow<StreamHubUiState> = combine(
        navAndCatalog,
        activePlayback,
        favoritesAndProfile,
        settingsRepository.observeSettings(),
        companionState,
    ) { state, playback, favAndProfile, settings, companion ->
        val (favorites, activeProfile) = favAndProfile
        val filters = state.filters
        val effectiveSettings = if (activeProfile.hideChat) {
            settings.copy(chatDisplayMode = ChatDisplayMode.HIDDEN)
        } else {
            settings
        }
        val activeCategoryStreams = if (!filters.homeCategory.isNullOrBlank()) filters.categoryStreams else null
        val filtered = filterAndInterleaveStreams(
            streams = activeCategoryStreams ?: state.catalog.liveStreams,
            selectedPlatform = filters.homePlatform,
            selectedCategory = if (activeCategoryStreams != null) null else filters.homeCategory,
            selectedLanguage = filters.homeLanguage,
            sortMode = effectiveSettings.homeSortMode,
        ).filter { FamilyProfileFilter.isStreamAllowed(it, activeProfile) }
        val pinnedKeys = effectiveSettings.pinnedFavoriteKeys
        val sortedFavorites = sortFavoritesWithPinnedFirst(favorites, pinnedKeys)
        val sortedFavLive = sortStreamsWithPinnedFirst(
            state.catalog.favoriteLiveStreams.filter { FamilyProfileFilter.isStreamAllowed(it, activeProfile) },
            pinnedKeys,
        )
        StreamHubUiState(
            selectedDestination = state.destination,
            selectedHomePlatform = filters.homePlatform,
            selectedHomeLanguage = filters.homeLanguage,
            liveStreams = filtered,
            favoriteLiveStreams = sortedFavLive,
            favorites = sortedFavorites,
            search = state.search,
            settings = effectiveSettings,
            isRefreshing = state.catalog.isRefreshing || filters.isCategoryLoading,
            catalogError = state.catalog.errorMessage,
            activePlayback = playback,
            companion = companion,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = StreamHubUiState(),
    )

    init {
        viewModelScope.launch {
            val initialSettings = runCatching { settingsRepository.observeSettings().first() }.getOrNull()
            if (initialSettings != null) {
                onActiveProfileChanged(initialSettings.activeProfileId)
                selectedHomeLanguage.value = initialSettings.preferredHomeLanguage
                selectedHomePlatform.value = initialSettings.preferredHomePlatform
            }
            refreshCatalog()
            maybeRunSilentOtaCheck(initialSettings)
        }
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
        authTokenRepository?.let { tokenRepo ->
            viewModelScope.launch {
                tokenRepo.observeTokens().collect { map ->
                    mutableConfiguredNicknames.value = map.mapNotNull { (platform, tok) ->
                        tok.token.trim().takeIf { it.isNotEmpty() }?.let {
                            platform to tok.username.trim().ifEmpty { CONNECTED_NO_USERNAME_LABEL }
                        }
                    }.toMap()
                }
            }
        }
        companionController?.let { controller ->
            viewModelScope.launch {
                controller.commands.collect { command ->
                    handleCompanionCommand(command)
                }
            }
            viewModelScope.launch {
                emoteRegistry.revision.collect { rev ->
                    if (rev > 0 && activePlayback.value != null) {
                        controller.notifyStateChanged()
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
        companionController?.stopAsync()
        super.onCleared()
    }

    fun selectDestination(destination: TvDestination) {
        selectedDestination.value = destination
        if (destination == TvDestination.CATEGORIES) {
            loadCategoriesCatalog(forceRefresh = false)
        }
    }

    fun selectHomePlatform(platform: Platform?) {
        if (selectedHomePlatform.value != platform) {
            categoryFetchJob?.cancel()
            selectedHomeCategory.value = null
            categoryCatalogStreams.value = null
            mutableIsCategoryLoading.value = false
        }
        selectedHomePlatform.value = platform
        viewModelScope.launch {
            settingsRepository.updateSettings { it.copy(preferredHomePlatform = platform) }
        }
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

        recordRecentSearchQuery(trimmed)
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

            val activeProfile = activeFamilyProfile.value
            val filteredResults = results
                .filter { ch ->
                    FamilyProfileFilter.isTextAllowed(
                        title = "${ch.displayName} ${ch.slug}",
                        categoryName = "",
                        profile = activeProfile,
                    )
                }
                .sortedByDescending { ch -> ch.isLive }
            searchState.update {
                it.copy(
                    results = filteredResults,
                    isSearching = false,
                    errorMessage = if (filteredResults.isEmpty()) lastError else null,
                )
            }
        }
    }

    fun refreshCatalog() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            catalogState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val langIso = selectedHomeLanguage.value.isoCode
            supervisorScope {
                launch {
                    val (topStreams, nextCursors, lastError) = fetchTopCatalogPages(providers, langIso)
                    homeNextCursors = nextCursors
                    mutableCanLoadMoreHome.value = nextCursors.isNotEmpty() &&
                        topStreams.size < MAX_CATALOG_STREAMS_IN_RAM
                    catalogState.update { cur ->
                        cur.copy(
                            liveStreams = topStreams,
                            isRefreshing = false,
                            errorMessage = if (topStreams.isEmpty()) lastError else null,
                        )
                    }
                    selectedHomeCategory.value?.takeIf { it.isNotBlank() }?.let { activeCat ->
                        loadStreamsForCategory(activeCat)
                    }
                }
                launch {
                    val favorites = runCatching { favoritesRepository.observeFavorites().first() }
                        .getOrDefault(emptyList())
                    val sortedLiveFavorites = loadLiveFavorites(providers, favorites)
                        .sortedByDescending { it.viewerCount }
                    catalogState.update { cur -> cur.copy(favoriteLiveStreams = sortedLiveFavorites) }
                    launch(Dispatchers.IO) {
                        runCatching { onPublishHomeChannel(sortedLiveFavorites) }
                    }
                }
            }
        }
    }

    fun openChannel(
        channel: Channel,
        title: String = channel.displayName,
        categoryName: String = "",
        startedAtEpochMs: Long? = null,
        viewerCount: Int = 0,
    ) {
        val cachedLive = if (startedAtEpochMs == null || viewerCount <= 0) findCachedLiveStream(channel) else null
        val resolvedStartedAt = startedAtEpochMs ?: cachedLive?.startedAtEpochMs
        val resolvedViewers = if (viewerCount > 0) viewerCount else (cachedLive?.viewerCount ?: 0)
        val current = activePlayback.value
        if (current != null && current.channel.compositeKey != channel.compositeKey) {
            previousPlayback = current
            mutableHasPreviousChannel.value = true
        }
        chatJob?.cancel()
        emoteLoadJob?.cancel()
        mirrorLookupJob?.cancel()
        resolveSourcesJob?.cancel()
        vodChatSyncJob?.cancel()
        vodChatSyncJob = null
        vodReplayEngine = null
        returnChannelProfile = null
        lastVodHeatmapBufferVersion = -1L
        chatHypeDetector.reset()
        mutableLiveHypeMoments.value = emptyList()
        mutableVodHypeHeatmap.value = emptyList()
        mutableActiveRaidAlert.value = null
        mutableInteractiveEventPill.value = null
        mutableChannelProfile.value = null
        mutableActiveChatMessages.value = emptyList()
        companionController?.setActivePlaybackSource(null)
        activePlayback.value = ActivePlaybackState(
            channel = channel,
            title = title,
            categoryName = categoryName,
            startedAtEpochMs = resolvedStartedAt,
            viewerCount = resolvedViewers,
            isLoading = true,
            chatChannel = channel,
        )
        companionController?.setActiveChannel(CompanionActiveChannel(channel, title))
        diagnostics?.record("Open channel: ${channel.platform.shortBadge}/${channel.slug}")
        recordWatchHistoryAsync(channel, title, categoryName)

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

        resolveSourcesJob = launchChannelSourceResolution(provider, channel)
        emoteLoadJob = viewModelScope.launch {
            runCatching { emoteRegistry.loadChannelEmotes(channel) }
        }
        if (channel.platform == Platform.TWITCH) {
            startCrossPlatformMirrorLookup(channel, title, categoryName)
        }

        chatJob = startChatCollection(
            scope = viewModelScope,
            provider = provider,
            channel = channel,
            activePlayback = activePlayback,
            activeChatMessages = mutableActiveChatMessages,
            onHighlightMessage = ::handleChatHighlightMessage,
            onRelayChatBatch = { batch ->
                companionController?.relayChatMessages(batch)
                handleIncomingChatBatchForHype(batch)
            },
        )
    }

    fun closePlayer() {
        chatJob?.cancel()
        chatJob = null
        emoteLoadJob?.cancel()
        emoteLoadJob = null
        mirrorLookupJob?.cancel()
        mirrorLookupJob = null
        secondaryChatJob?.cancel()
        secondaryChatJob = null
        resolveSourcesJob?.cancel()
        resolveSourcesJob = null
        secondaryResolveJob?.cancel()
        secondaryResolveJob = null
        raidClearJob?.cancel()
        eventPillClearJob?.cancel()
        vodChatSyncJob?.cancel()
        vodChatSyncJob = null
        vodReplayEngine = null
        chatHypeDetector.reset()
        mutableLiveHypeMoments.value = emptyList()
        mutableVodHypeHeatmap.value = emptyList()
        lastSavedVodPosMs = 0L
        previousPlayback = null
        mutableHasPreviousChannel.value = false
        mutableSecondaryPlayback.value = null
        mutableActiveRaidAlert.value = null
        mutableInteractiveEventPill.value = null
        mutableActiveChatMessages.value = emptyList()
        activePlayback.value = null
        companionController?.setActiveChannel(null)
        returnChannelProfile?.let { savedProfile ->
            returnChannelProfile = null
            mutableChannelProfile.value = savedProfile
        }
    }

    fun toggleFavorite(channel: Channel) {
        viewModelScope.launch {
            if (favoritesRepository.isFavorite(channel.platform, channel.id)) {
                favoritesRepository.removeFavorite(channel.platform, channel.id)
                catalogState.update { cur ->
                    cur.copy(
                        favoriteLiveStreams = cur.favoriteLiveStreams.filterNot {
                            it.channel.compositeKey == channel.compositeKey
                        },
                    )
                }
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
                syncAddedFavoriteLiveStatus(channel)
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
            val key = tv.streamhub.core.domain.model.canonicalChannelKey(platform, channelId)
            catalogState.update { cur ->
                cur.copy(
                    favoriteLiveStreams = cur.favoriteLiveStreams.filterNot { it.channel.compositeKey == key },
                )
            }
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
            ChatDisplayMode.OVERLAY -> ChatDisplayMode.FLOATING_OUTLINED
            ChatDisplayMode.FLOATING_OUTLINED -> ChatDisplayMode.SIDEBAR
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
        internal const val CONNECTED_NO_USERNAME_LABEL = "подключён"
        internal const val CHAT_BATCH_WINDOW_MS = 150L
    }
}

fun StreamHubViewModel.openStream(stream: StreamInfo) {
    openChannel(
        channel = stream.channel,
        title = stream.title,
        categoryName = stream.categoryName,
        startedAtEpochMs = stream.startedAtEpochMs,
        viewerCount = stream.viewerCount,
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

private const val INCOMING_CHAT_BUFFER_CAPACITY = 512

private fun startChatCollection(
    scope: kotlinx.coroutines.CoroutineScope,
    provider: StreamPlatformProvider,
    channel: Channel,
    activePlayback: MutableStateFlow<ActivePlaybackState?>,
    activeChatMessages: MutableStateFlow<List<ChatMessage>>,
    onHighlightMessage: (ChatMessage) -> Unit = {},
    onRelayChatBatch: (List<ChatMessage>) -> Unit = {},
): Job = scope.launch {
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
        if (currentPlayback != null && currentPlayback.chatChannel.compositeKey == channel.compositeKey) {
            onRelayChatBatch(batch)
            batch.forEach { msg ->
                if (msg.raidTargetSlug != null || msg.isSystemHighlight) {
                    onHighlightMessage(msg)
                }
            }
            activeChatMessages.update { currentMessages ->
                mergeChatMessageBatch(currentMessages, batch, StreamHubViewModel.MAX_CHAT_MESSAGES)
            }
        }
    }
}

private suspend fun fetchTopCatalogPages(
    providers: List<StreamPlatformProvider>,
    langIso: String?,
): Triple<List<StreamInfo>, Map<Platform, String>, String?> = supervisorScope {
    val results = providers.map { provider ->
        async {
            when (provider) {
                is CatalogBrowseCapableProvider -> provider.platform to provider.getStreamsPage(
                    limit = CATALOG_PAGE_SIZE,
                    language = langIso,
                    category = null,
                    cursor = null,
                )
                is CatalogFilterCapableProvider -> provider.platform to provider.getFilteredStreams(
                    limit = CATALOG_PAGE_SIZE,
                    language = langIso,
                    category = null,
                ).map { tv.streamhub.core.domain.model.StreamPage(it, null) }
                else -> provider.platform to provider.getTopStreams(limit = CATALOG_PAGE_SIZE)
                    .map { tv.streamhub.core.domain.model.StreamPage(it, null) }
            }
        }
    }.awaitAll()
    val streams = mutableListOf<StreamInfo>()
    val cursors = LinkedHashMap<Platform, String>()
    var lastError: String? = null
    results.forEach { (platform, outcome) ->
        outcome
            .onSuccess { page ->
                streams += page.streams
                page.nextCursor?.takeIf { it.isNotBlank() }?.let { cursors[platform] = it }
            }
            .onFailure { lastError = it.localizedMessage }
    }
    Triple(streams, cursors, lastError)
}

internal fun mergeChatMessageBatch(
    existing: List<ChatMessage>,
    incoming: List<ChatMessage>,
    maxMessages: Int,
): List<ChatMessage> {
    if (incoming.isEmpty()) return existing
    val existingIds = existing.mapTo(HashSet(existing.size + incoming.size)) { it.id }
    val uniqueIncoming = incoming.filter { existingIds.add(it.id) }
    if (uniqueIncoming.isEmpty()) return existing
    return (existing + uniqueIncoming).takeLast(maxMessages)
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
    selectedCategory: String? = null,
    selectedLanguage: StreamLanguageFilter = StreamLanguageFilter.ALL,
    sortMode: HomeSortMode = HomeSortMode.MIX,
): List<StreamInfo> {
    val langIso = selectedLanguage.isoCode
    val langFiltered = if (langIso == null) {
        streams
    } else {
        streams.filter { it.language.isBlank() || it.language.equals(langIso, ignoreCase = true) }
    }
    val categoryFiltered = if (selectedCategory.isNullOrBlank()) {
        langFiltered
    } else {
        langFiltered.filter { StreamCategoryMatcher.matches(it.categoryName, selectedCategory) }
    }
    val platformScoped = if (selectedPlatform != null) {
        categoryFiltered.filter { it.channel.platform == selectedPlatform }
    } else {
        categoryFiltered
    }
    return when {
        sortMode == HomeSortMode.FRESHEST -> platformScoped.sortedWith(
            compareByDescending<StreamInfo> { it.startedAtEpochMs ?: 0L }
                .thenByDescending { it.viewerCount },
        )
        sortMode == HomeSortMode.VIEWERS_DESC || selectedPlatform != null ->
            platformScoped.sortedByDescending { it.viewerCount }
        else -> interleaveStreamsByPlatform(platformScoped)
    }
}

private fun interleaveStreamsByPlatform(streams: List<StreamInfo>): List<StreamInfo> {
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

internal fun extractTopCategories(
    streams: List<StreamInfo>,
    selectedPlatform: Platform? = null,
    limit: Int = 10,
): List<String> {
    val scoped = if (selectedPlatform == null) {
        streams
    } else {
        streams.filter { it.channel.platform == selectedPlatform }
    }
    return scoped
        .filter { it.categoryName.isNotBlank() }
        .groupBy { StreamCategoryMatcher.canonicalKey(it.categoryName) }
        .entries
        .sortedByDescending { (_, group) -> group.sumOf { it.viewerCount.toLong() } }
        .take(limit)
        .map { (_, group) -> StreamCategoryMatcher.displayLabel(group.first().categoryName) }
}

private data class HomeFilterState(
    val homePlatform: Platform?,
    val homeLanguage: StreamLanguageFilter,
    val homeCategory: String?,
    val categoryStreams: List<StreamInfo>?,
    val isCategoryLoading: Boolean,
)

private data class NavAndCatalogState(
    val destination: TvDestination,
    val filters: HomeFilterState,
    val catalog: CatalogState,
    val search: SearchUiState,
)
