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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import tv.streamhub.core.chatui.ChatEmoteImageLoaders
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FamilyProfile

private const val EXIT_CONFIRM_TIMEOUT_MS = 2_500L
private const val TAB_FOCUS_DEBOUNCE_MS = 120L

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
    val liveHubListState = rememberLazyListState()
    val tabFocusRequesters = remember { List(TvDestination.entries.size) { FocusRequester() } }

    if (activePlayback != null) {
        ActivePlayerHost(
            activePlayback = activePlayback,
            state = state,
            viewModel = viewModel,
            chatImageLoaders = chatImageLoaders,
            httpClient = httpClient,
            highlightNickname = configuredNicknames[activePlayback.channel.platform]
                ?.takeUnless { it == StreamHubViewModel.CONNECTED_NO_USERNAME_LABEL },
            modifier = modifier,
        )
        return
    }

    val activeProfile = channelProfile
    if (activeProfile != null) {
        ChannelProfileScreen(
            profile = activeProfile,
            isFavorite = activeProfile.channel.compositeKey in state.favoriteKeys,
            spoilerFreeVodMode = state.settings.spoilerFreeVodMode,
            callbacks = ChannelProfileCallbacks(
                onWatchLive = { viewModel.openChannel(it) },
                onToggleFavorite = viewModel::toggleFavorite,
                onToggleSpoilerFreeVod = viewModel::toggleSpoilerFreeVodMode,
                onOpenVod = viewModel::openVod,
                onOpenClip = viewModel::openClip,
                onClose = viewModel::closeChannelProfile,
            ),
            modifier = modifier,
        )
        return
    }

    StreamHubBrowseShell(
        state = state,
        viewModel = viewModel,
        liveHubListState = liveHubListState,
        tabFocusRequesters = tabFocusRequesters,
        modifier = modifier,
    )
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
    val callbacks = remember(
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
            onRetry = {
                val vod = activePlayback.vodInfo
                if (vod != null) {
                    viewModel.openVod(vod)
                } else {
                    viewModel.openChannel(
                        channel = activePlayback.channel,
                        title = activePlayback.title,
                        categoryName = activePlayback.categoryName,
                    )
                }
            },
            onClose = viewModel::closePlayer,
        )
    }
    val hooks = remember(viewModel, httpClient, multistreamCandidates) {
        PlayerRuntimeHooks(
            httpClient = httpClient,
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
        )
    }
    PlayerScreen(
        playback = activePlayback,
        chat = chatModel,
        isFavorite = activePlayback.channel.compositeKey in state.favoriteKeys,
        callbacks = callbacks,
        hooks = hooks,
        modifier = modifier,
    )
}

@Composable
private fun StreamHubBrowseShell(
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    liveHubListState: LazyListState,
    tabFocusRequesters: List<FocusRequester>,
    modifier: Modifier = Modifier,
) {
    val coroutineScope = rememberCoroutineScope()
    var exitConfirmArmed by remember { mutableStateOf(false) }
    var pendingFocusedTab by remember { mutableStateOf<TvDestination?>(null) }

    LaunchedEffect(exitConfirmArmed) {
        if (exitConfirmArmed) {
            delay(EXIT_CONFIRM_TIMEOUT_MS)
            exitConfirmArmed = false
        }
    }
    LaunchedEffect(pendingFocusedTab) {
        val target = pendingFocusedTab ?: return@LaunchedEffect
        delay(TAB_FOCUS_DEBOUNCE_MS)
        viewModel.selectDestination(target)
    }
    LaunchedEffect(state.selectedDestination) {
        exitConfirmArmed = false
    }
    LaunchedEffect(Unit) {
        runCatching { tabFocusRequesters[state.selectedDestination.ordinal].requestFocus() }
    }

    val interceptRootBack = state.selectedDestination != TvDestination.LIVE ||
        liveHubListState.firstVisibleItemIndex > 0 ||
        !exitConfirmArmed

    BackHandler(enabled = interceptRootBack) {
        when {
            state.selectedDestination != TvDestination.LIVE -> {
                pendingFocusedTab = null
                viewModel.selectDestination(TvDestination.LIVE)
                runCatching { tabFocusRequesters[TvDestination.LIVE.ordinal].requestFocus() }
            }
            liveHubListState.firstVisibleItemIndex > 0 -> {
                coroutineScope.launch {
                    liveHubListState.animateScrollToItem(0)
                    runCatching { tabFocusRequesters[TvDestination.LIVE.ordinal].requestFocus() }
                }
            }
            else -> exitConfirmArmed = true
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(horizontal = 40.dp, vertical = 28.dp),
        ) {
            val activeProfile by viewModel.activeFamilyProfile.collectAsStateWithLifecycle()
            TvTopNavigationBar(
                selected = state.selectedDestination,
                activeProfile = activeProfile,
                tabFocusRequesters = tabFocusRequesters,
                onCycleProfile = viewModel::cycleActiveFamilyProfile,
                onFocusTab = { pendingFocusedTab = it },
                onClickTab = {
                    pendingFocusedTab = null
                    viewModel.selectDestination(it)
                },
            )

            Spacer(modifier = Modifier.height(24.dp))

            StreamHubDestinationContent(
                state = state,
                viewModel = viewModel,
                liveHubListState = liveHubListState,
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
) {
    when (state.selectedDestination) {
        TvDestination.LIVE -> {
            val watchHistory by viewModel.watchHistory.collectAsStateWithLifecycle()
            val categories by viewModel.homeCategories.collectAsStateWithLifecycle()
            val selectedCategory by viewModel.activeHomeCategory.collectAsStateWithLifecycle()
            LiveHubScreen(
                data = LiveHubData(
                    favorites = state.favorites,
                    favoriteLiveStreams = state.favoriteLiveStreams,
                    liveStreams = state.liveStreams,
                    watchHistory = watchHistory,
                    selectedHomePlatform = state.selectedHomePlatform,
                    selectedHomeLanguage = state.selectedHomeLanguage,
                    categories = categories,
                    selectedHomeCategory = selectedCategory,
                    isRefreshing = state.isRefreshing,
                    errorMessage = state.catalogError,
                ),
                callbacks = LiveHubCallbacks(
                    onSelectHomePlatform = viewModel::selectHomePlatform,
                    onSelectHomeLanguage = viewModel::selectHomeLanguage,
                    onSelectHomeCategory = viewModel::selectHomeCategory,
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

        TvDestination.FAVORITES -> {
            val liveKeys = remember(state.favoriteLiveStreams) {
                state.favoriteLiveStreams.mapTo(mutableSetOf()) { it.channel.compositeKey }
            }
            FavoritesScreen(
                favorites = state.favorites,
                liveKeys = liveKeys,
                onWatchChannel = { viewModel.openChannel(it) },
                onOpenChannelProfile = viewModel::openChannelProfile,
                onRemoveFavorite = viewModel::removeFavorite,
            )
        }

        TvDestination.SEARCH -> SearchScreen(
            search = state.search,
            favoriteKeys = state.favoriteKeys,
            callbacks = SearchCallbacks(
                onQueryChange = viewModel::updateSearchQuery,
                onSubmitSearch = viewModel::performSearch,
                onSelectPlatform = viewModel::selectSearchPlatform,
                onOpenChannel = { viewModel.openChannel(it) },
                onOpenChannelProfile = viewModel::openChannelProfile,
                onToggleFavorite = viewModel::toggleFavorite,
                onOpenSettings = { viewModel.selectDestination(TvDestination.SETTINGS) },
            ),
        )

        TvDestination.SETTINGS -> SettingsDestinationHost(state = state, viewModel = viewModel)
    }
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
    SettingsScreen(
        settings = state.settings,
        companion = state.companion,
        otaState = otaState,
        currentVersionName = viewModel.otaUpdater?.currentVersionName ?: "1.2.4",
        oauthState = oauthState,
        savedTwitchUsername = configuredNicknames[tv.streamhub.core.domain.model.Platform.TWITCH],
        savedKickUsername = configuredNicknames[tv.streamhub.core.domain.model.Platform.KICK],
        savedVkUsername = configuredNicknames[tv.streamhub.core.domain.model.Platform.VK_VIDEO],
        oauthCallbacks = OAuthLoginCallbacks(
            onStartTwitchQrLogin = viewModel::startTwitchQrLogin,
            onCancelTwitchQrLogin = viewModel::cancelTwitchQrLogin,
            onImportTwitchFollows = viewModel::importTwitchFollowedChannels,
            onDisconnectTwitch = viewModel::disconnectTwitchAccount,
            onOpenCompanionOAuth = viewModel::ensureCompanionStartedForOAuth,
            onDisconnectKick = { viewModel.disconnectPlatformAccount(tv.streamhub.core.domain.model.Platform.KICK) },
            onDisconnectVk = { viewModel.disconnectPlatformAccount(tv.streamhub.core.domain.model.Platform.VK_VIDEO) },
        ),
        callbacks = SettingsCallbacks(
            onCycleEmoteMode = viewModel::cycleEmotePerformanceMode,
            onCycleBufferProfile = viewModel::cycleBufferProfile,
            onCycleChatDisplayMode = viewModel::cycleChatDisplayMode,
            onCycleChatOpacity = viewModel::cycleChatOpacity,
            onCycleChatFontScale = viewModel::cycleChatFontScale,
            onToggleStatsForNerds = viewModel::toggleStatsForNerds,
            onToggleAutoFrameRate = viewModel::toggleAutoFrameRate,
            onToggleTunneledPlayback = viewModel::toggleTunneledPlayback,
            onCycleVideoRenderSurfaceMode = viewModel::cycleVideoRenderSurfaceMode,
            onCycleAudioBoost = viewModel::cycleAudioBoostDb,
            onToggleClockOverlay = viewModel::toggleClockOverlay,
            onToggleHideChatBots = viewModel::toggleHideChatBots,
            onToggleHideChatCommands = viewModel::toggleHideChatCommands,
            onCycleDnsMode = viewModel::cycleDnsOverHttpsMode,
            onCycleAdBreakBehavior = viewModel::cycleAdBreakBehavior,
            onClearCustomHlsRelay = viewModel::clearCustomHlsRelayUrl,
            onToggleSpoilerFreeVod = viewModel::toggleSpoilerFreeVodMode,
            onCycleFamilyProfile = viewModel::cycleActiveFamilyProfile,
            onToggleCompanionServer = viewModel::toggleCompanionServer,
            onCheckOtaUpdate = viewModel::checkForOtaUpdate,
            onDownloadOtaUpdate = viewModel::downloadOtaUpdate,
            onInstallOtaApk = { apk -> GitHubReleaseUpdater.launchApkInstaller(context, apk) },
        ),
    )
}

@Composable
private fun TvTopNavigationBar(
    selected: TvDestination,
    activeProfile: FamilyProfile,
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
                Tab(
                    selected = selected == destination,
                    onFocus = { onFocusTab(destination) },
                    onClick = { onClickTab(destination) },
                    modifier = tabModifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = destination.title,
                        fontSize = 16.sp,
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
