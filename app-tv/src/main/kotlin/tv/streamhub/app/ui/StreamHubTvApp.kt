package tv.streamhub.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import tv.streamhub.app.system.GitHubReleaseUpdater
import tv.streamhub.app.system.OtaUpdateUiState
import tv.streamhub.core.chatui.ChatEmoteImageLoaders
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FamilyProfile
import tv.streamhub.core.network.AppVersionConstants

private const val EXIT_CONFIRM_TIMEOUT_MS = 2_500L
private const val TAB_FOCUS_DEBOUNCE_MS = 260L

@Composable
fun StreamHubTvApp(
    viewModel: StreamHubViewModel,
    modifier: Modifier = Modifier,
    chatImageLoaders: ChatEmoteImageLoaders? = null,
    httpClient: OkHttpClient? = null,
    pendingDeepLinkFlow: StateFlow<Channel?>? = null,
    onConsumeDeepLink: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val configuredNicknames by viewModel.configuredNicknames.collectAsStateWithLifecycle()
    val channelProfile by viewModel.channelProfile.collectAsStateWithLifecycle()
    val pendingDeepLink = pendingDeepLinkFlow?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(pendingDeepLink) {
        val target = pendingDeepLink ?: return@LaunchedEffect
        onConsumeDeepLink()
        viewModel.openChannel(target)
    }
    val activePlayback = state.activePlayback
    val activeMosaic = viewModel.mosaicQuadState.collectAsStateWithLifecycle().value
    val activeProfile = channelProfile
    val pendingUndoFavorite by viewModel.pendingUndoFavorite.collectAsStateWithLifecycle()
    val liveFavoriteToast by viewModel.liveFavoriteToast.collectAsStateWithLifecycle()
    var contextMenuTarget by remember { mutableStateOf<ChannelContextMenuTarget?>(null) }
    val liveHubListState = rememberLazyListState()
    val categoriesGridState = rememberLazyGridState()
    val tabFocusRequesters = remember { List(TvDestination.entries.size) { FocusRequester() } }
    LaunchedEffect(viewModel) {
        viewModel.runForegroundFavoriteLiveWatcher()
    }

    CompositionLocalProvider(
        LocalOpenChannelContextMenu provides { target -> contextMenuTarget = target },
    ) {
        Box(modifier = modifier.fillMaxSize()) {
            when {
                activePlayback != null -> ActivePlayerHost(
                    activePlayback = activePlayback,
                    state = state,
                    viewModel = viewModel,
                    chatImageLoaders = chatImageLoaders,
                    httpClient = httpClient,
                    highlightNickname = configuredNicknames[activePlayback.chatChannel.platform]
                        ?.takeUnless { it == StreamHubViewModel.CONNECTED_NO_USERNAME_LABEL },
                    modifier = Modifier.fillMaxSize(),
                )
                activeMosaic != null -> MosaicQuadHost(
                    mosaicState = activeMosaic,
                    state = state,
                    viewModel = viewModel,
                    httpClient = httpClient,
                    modifier = Modifier.fillMaxSize(),
                )
                activeProfile != null -> ChannelProfileScreen(
                    profile = activeProfile,
                    isFavorite = activeProfile.channel.compositeKey in state.favoriteKeys,
                    spoilerFreeVodMode = state.settings.spoilerFreeVodMode,
                    callbacks = ChannelProfileCallbacks(
                        onWatchLive = { viewModel.openChannel(it) },
                        onToggleFavorite = viewModel::toggleFavoriteWithUndo,
                        onToggleSpoilerFreeVod = viewModel::toggleSpoilerFreeVodMode,
                        onOpenVod = viewModel::openVod,
                        onOpenClip = viewModel::openClip,
                        onClose = viewModel::closeChannelProfile,
                    ),
                    modifier = Modifier.fillMaxSize(),
                )
                else -> StreamHubBrowseShell(
                    state = state,
                    viewModel = viewModel,
                    liveHubListState = liveHubListState,
                    categoriesGridState = categoriesGridState,
                    tabFocusRequesters = tabFocusRequesters,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            StreamHubGlobalOverlays(
                state = state,
                viewModel = viewModel,
                contextMenuTarget = contextMenuTarget,
                pendingUndoFavorite = pendingUndoFavorite,
                liveFavoriteToast = liveFavoriteToast,
                onDismissContextMenu = { contextMenuTarget = null },
            )
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.StreamHubGlobalOverlays(
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    contextMenuTarget: ChannelContextMenuTarget?,
    pendingUndoFavorite: tv.streamhub.core.domain.model.FavoriteChannel?,
    liveFavoriteToast: tv.streamhub.core.domain.model.StreamInfo?,
    onDismissContextMenu: () -> Unit,
) {
    if (liveFavoriteToast != null) {
        LiveFavoriteOnlineToast(
            stream = liveFavoriteToast,
            canOpenSecondary = state.activePlayback != null,
            onSwitchNow = { stream ->
                viewModel.dismissLiveFavoriteNotification()
                viewModel.openStream(stream)
            },
            onOpenSecondWindow = { stream ->
                viewModel.dismissLiveFavoriteNotification()
                viewModel.openSecondaryStream(stream)
            },
            onDismiss = viewModel::dismissLiveFavoriteNotification,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 24.dp, end = 24.dp),
        )
    }
    if (pendingUndoFavorite != null) {
        FavoriteUndoRemovalBanner(
            removed = pendingUndoFavorite,
            onUndo = viewModel::undoRemoveFavorite,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 28.dp),
        )
    }
    if (contextMenuTarget != null) {
        val key = contextMenuTarget.channel.compositeKey
        ChannelContextMenuDialog(
            state = ChannelContextMenuState(
                target = contextMenuTarget,
                isFavorite = key in state.favoriteKeys,
                isPinned = key in state.settings.pinnedFavoriteKeys,
                canOpenSecondary = true,
            ),
            callbacks = ChannelContextMenuCallbacks(
                onOpenSecondary = { target ->
                    onDismissContextMenu()
                    viewModel.openAsSecondWindowFromContext(target)
                },
                onTogglePin = { channel ->
                    onDismissContextMenu()
                    viewModel.togglePinFavorite(channel)
                },
                onOpenProfile = { channel ->
                    onDismissContextMenu()
                    viewModel.openChannelProfile(channel)
                },
                onToggleFavorite = { channel ->
                    onDismissContextMenu()
                    viewModel.toggleFavoriteWithUndo(channel)
                },
                onDismiss = onDismissContextMenu,
            ),
        )
    }
}

@Composable
private fun ActivePlayerHost(
    activePlayback: ActivePlaybackState,
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    chatImageLoaders: ChatEmoteImageLoaders?,
    httpClient: OkHttpClient?,
    highlightNickname: String?,
    modifier: Modifier = Modifier,
) {
    val watchHistory by viewModel.watchHistory.collectAsStateWithLifecycle()
    val multistreamCandidates = remember(state.favoriteLiveStreams, state.liveStreams) {
        (state.favoriteLiveStreams + state.liveStreams).distinctBy { it.channel.compositeKey }
    }
    val chatModel = remember(viewModel, state.settings, chatImageLoaders, highlightNickname) {
        PlayerChatModel(
            messagesFlow = viewModel.activeChatMessages,
            emoteRegistry = viewModel.emoteRegistry,
            settings = state.settings,
            imageLoader = chatImageLoaders?.forMode(state.settings.emotePerformanceMode),
            highlightNickname = highlightNickname,
        )
    }
    val callbacks = rememberPlayerScreenCallbacks(viewModel = viewModel, activePlayback = activePlayback)
    val pipActive = (androidx.compose.ui.platform.LocalContext.current.findActivity() as? tv.streamhub.app.MainActivity)
        ?.pipActive?.value == true
    val hooks = remember(viewModel, httpClient, multistreamCandidates, state.favoriteLiveStreams, watchHistory) {
        PlayerRuntimeHooks(
            httpClient = httpClient,
            companionController = viewModel.companionController,
            networkReconnectEvents = viewModel.networkReconnectEvents,
            remotePlayerActions = viewModel.remotePlayerActions,
            toastMessageFlow = viewModel.playerToastMessage,
            secondaryPlaybackFlow = viewModel.secondaryPlayback,
            unifiedCrossChatFlow = viewModel.unifiedCrossChatEnabled,
            activeRaidAlertFlow = viewModel.activeRaidAlert,
            interactiveEventPillFlow = viewModel.interactiveEventPill,
            hasPreviousChannelFlow = viewModel.hasPreviousChannel,
            liveHypeMomentsFlow = viewModel.liveHypeMoments,
            vodHypeHeatmapFlow = viewModel.vodHypeHeatmap,
            privateListeningActiveFlow = viewModel.privateListeningActive,
            multistreamCandidates = multistreamCandidates,
            favoriteLiveStreams = state.favoriteLiveStreams,
            watchHistory = watchHistory,
            onToggleClockOverlay = viewModel::toggleClockOverlay,
            onCycleVideoRenderSurfaceMode = viewModel::cycleVideoRenderSurfaceMode,
        )
    }
    PlayerScreen(
        playback = activePlayback,
        chat = chatModel,
        isFavorite = activePlayback.channel.compositeKey in state.favoriteKeys,
        callbacks = callbacks,
        hooks = hooks,
        isInPipMode = pipActive,
        modifier = modifier,
    )
}

@Composable
private fun rememberPlayerScreenCallbacks(
    viewModel: StreamHubViewModel,
    activePlayback: ActivePlaybackState,
): PlayerScreenCallbacks = remember(
    viewModel,
    activePlayback.channel,
    activePlayback.title,
    activePlayback.categoryName,
    activePlayback.vodInfo,
) {
    PlayerScreenCallbacks(
        onToggleFavorite = { viewModel.toggleFavorite(activePlayback.channel) },
        onToggleStatsForNerds = viewModel::toggleStatsForNerds,
        onCycleChatDisplayMode = viewModel::cycleChatDisplayMode,
        onCycleAudioBoost = viewModel::cycleAudioBoostDb,
        onZapChannel = { delta -> viewModel.zapChannel(delta) },
        onSwitchToLastChannel = { viewModel.switchToLastChannel() },
        onSendQuickReaction = viewModel::sendQuickChatReaction,
        onOpenSecondaryStream = viewModel::openSecondaryStream,
        onCloseSecondaryStream = viewModel::closeSecondaryStream,
        onSwapMultistreamWindows = viewModel::swapMultistreamWindows,
        onToggleUnifiedCrossChat = viewModel::toggleUnifiedCrossChat,
        onAcceptRaidAlert = viewModel::acceptRaidAlert,
        onDismissRaidAlert = viewModel::dismissRaidAlert,
        onOpenChannelProfile = { viewModel.openChannelProfile(activePlayback.channel) },
        onVodPositionTick = viewModel::onVodPositionTick,
        onToggleSpoilerFreeVod = viewModel::toggleSpoilerFreeVodMode,
        onSwitchToMirrorVideo = viewModel::switchToCrossPlatformMirrorVideo,
        onRestoreOriginalVideo = viewModel::restoreOriginalVideoFromHybrid,
        onOpenChannelFromDrawer = { stream -> viewModel.openStream(stream) },
        onPlaybackEnded = viewModel::playNextClip,
        onOpenMosaicQuad = viewModel::openMosaicQuad,
        onRefreshLiveMeta = viewModel::refreshActiveLiveMetadata,
        onRetry = {
            val vod = activePlayback.vodInfo
            if (vod != null) {
                viewModel.openVod(vod)
            } else {
                viewModel.openChannel(
                    channel = activePlayback.channel,
                    title = activePlayback.title,
                    categoryName = activePlayback.categoryName,
                    startedAtEpochMs = activePlayback.startedAtEpochMs,
                    viewerCount = activePlayback.viewerCount,
                )
            }
        },
        onClose = viewModel::closePlayer,
    )
}

@Composable
private fun StreamHubBrowseShell(
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    liveHubListState: LazyListState,
    categoriesGridState: LazyGridState,
    tabFocusRequesters: List<FocusRequester>,
    modifier: Modifier = Modifier,
) {
    val otaState by viewModel.otaUpdateState.collectAsStateWithLifecycle()
    val hasOtaUpdate = otaState is OtaUpdateUiState.Available || otaState is OtaUpdateUiState.ReadyToInstall
    var exitConfirmArmed by remember { mutableStateOf(false) }
    var pendingFocusedTab by remember { mutableStateOf<TvDestination?>(null) }

    BindBrowseBackAndTabEffects(
        selectedDestination = state.selectedDestination,
        liveHubListState = liveHubListState,
        tabFocusRequesters = tabFocusRequesters,
        exitConfirmArmed = exitConfirmArmed,
        pendingFocusedTab = pendingFocusedTab,
        onExitConfirmChange = { exitConfirmArmed = it },
        onClearPendingTab = { pendingFocusedTab = null },
        onSelectDestination = viewModel::selectDestination,
    )

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 40.dp, vertical = 24.dp),
        ) {
            val activeProfile by viewModel.activeFamilyProfile.collectAsStateWithLifecycle()
            TvTopNavigationBar(
                selected = state.selectedDestination,
                activeProfile = activeProfile,
                hasOtaUpdate = hasOtaUpdate,
                tabFocusRequesters = tabFocusRequesters,
                onCycleProfile = viewModel::cycleActiveFamilyProfile,
                onFocusTab = { pendingFocusedTab = it },
                onClickTab = {
                    pendingFocusedTab = null
                    viewModel.selectDestination(it)
                },
            )
            Spacer(modifier = Modifier.height(18.dp))
            StreamHubDestinationContent(
                state = state,
                viewModel = viewModel,
                liveHubListState = liveHubListState,
                categoriesGridState = categoriesGridState,
            )
        }
        if (exitConfirmArmed) {
            PlayerStatusBadge(
                text = exitBackHint(state.companion.isRunning),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 28.dp),
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun BindBrowseBackAndTabEffects(
    selectedDestination: TvDestination,
    liveHubListState: LazyListState,
    tabFocusRequesters: List<FocusRequester>,
    exitConfirmArmed: Boolean,
    pendingFocusedTab: TvDestination?,
    onExitConfirmChange: (Boolean) -> Unit,
    onClearPendingTab: () -> Unit,
    onSelectDestination: (TvDestination) -> Unit,
) {
    val coroutineScope = rememberCoroutineScope()
    LaunchedEffect(exitConfirmArmed) {
        if (exitConfirmArmed) {
            delay(EXIT_CONFIRM_TIMEOUT_MS)
            onExitConfirmChange(false)
        }
    }
    LaunchedEffect(pendingFocusedTab) {
        val target = pendingFocusedTab ?: return@LaunchedEffect
        delay(TAB_FOCUS_DEBOUNCE_MS)
        onSelectDestination(target)
    }
    LaunchedEffect(selectedDestination) { onExitConfirmChange(false) }
    LaunchedEffect(Unit) {
        runCatching { tabFocusRequesters[selectedDestination.ordinal].requestFocus() }
    }
    val interceptRootBack = selectedDestination != TvDestination.LIVE ||
        liveHubListState.firstVisibleItemIndex > 0 || !exitConfirmArmed
    BackHandler(enabled = interceptRootBack) {
        when {
            selectedDestination != TvDestination.LIVE -> {
                onClearPendingTab()
                onSelectDestination(TvDestination.LIVE)
                runCatching { tabFocusRequesters[TvDestination.LIVE.ordinal].requestFocus() }
            }
            liveHubListState.firstVisibleItemIndex > 0 -> {
                coroutineScope.launch {
                    liveHubListState.animateScrollToItem(0)
                    runCatching { tabFocusRequesters[TvDestination.LIVE.ordinal].requestFocus() }
                }
            }
            else -> onExitConfirmChange(true)
        }
    }
}

private fun exitBackHint(companionRunning: Boolean): String = if (companionRunning) {
    "QR-Компаньон активен • нажмите «Назад» ещё раз для выхода"
} else {
    "Нажмите «Назад» ещё раз для выхода из StreamHub TV"
}

@Composable
private fun StreamHubDestinationContent(
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    liveHubListState: LazyListState,
    categoriesGridState: LazyGridState,
) {
    val homeCategories by viewModel.homeCategories.collectAsStateWithLifecycle()
    when (state.selectedDestination) {
        TvDestination.LIVE -> LiveDestinationHost(
            state = state,
            viewModel = viewModel,
            homeCategories = homeCategories,
            liveHubListState = liveHubListState,
        )

        TvDestination.CATEGORIES -> CategoriesDestinationHost(
            viewModel = viewModel,
            categoriesGridState = categoriesGridState,
        )

        TvDestination.FAVORITES -> {
            val liveKeys = remember(state.favoriteLiveStreams) {
                state.favoriteLiveStreams.mapTo(mutableSetOf()) { it.channel.compositeKey }
            }
            FavoritesScreen(
                favorites = state.favorites,
                favoriteLiveStreams = state.favoriteLiveStreams,
                liveKeys = liveKeys,
                pinnedKeys = state.settings.pinnedFavoriteKeys,
                onWatchChannel = { viewModel.openChannel(it) },
                onOpenChannelProfile = viewModel::openChannelProfile,
            )
        }

        TvDestination.SEARCH -> SearchScreen(
            search = state.search,
            favoriteKeys = state.favoriteKeys,
            recentQueries = state.settings.recentSearchQueries,
            liveCategoryTags = homeCategories,
            callbacks = SearchCallbacks(
                onQueryChange = viewModel::updateSearchQuery,
                onSubmitSearch = viewModel::performSearch,
                onSelectPlatform = viewModel::selectSearchPlatform,
                onOpenChannel = { viewModel.openChannel(it) },
                onOpenChannelProfile = viewModel::openChannelProfile,
                onToggleFavorite = viewModel::toggleFavoriteWithUndo,
                onOpenCategory = { categoryName ->
                    viewModel.selectHomeCategory(categoryName)
                    viewModel.selectDestination(TvDestination.LIVE)
                },
                onOpenSettings = { viewModel.selectDestination(TvDestination.SETTINGS) },
            ),
        )

        TvDestination.SETTINGS -> SettingsDestinationHost(state = state, viewModel = viewModel)
    }
}

@Composable
private fun LiveDestinationHost(
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    homeCategories: List<String>,
    liveHubListState: LazyListState,
) {
    val watchHistory by viewModel.watchHistory.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.activeHomeCategory.collectAsStateWithLifecycle()
    val canLoadMore by viewModel.canLoadMoreHome.collectAsStateWithLifecycle()
    val isLoadingMore by viewModel.isLoadingMoreHome.collectAsStateWithLifecycle()
    LaunchedEffect(
        state.selectedHomePlatform,
        state.selectedHomeLanguage,
        selectedCategory,
        state.settings.homeSortMode,
    ) {
        if (liveHubListState.firstVisibleItemIndex > 1) {
            liveHubListState.scrollToItem(0)
        }
    }
    LiveHubScreen(
        data = LiveHubData(
            favorites = state.favorites,
            favoriteLiveStreams = state.favoriteLiveStreams,
            liveStreams = state.liveStreams,
            watchHistory = watchHistory,
            selectedHomePlatform = state.selectedHomePlatform,
            selectedHomeLanguage = state.selectedHomeLanguage,
            homeSortMode = state.settings.homeSortMode,
            categories = homeCategories,
            selectedHomeCategory = selectedCategory,
            isRefreshing = state.isRefreshing,
            canLoadMore = canLoadMore,
            isLoadingMore = isLoadingMore,
            errorMessage = state.catalogError,
        ),
        callbacks = LiveHubCallbacks(
            onSelectHomePlatform = viewModel::selectHomePlatform,
            onSelectHomeLanguage = viewModel::selectHomeLanguage,
            onSelectHomeCategory = viewModel::selectHomeCategory,
            onCycleSortMode = viewModel::cycleHomeSortMode,
            onResetFilters = viewModel::resetHomeFilters,
            onOpenMosaicQuad = viewModel::openMosaicQuad,
            onOpenCategoriesTab = { viewModel.selectDestination(TvDestination.CATEGORIES) },
            onLoadMore = viewModel::loadMoreHomeStreams,
            onOpenStream = { viewModel.openStream(it) },
            onOpenHistoryEntry = { entry ->
                viewModel.openChannel(
                    channel = entry.toChannel(),
                    title = entry.title.ifBlank { entry.displayName },
                    categoryName = entry.categoryName,
                )
            },
            onRefresh = viewModel::refreshCatalog,
        ),
        listState = liveHubListState,
    )
}

@Composable
private fun CategoriesDestinationHost(
    viewModel: StreamHubViewModel,
    categoriesGridState: LazyGridState,
) {
    val categoriesState by viewModel.categoriesState.collectAsStateWithLifecycle()
    CategoriesCatalogScreen(
        state = categoriesState,
        callbacks = CategoriesCatalogCallbacks(
            onSelectPlatform = viewModel::selectCategoriesPlatform,
            onSelectLanguage = viewModel::selectCategoriesLanguage,
            onOpenCategory = viewModel::openCategoryCatalog,
            onCloseCategory = viewModel::closeSelectedCategory,
            onLoadMoreCategories = viewModel::loadMoreCategories,
            onLoadMoreStreams = viewModel::loadMoreCategoryStreams,
            onOpenStream = { viewModel.openStream(it) },
            onRefresh = { viewModel.loadCategoriesCatalog(forceRefresh = true) },
        ),
        categoriesGridState = categoriesGridState,
    )
}

@Composable
private fun SettingsDestinationHost(
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
) {
    val context = LocalContext.current
    val otaState by viewModel.otaUpdateState.collectAsStateWithLifecycle()
    val oauthState by viewModel.twitchOAuthState.collectAsStateWithLifecycle()
    val configuredNicknames by viewModel.configuredNicknames.collectAsStateWithLifecycle()
    val relayTestStatus by viewModel.relayTestStatus.collectAsStateWithLifecycle()
    var otaInstallFeedback by remember { mutableStateOf<String?>(null) }
    SettingsScreen(
        settings = state.settings,
        companion = state.companion,
        otaState = otaState,
        currentVersionName = viewModel.otaUpdater?.currentVersionName ?: AppVersionConstants.APP_VERSION,
        oauthState = oauthState,
        savedTwitchUsername = configuredNicknames[tv.streamhub.core.domain.model.Platform.TWITCH],
        savedKickUsername = configuredNicknames[tv.streamhub.core.domain.model.Platform.KICK],
        savedVkUsername = configuredNicknames[tv.streamhub.core.domain.model.Platform.VK_VIDEO],
        relayTestStatus = relayTestStatus,
        otaInstallFeedback = otaInstallFeedback,
        oauthCallbacks = buildOAuthLoginCallbacks(viewModel),
        callbacks = SettingsCallbacks(
            onCycleEmoteMode = viewModel::cycleEmotePerformanceMode,
            onCycleBufferProfile = viewModel::cycleBufferProfile,
            onCycleChatDisplayMode = viewModel::cycleChatDisplayMode,
            onCycleChatPosition = viewModel::cycleChatPosition,
            onCycleChatWidthDp = viewModel::cycleChatWidthDp,
            onCycleChatOpacity = viewModel::cycleChatOpacity,
            onCycleChatFontScale = viewModel::cycleChatFontScale,
            onToggleStatsForNerds = viewModel::toggleStatsForNerds,
            onToggleAutoFrameRate = viewModel::toggleAutoFrameRate,
            onToggleTunneledPlayback = viewModel::toggleTunneledPlayback,
            onCycleVideoRenderSurfaceMode = viewModel::cycleVideoRenderSurfaceMode,
            onCyclePreferredVideoQuality = viewModel::cyclePreferredVideoQuality,
            onCycleVideoCodecPreference = viewModel::cycleVideoCodecPreference,
            onCycleAudioBoost = viewModel::cycleAudioBoostDb,
            onToggleClockOverlay = viewModel::toggleClockOverlay,
            onToggleHideChatBots = viewModel::toggleHideChatBots,
            onToggleHideChatCommands = viewModel::toggleHideChatCommands,
            onCycleDnsMode = viewModel::cycleDnsOverHttpsMode,
            onCycleAdBreakBehavior = viewModel::cycleAdBreakBehavior,
            onCycleCustomHlsRelayState = viewModel::cycleCustomHlsRelayState,
            onTestCustomHlsRelay = viewModel::testCustomHlsRelayConnection,
            onClearCustomHlsRelay = viewModel::clearCustomHlsRelayUrl,
            onToggleSpoilerFreeVod = viewModel::toggleSpoilerFreeVodMode,
            onTogglePipOnHome = viewModel::togglePipOnHome,
            onCycleHudAutoHideSeconds = viewModel::cycleHudAutoHideSeconds,
            onToggleFloatingChatAutoFade = viewModel::toggleFloatingChatAutoFade,
            onCycleFamilyProfile = viewModel::cycleActiveFamilyProfile,
            onToggleCompanionServer = viewModel::toggleCompanionServer,
            onCheckOtaUpdate = {
                otaInstallFeedback = null
                viewModel.checkForOtaUpdate()
            },
            onDownloadOtaUpdate = { release ->
                otaInstallFeedback = null
                viewModel.downloadOtaUpdate(release)
            },
            onInstallOtaApk = { apk ->
                GitHubReleaseUpdater.launchApkInstaller(context, apk).fold(
                    onSuccess = { otaInstallFeedback = null },
                    onFailure = { err ->
                        otaInstallFeedback = err.localizedMessage
                            ?: "Не удалось открыть установщик (файл: ${apk.absolutePath})"
                    },
                )
            },
        ),
    )
}

private fun buildOAuthLoginCallbacks(viewModel: StreamHubViewModel): OAuthLoginCallbacks = OAuthLoginCallbacks(
    onStartTwitchQrLogin = viewModel::startTwitchQrLogin,
    onCancelTwitchQrLogin = viewModel::cancelTwitchQrLogin,
    onImportTwitchFollows = viewModel::importTwitchFollowedChannels,
    onDisconnectTwitch = viewModel::disconnectTwitchAccount,
    onOpenCompanionOAuth = viewModel::ensureCompanionStartedForOAuth,
    onStartKickQrLogin = {
        viewModel.startDirectPlatformQrLogin(tv.streamhub.core.domain.model.Platform.KICK)
    },
    onStartVkQrLogin = {
        viewModel.startDirectPlatformQrLogin(tv.streamhub.core.domain.model.Platform.VK_VIDEO)
    },
    onDisconnectKick = { viewModel.disconnectPlatformAccount(tv.streamhub.core.domain.model.Platform.KICK) },
    onDisconnectVk = { viewModel.disconnectPlatformAccount(tv.streamhub.core.domain.model.Platform.VK_VIDEO) },
)

@Composable
private fun TvTopNavigationBar(
    selected: TvDestination,
    activeProfile: FamilyProfile,
    hasOtaUpdate: Boolean,
    tabFocusRequesters: List<FocusRequester>,
    onCycleProfile: () -> Unit,
    onFocusTab: (TvDestination) -> Unit,
    onClickTab: (TvDestination) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "StreamHub TV",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            PlatformBadgeChip(text = "GMS-FREE", accentColor = Color(0xFF2EA043))
            Button(onClick = onCycleProfile) {
                Text(text = "${activeProfile.badge} ${activeProfile.name}", fontSize = 13.sp)
            }
        }

        TabRow(selectedTabIndex = selected.ordinal) {
            TvDestination.entries.forEachIndexed { index, destination ->
                val tabModifier = Modifier.focusRequester(tabFocusRequesters[index])
                val showUpdateDot = destination == TvDestination.SETTINGS && hasOtaUpdate
                Tab(
                    selected = selected == destination,
                    onFocus = { onFocusTab(destination) },
                    onClick = { onClickTab(destination) },
                    modifier = tabModifier.padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = if (showUpdateDot) "${destination.title} ●" else destination.title,
                        fontSize = 15.sp,
                        fontWeight = if (selected == destination) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SectionHeader(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = subtitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
        )
    }
}

@Composable
internal fun EmptyStateTvCard(
    title: String,
    description: String,
    badgeText: String,
    badgeColor: Color,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .width(300.dp)
            .height(116.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .padding(12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            PlatformBadgeChip(text = badgeText, accentColor = badgeColor)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    text = description,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun PlatformBadgeChip(
    text: String,
    accentColor: Color,
    textColor: Color = accentColor,
) {
    Box(
        modifier = Modifier
            .background(
                color = Color(0xD90D1117),
                shape = RoundedCornerShape(6.dp),
            )
            .background(
                color = accentColor.copy(alpha = 0.24f),
                shape = RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
