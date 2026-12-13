package tv.streamhub.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import tv.streamhub.app.R
import tv.streamhub.core.chatui.ChatOverlayPanel
import tv.streamhub.core.chatui.ChatPanelOptions
import tv.streamhub.core.domain.model.AdBreakBehavior
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatPanelPosition
import tv.streamhub.core.domain.model.PlaybackContentKind
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.PreferredVideoQuality
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.WatchHistoryEntry
import tv.streamhub.core.player.AutoFrameRateApplier
import tv.streamhub.core.player.MultistreamLayoutMode
import tv.streamhub.core.player.PlayerUiState
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.core.player.VideoResizeMode
import tv.streamhub.feature.companion.CompanionPlayerAction

internal enum class PlayerSubBar {
    NONE,
    QUALITY_PICKER,
    CHANNEL_SWITCHER,
    QUICK_REACTIONS,
    SECONDARY_PICKER,
    HYPE_RADAR,
    TOURNAMENT_CASTS,
}

internal data class MultistreamStateModel(
    val secondaryPlayback: ActivePlaybackState?,
    val layoutMode: MultistreamLayoutMode,
    val primaryAudioFocused: Boolean,
    val unifiedCrossChatEnabled: Boolean,
    val syncStepNonce: Int,
    val pendingSyncDeltaMs: Long,
    val onCycleLayoutMode: () -> Unit,
    val onSelectLayoutMode: (MultistreamLayoutMode) -> Unit,
    val onToggleAudioFocus: () -> Unit,
    val onNudgeSecondarySyncMs: (Long) -> Unit,
    val onAutoSyncPdt: () -> Unit,
    val onSecondaryPdtChanged: (Long?) -> Unit,
)

internal data class PlayerControlsModel(
    val playback: ActivePlaybackState,
    val playerState: PlayerUiState,
    val isFavorite: Boolean,
    val showStatsForNerds: Boolean,
    val chatDisplayMode: ChatDisplayMode,
    val autoFrameRateEnabled: Boolean,
    val appliedDisplayHz: Float?,
    val bufferProfile: PlayerBufferProfile,
    val controlsVisible: Boolean,
    val audioBoostDb: Int,
    val showClockOverlay: Boolean,
    val sleepDeadlineEpochMs: Long?,
    val quickReactionEmoteCodes: List<String>,
    val toastMessage: String?,
    val activeRaidAlert: RaidAlertInfo?,
    val interactiveEventPill: String?,
    val hasPreviousChannel: Boolean,
    val multistream: MultistreamStateModel,
    val multistreamCandidates: List<StreamInfo>,
    val favoriteLiveStreams: List<StreamInfo> = emptyList(),
    val watchHistory: List<WatchHistoryEntry> = emptyList(),
    val httpClient: OkHttpClient?,
    val activeSubBar: PlayerSubBar,
    val resizeMode: VideoResizeMode,
    val adBreakBehavior: AdBreakBehavior = AdBreakBehavior.DIM_10_PERCENT,
    val preferredVideoQuality: PreferredVideoQuality = PreferredVideoQuality.AUTO,
    val liveHypeMoments: List<HypeMoment> = emptyList(),
    val vodHypeHeatmap: List<Float> = emptyList(),
    val spoilerFreeVodMode: Boolean = false,
    val privateListeningActive: Boolean = false,
    val useTextureView: Boolean = true,
    val isReconnecting: Boolean = false,
    val onActiveSubBarChange: (PlayerSubBar) -> Unit,
    val onCycleResizeMode: () -> Unit,
    val onCycleSleepTimer: () -> Unit,
) {
    val secondaryPlayback: ActivePlaybackState?
        get() = multistream.secondaryPlayback
    val primaryAudioFocused: Boolean
        get() = multistream.primaryAudioFocused
}

private val HudBottomScrimBrush = Brush.verticalGradient(
    colors = listOf(Color.Transparent, Color(0xE60B0F17)),
)
private const val HUD_AUTO_HIDE_MS = 5_000L

data class PlayerRuntimeHooks(
    val httpClient: OkHttpClient? = null,
    val networkReconnectEvents: SharedFlow<Unit>? = null,
    val remotePlayerActions: SharedFlow<CompanionPlayerAction>? = null,
    val toastMessageFlow: StateFlow<String?>? = null,
    val secondaryPlaybackFlow: StateFlow<ActivePlaybackState?>? = null,
    val unifiedCrossChatFlow: StateFlow<Boolean>? = null,
    val activeRaidAlertFlow: StateFlow<RaidAlertInfo?>? = null,
    val interactiveEventPillFlow: StateFlow<String?>? = null,
    val hasPreviousChannelFlow: StateFlow<Boolean>? = null,
    val liveHypeMomentsFlow: StateFlow<List<HypeMoment>>? = null,
    val vodHypeHeatmapFlow: StateFlow<List<Float>>? = null,
    val privateListeningActiveFlow: StateFlow<Boolean>? = null,
    val multistreamCandidates: List<StreamInfo> = emptyList(),
    val favoriteLiveStreams: List<StreamInfo> = emptyList(),
    val watchHistory: List<WatchHistoryEntry> = emptyList(),
)

@Composable
private fun rememberMultistreamUiState(
    controller: StreamPlayerController,
    hooks: PlayerRuntimeHooks,
    primaryPdtMs: Long?,
): MultistreamStateModel {
    val secondaryPlayback = hooks.secondaryPlaybackFlow?.collectAsStateWithLifecycle()?.value
    val unifiedCrossChat = hooks.unifiedCrossChatFlow?.collectAsStateWithLifecycle()?.value ?: true
    var layoutMode by remember { mutableStateOf(MultistreamLayoutMode.PIP_80_20) }
    var primaryAudioFocused by remember { mutableStateOf(true) }
    var syncStepNonce by remember { mutableIntStateOf(0) }
    var pendingSyncDeltaMs by remember { mutableStateOf(0L) }
    var secondaryPdtMs by remember { mutableStateOf<Long?>(null) }

    return MultistreamStateModel(
        secondaryPlayback = secondaryPlayback,
        layoutMode = layoutMode,
        primaryAudioFocused = primaryAudioFocused,
        unifiedCrossChatEnabled = unifiedCrossChat,
        syncStepNonce = syncStepNonce,
        pendingSyncDeltaMs = pendingSyncDeltaMs,
        onCycleLayoutMode = {
            layoutMode = MultistreamLayoutMode.entries[(layoutMode.ordinal + 1) % MultistreamLayoutMode.entries.size]
            if (layoutMode == MultistreamLayoutMode.AUDIO_MIX) primaryAudioFocused = false
        },
        onSelectLayoutMode = { targetMode ->
            layoutMode = targetMode
            if (targetMode == MultistreamLayoutMode.AUDIO_MIX) primaryAudioFocused = false
        },
        onToggleAudioFocus = { primaryAudioFocused = !primaryAudioFocused },
        onNudgeSecondarySyncMs = { delta ->
            pendingSyncDeltaMs = delta
            syncStepNonce += 1
        },
        onAutoSyncPdt = {
            val delta = StreamPlayerController.computeCoStreamSyncDeltaMs(primaryPdtMs, secondaryPdtMs)
            if (delta != null && delta != 0L) {
                if (delta > 0L) {
                    pendingSyncDeltaMs = delta
                    syncStepNonce += 1
                } else {
                    controller.adjustLiveOffsetMs(-delta)
                }
            }
        },
        onSecondaryPdtChanged = { secondaryPdtMs = it },
    )
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    playback: ActivePlaybackState,
    chat: PlayerChatModel,
    isFavorite: Boolean,
    callbacks: PlayerScreenCallbacks,
    modifier: Modifier = Modifier,
    hooks: PlayerRuntimeHooks = PlayerRuntimeHooks(),
) {
    val context = LocalContext.current
    val settings = chat.settings
    val controller = remember(settings.bufferProfile, hooks.httpClient) {
        StreamPlayerController(context, settings.bufferProfile, hooks.httpClient)
    }
    val playerState by controller.uiState.collectAsStateWithLifecycle()
    val emoteRevision by chat.emoteRegistry.revision.collectAsStateWithLifecycle()
    val quickEmoteCodes = remember(emoteRevision) {
        chat.emoteRegistry.listAvailableEmotes(limit = 10).map { it.code }
    }
    val toastMessage = hooks.toastMessageFlow?.collectAsStateWithLifecycle()?.value
    val activeRaidAlert = hooks.activeRaidAlertFlow?.collectAsStateWithLifecycle()?.value
    val interactiveEventPill = hooks.interactiveEventPillFlow?.collectAsStateWithLifecycle()?.value
    val hasPreviousChannel = hooks.hasPreviousChannelFlow?.collectAsStateWithLifecycle()?.value ?: false
    val liveHypeMoments = hooks.liveHypeMomentsFlow?.collectAsStateWithLifecycle()?.value.orEmpty()
    val vodHypeHeatmap = hooks.vodHypeHeatmapFlow?.collectAsStateWithLifecycle()?.value.orEmpty()
    val privateListeningActive = hooks.privateListeningActiveFlow?.collectAsStateWithLifecycle()?.value ?: false
    val multistream = rememberMultistreamUiState(controller, hooks, playerState.programDateTimeMs)
    val afrApplier = remember(context) { context.findActivity()?.window?.let(::AutoFrameRateApplier) }
    var appliedDisplayHz by remember { mutableStateOf<Float?>(null) }
    var sleepDeadlineEpochMs by remember { mutableStateOf<Long?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var activeSubBar by remember { mutableStateOf(PlayerSubBar.NONE) }
    var resizeMode by remember { mutableStateOf(VideoResizeMode.FIT) }
    var lastInteractionNonce by remember { mutableIntStateOf(0) }
    var isReconnecting by remember { mutableStateOf(false) }
    val primaryControlFocus = remember { FocusRequester() }
    val rootFocusRequester = remember { FocusRequester() }
    val hasError = !isReconnecting && (playback.errorMessage ?: playerState.errorMessage) != null
    val useTextureView = rememberEffectiveUseTextureView(
        controller, playerState, settings.videoRenderSurfaceMode, settings.tunneledPlaybackEnabled,
    )
    val controlsModel = PlayerControlsModel(
        playback, playerState, isFavorite, settings.showStatsForNerds,
        settings.chatDisplayMode, settings.autoFrameRateEnabled, appliedDisplayHz,
        settings.bufferProfile, controlsVisible, settings.audioBoostDb,
        settings.showClockOverlay, sleepDeadlineEpochMs, quickEmoteCodes, toastMessage,
        activeRaidAlert, interactiveEventPill, hasPreviousChannel, multistream,
        hooks.multistreamCandidates, hooks.favoriteLiveStreams, hooks.watchHistory,
        hooks.httpClient, activeSubBar, resizeMode, settings.adBreakBehavior,
        settings.preferredVideoQuality, liveHypeMoments, vodHypeHeatmap,
        settings.spoilerFreeVodMode, privateListeningActive, useTextureView, isReconnecting,
        { activeSubBar = it },
        { resizeMode = VideoResizeMode.entries[(resizeMode.ordinal + 1) % VideoResizeMode.entries.size] },
    ) { sleepDeadlineEpochMs = cycleSleepDeadlineEpochMs(sleepDeadlineEpochMs) }
    val effectiveTunneling = settings.tunneledPlaybackEnabled &&
        !useTextureView && multistream.secondaryPlayback == null && settings.audioBoostDb == 0
    BindPlayerSideEffects(
        controller, controlsModel, effectiveTunneling, hooks, afrApplier, sleepDeadlineEpochMs,
        controlsVisible, lastInteractionNonce, hasError, primaryControlFocus, rootFocusRequester,
        callbacks, { appliedDisplayHz = it }, { isReconnecting = it },
        { activeSubBar = PlayerSubBar.NONE }, { controlsVisible = false },
    )
    val isVodOrClip = playback.contentKind != PlaybackContentKind.LIVE
    val keyHandlers = buildPlayerKeyHandlers(
        isVodOrClip = isVodOrClip,
        controller = controller,
        multistream = multistream,
        onReveal = { controlsVisible = true },
        onOpenDrawer = {
            controlsVisible = true
            if (!isVodOrClip) activeSubBar = PlayerSubBar.CHANNEL_SWITCHER
        },
    )
    val rootModifier = modifier.fillMaxSize().background(if (useTextureView) Color.Black else Color.Transparent)
        .focusRequester(rootFocusRequester).focusable()
        .onPreviewKeyEvent { keyEvent ->
            if (keyEvent.type == KeyEventType.KeyDown) lastInteractionNonce++
            handlePlayerKeyEvent(controlsVisible, keyEvent, keyHandlers, callbacks)
        }
    PlayerScreenLayout(
        controller, chat, controlsModel, primaryControlFocus, callbacks,
        { activeSubBar = PlayerSubBar.NONE; controlsVisible = false }, rootModifier,
    )
}

@Composable
@Suppress("LongParameterList")
private fun BindPlayerSideEffects(
    controller: StreamPlayerController,
    controlsModel: PlayerControlsModel,
    effectiveTunneling: Boolean,
    hooks: PlayerRuntimeHooks,
    afrApplier: AutoFrameRateApplier?,
    sleepDeadlineEpochMs: Long?,
    controlsVisible: Boolean,
    lastInteractionNonce: Int,
    hasError: Boolean,
    primaryControlFocus: FocusRequester,
    rootFocusRequester: FocusRequester,
    callbacks: PlayerScreenCallbacks,
    onAppliedHzChange: (Float?) -> Unit,
    onReconnectingChange: (Boolean) -> Unit,
    onClearSubBar: () -> Unit,
    onHideControls: () -> Unit,
) {
    BindMultistreamAudioAndFocus(
        controller, controlsModel.multistream, controlsModel.playerState.isAdBreakActive,
        controlsModel.adBreakBehavior, controlsModel.privateListeningActive, controlsVisible, primaryControlFocus,
    )
    BindAutoFrameRate(
        afrApplier, controlsModel.playback.channel.compositeKey, controlsModel.autoFrameRateEnabled,
        controlsModel.playerState.stats.videoFrameRateRaw, onAppliedHzChange,
    )
    BindPlayerHardwareAndSleep(controller, controlsModel, effectiveTunneling, hooks, sleepDeadlineEpochMs, callbacks)
    BindSmartAutoReconnect(
        controller = controller,
        playback = controlsModel.playback,
        playerState = controlsModel.playerState,
        onReconnectingChange = onReconnectingChange,
        onRetryFetchSources = callbacks.onRetry,
    )
    BindPlayerLifecycle(
        controller, controlsModel, controlsVisible, lastInteractionNonce, primaryControlFocus, rootFocusRequester,
    ) { onClearSubBar(); onHideControls() }
    BindPlayerBackHandler(
        controlsModel.activeSubBar, controlsVisible, hasError, primaryControlFocus,
        onClearSubBar, onHideControls, callbacks.onClose,
    )
}

@Composable
private fun BindPlayerBackHandler(
    activeSubBar: PlayerSubBar,
    controlsVisible: Boolean,
    hasError: Boolean,
    primaryControlFocus: FocusRequester,
    onClearSubBar: () -> Unit,
    onHideControls: () -> Unit,
    onClosePlayer: () -> Unit,
) {
    BackHandler {
        if (activeSubBar != PlayerSubBar.NONE) {
            onClearSubBar()
            runCatching { primaryControlFocus.requestFocus() }
        } else if (controlsVisible && !hasError) {
            onHideControls()
        } else {
            onClosePlayer()
        }
    }
}

@Composable
private fun BindMultistreamAudioAndFocus(
    controller: StreamPlayerController,
    multistream: MultistreamStateModel,
    isAdBreakActive: Boolean,
    adBreakBehavior: AdBreakBehavior,
    privateListeningActive: Boolean,
    controlsVisible: Boolean,
    primaryControlFocus: FocusRequester,
) {
    val secondaryPlayback = multistream.secondaryPlayback
    val primaryFocused = multistream.primaryAudioFocused &&
        multistream.layoutMode != MultistreamLayoutMode.AUDIO_MIX
    var hadSecondary by remember { mutableStateOf(false) }
    LaunchedEffect(
        controller,
        secondaryPlayback,
        primaryFocused,
        isAdBreakActive,
        adBreakBehavior,
        privateListeningActive,
    ) {
        val vol = computePrimaryAudioVolume(
            hasSecondary = secondaryPlayback != null,
            primaryFocused = primaryFocused,
            isAdBreakActive = isAdBreakActive,
            adBreakBehavior = adBreakBehavior,
            privateListeningActive = privateListeningActive,
        )
        controller.setVolume(vol)
    }
    LaunchedEffect(secondaryPlayback) {
        if (hadSecondary && secondaryPlayback == null && controlsVisible) {
            runCatching { primaryControlFocus.requestFocus() }
        }
        hadSecondary = secondaryPlayback != null
    }
}

@Composable
private fun PlayerScreenLayout(
    controller: StreamPlayerController,
    chat: PlayerChatModel,
    controlsModel: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hideSpoilerChat = controlsModel.spoilerFreeVodMode &&
        controlsModel.playback.contentKind != PlaybackContentKind.LIVE
    val displayMode = if (hideSpoilerChat) ChatDisplayMode.HIDDEN else chat.settings.chatDisplayMode
    val chatWidth = chat.settings.chatWidthDp.coerceIn(280, 480).dp
    val chatOnLeft = chat.settings.chatPosition == ChatPanelPosition.LEFT
    val showPlatformTag = controlsModel.secondaryPlayback != null &&
        controlsModel.multistream.unifiedCrossChatEnabled
    Row(modifier = modifier) {
        if (displayMode == ChatDisplayMode.SIDEBAR && chatOnLeft) {
            LiveChatPanelHost(
                chat = chat,
                displayMode = ChatDisplayMode.SIDEBAR,
                showPlatformTag = showPlatformTag,
                modifier = Modifier
                    .width(chatWidth)
                    .fillMaxHeight(),
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
        ) {
            PlayerVideoContainer(
                controller = controller,
                controlsModel = controlsModel,
                primaryControlFocus = primaryControlFocus,
                callbacks = callbacks,
                onHideControls = onHideControls,
                modifier = Modifier.fillMaxSize(),
            )
            if (displayMode == ChatDisplayMode.OVERLAY) {
                val isPipActive = controlsModel.secondaryPlayback != null &&
                    controlsModel.multistream.layoutMode == MultistreamLayoutMode.PIP_80_20
                val hudVisible = controlsModel.controlsVisible
                val (chatAlignment, bottomPad, heightFraction) = computeOverlayChatPlacement(
                    controlsVisible = hudVisible,
                    isPipActive = isPipActive,
                    chatPosition = chat.settings.chatPosition,
                )
                LiveChatPanelHost(
                    chat = chat,
                    displayMode = ChatDisplayMode.OVERLAY,
                    showPlatformTag = showPlatformTag,
                    modifier = Modifier
                        .align(chatAlignment)
                        .padding(
                            top = if (hudVisible) 76.dp else 0.dp,
                            start = if (chatOnLeft) 24.dp else 0.dp,
                            end = if (chatOnLeft) 0.dp else 24.dp,
                            bottom = bottomPad,
                        )
                        .width(chatWidth)
                        .fillMaxHeight(heightFraction),
                )
            }
        }
        if (displayMode == ChatDisplayMode.SIDEBAR && !chatOnLeft) {
            LiveChatPanelHost(
                chat = chat,
                displayMode = ChatDisplayMode.SIDEBAR,
                showPlatformTag = showPlatformTag,
                modifier = Modifier
                    .width(chatWidth)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun LiveChatPanelHost(
    chat: PlayerChatModel,
    displayMode: ChatDisplayMode,
    showPlatformTag: Boolean,
    modifier: Modifier = Modifier,
) {
    val messages by chat.messagesFlow.collectAsStateWithLifecycle()
    val settings = chat.settings
    val panelOptions = remember(
        settings.chatOverlayOpacity,
        settings.chatFontScale,
        settings.hideChatBots,
        settings.hideChatCommands,
        chat.highlightNickname,
        showPlatformTag,
    ) {
        ChatPanelOptions(
            opacity = settings.chatOverlayOpacity,
            fontScale = settings.chatFontScale,
            hideBots = settings.hideChatBots,
            hideCommands = settings.hideChatCommands,
            highlightNickname = chat.highlightNickname,
            showPlatformTag = showPlatformTag,
        )
    }
    ChatOverlayPanel(
        messages = messages,
        emoteRegistry = chat.emoteRegistry,
        emoteMode = settings.emotePerformanceMode,
        displayMode = displayMode,
        options = panelOptions,
        imageLoader = chat.imageLoader,
        modifier = modifier,
    )
}

@Composable
private fun BindPlayerHardwareAndSleep(
    controller: StreamPlayerController,
    controlsModel: PlayerControlsModel,
    effectiveTunneledPlayback: Boolean,
    hooks: PlayerRuntimeHooks,
    sleepDeadlineEpochMs: Long?,
    callbacks: PlayerScreenCallbacks,
) {
    val hasError = (controlsModel.playback.errorMessage ?: controlsModel.playerState.errorMessage) != null
    LaunchedEffect(controller, effectiveTunneledPlayback) {
        controller.setTunneledPlaybackEnabled(effectiveTunneledPlayback)
    }
    LaunchedEffect(controller, controlsModel.preferredVideoQuality) {
        controller.setPreferredVideoQuality(controlsModel.preferredVideoQuality)
    }
    LaunchedEffect(controller, controlsModel.audioBoostDb) {
        controller.setAudioBoostDb(controlsModel.audioBoostDb)
    }
    LaunchedEffect(hooks.networkReconnectEvents, hasError) {
        val events = hooks.networkReconnectEvents ?: return@LaunchedEffect
        events.collect {
            if (hasError) callbacks.onRetry()
        }
    }
    LaunchedEffect(hooks.remotePlayerActions, controller) {
        val actions = hooks.remotePlayerActions ?: return@LaunchedEffect
        actions.collect { action ->
            when (action) {
                CompanionPlayerAction.PLAY_PAUSE -> controller.togglePlayPause()
                CompanionPlayerAction.REWIND_30S -> controller.rewindLive30s()
                else -> Unit
            }
        }
    }
    LaunchedEffect(controller, controlsModel.playback.contentKind, controlsModel.playback.vodInfo?.compositeKey) {
        if (controlsModel.playback.contentKind == PlaybackContentKind.LIVE) return@LaunchedEffect
        while (true) {
            controller.refreshStats()
            val st = controller.uiState.value
            callbacks.onVodPositionTick(st.currentPositionMs, st.durationMs)
            delay(500L)
        }
    }
    LaunchedEffect(sleepDeadlineEpochMs) {
        val deadline = sleepDeadlineEpochMs ?: return@LaunchedEffect
        val remainingMs = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
        if (remainingMs > 0L) delay(remainingMs)
        controller.pause()
        callbacks.onClose()
    }
}

@Composable
private fun PlayerVideoContainer(
    controller: StreamPlayerController,
    controlsModel: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        PlayerVideoRow(controller = controller, controlsModel = controlsModel)

        val showAdCurtain = controlsModel.adBreakBehavior == AdBreakBehavior.DIM_VIDEO_AND_MUTE &&
            controlsModel.playerState.isAdBreakActive &&
            controlsModel.secondaryPlayback == null
        if (showAdCurtain) {
            val mirror = controlsModel.playback.crossPlatformMirror
                ?.takeIf { controlsModel.playback.hybridOriginalVideoChannel == null }
            AdBreakNightCurtainOverlay(
                platformName = controlsModel.playback.channel.platform.displayName,
                remainingSec = controlsModel.playerState.adBreakRemainingSec,
                mirror = mirror,
                onSwitchToMirror = callbacks.onSwitchToMirrorVideo,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (controlsModel.showStatsForNerds) {
            val activeSource = controlsModel.playerState.availableSources
                .getOrNull(controlsModel.playerState.activeSourceIndex)
            StatsForNerdsOverlay(
                stats = controlsModel.playerState.stats,
                bufferProfile = controlsModel.bufferProfile,
                sourceLabel = controlsModel.playerState.activeSourceLabel,
                autoFrameRateEnabled = controlsModel.autoFrameRateEnabled,
                appliedDisplayHz = controlsModel.appliedDisplayHz,
                authStatusNote = activeSource?.authStatusNote,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(24.dp),
            )
        }

        if (controlsModel.showClockOverlay || controlsModel.sleepDeadlineEpochMs != null) {
            PlayerTopRightBadges(
                showClock = controlsModel.showClockOverlay,
                sleepDeadlineEpochMs = controlsModel.sleepDeadlineEpochMs,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(24.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 480.dp)
                .padding(
                    top = if (controlsModel.showStatsForNerds) 144.dp else 20.dp,
                    start = 16.dp,
                    end = 16.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlayerTopCenterBanner(controlsModel = controlsModel)
            controlsModel.interactiveEventPill?.let { pillText ->
                InteractiveEventPill(text = pillText)
            }
        }

        PlayerCenterStatusOverlay(
            playback = controlsModel.playback,
            playerState = controlsModel.playerState,
            isReconnecting = controlsModel.isReconnecting,
            callbacks = callbacks,
            modifier = Modifier.align(Alignment.Center),
        )

        if (controlsModel.controlsVisible) {
            PlayerControlsOverlay(
                model = controlsModel,
                primaryControlFocus = primaryControlFocus,
                controller = controller,
                callbacks = callbacks,
                onHideControls = onHideControls,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun PlayerVideoRow(
    controller: StreamPlayerController,
    controlsModel: PlayerControlsModel,
) {
    val ms = controlsModel.multistream
    val secondary = ms.secondaryPlayback
    val isSplit = secondary != null && ms.layoutMode == MultistreamLayoutMode.SPLIT_50_50
    val isAudioMix = secondary != null && ms.layoutMode == MultistreamLayoutMode.AUDIO_MIX
    val secondaryHasAudio = computeSecondaryHasAudio(
        privateListeningActive = controlsModel.privateListeningActive,
        isAudioMix = isAudioMix,
        primaryAudioFocused = ms.primaryAudioFocused,
        isAdBreakActive = controlsModel.playerState.isAdBreakActive,
        adBreakBehavior = controlsModel.adBreakBehavior,
    )
    Box(modifier = Modifier.fillMaxSize()) {
        val primaryMod = if (isSplit) {
            val borderColor = if (ms.primaryAudioFocused) Color(0xFF53FC18) else Color(0x44FFFFFF)
            Modifier.align(Alignment.CenterStart).fillMaxWidth(0.5f).fillMaxHeight().border(2.dp, borderColor)
        } else {
            Modifier.fillMaxSize()
        }
        Box(modifier = primaryMod) {
            PlayerVideoSurface(
                controller = controller,
                keepScreenOn = controlsModel.playerState.isPlaying,
                resizeMode = controlsModel.resizeMode,
                useTextureView = controlsModel.useTextureView,
            )
        }
        if (secondary != null) {
            val secondaryMod = when {
                isSplit -> Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.5f).fillMaxHeight()
                isAudioMix -> Modifier.align(Alignment.TopEnd).padding(top = 68.dp, end = 24.dp)
                else -> Modifier.align(Alignment.TopEnd).padding(top = 68.dp, end = 24.dp).width(336.dp).height(189.dp)
            }
            SecondaryPlayerPane(
                secondary = secondary,
                isAudioFocused = secondaryHasAudio,
                httpClient = controlsModel.httpClient,
                maxVideoHeightPx = if (isSplit) 720 else 480,
                audioOnly = isAudioMix,
                headerAlignEnd = isSplit,
                syncDeltaStepNonce = ms.syncStepNonce,
                pendingSyncDeltaMs = ms.pendingSyncDeltaMs,
                onProgramDateTimeUpdate = ms.onSecondaryPdtChanged,
                modifier = secondaryMod,
            )
        }
    }
}

@Composable
private fun BindPlayerLifecycle(
    controller: StreamPlayerController,
    controlsModel: PlayerControlsModel,
    controlsVisible: Boolean,
    lastInteractionNonce: Int,
    primaryControlFocus: FocusRequester,
    rootFocusRequester: FocusRequester,
    onAutoHideControls: () -> Unit,
) {
    val playback = controlsModel.playback
    val isPlaying = controlsModel.playerState.isPlaying
    val hasError = (playback.errorMessage ?: controlsModel.playerState.errorMessage) != null
    val showStatsForNerds = controlsModel.showStatsForNerds

    val isLiveContent = playback.contentKind == PlaybackContentKind.LIVE
    LaunchedEffect(controller, playback.sources, playback.startPositionMs, isLiveContent) {
        if (playback.sources.isNotEmpty()) {
            controller.play(playback.sources, playback.startPositionMs, isLive = isLiveContent)
        }
    }
    val needPeriodicTick = showStatsForNerds ||
        (isLiveContent && controlsModel.adBreakBehavior != AdBreakBehavior.OFF) ||
        controlsModel.playerState.isAdBreakActive
    LaunchedEffect(controller, needPeriodicTick, showStatsForNerds) {
        if (!needPeriodicTick) return@LaunchedEffect
        while (true) {
            controller.refreshStats(includeFullStats = showStatsForNerds)
            delay(1_000L)
        }
    }
    val canAutoHideHud = controlsVisible && isPlaying && !hasError
    LaunchedEffect(canAutoHideHud, lastInteractionNonce, controlsModel.activeSubBar) {
        if (canAutoHideHud && controlsModel.activeSubBar == PlayerSubBar.NONE) {
            delay(HUD_AUTO_HIDE_MS)
            onAutoHideControls()
        }
    }
    LaunchedEffect(controlsVisible, hasError) {
        if (controlsVisible) {
            runCatching { primaryControlFocus.requestFocus() }
        } else if (!hasError) {
            runCatching { rootFocusRequester.requestFocus() }
        }
    }
    BindControllerActivityLifecycle(controller = controller)
}

@Composable
private fun BindControllerActivityLifecycle(controller: StreamPlayerController) {
    val lifecycleOwner = LocalLifecycleOwner.current
    var pausedByLifecycle by remember(controller) { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    pausedByLifecycle = controller.exoPlayer.playWhenReady
                    controller.pause()
                }
                Lifecycle.Event.ON_START -> {
                    if (pausedByLifecycle) {
                        pausedByLifecycle = false
                        controller.resumeToLiveEdge()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.release()
        }
    }
}

@Composable
private fun BindAutoFrameRate(
    afrApplier: AutoFrameRateApplier?,
    streamKey: String,
    autoFrameRateEnabled: Boolean,
    videoFrameRateRaw: Float,
    onAppliedHzChange: (Float?) -> Unit,
) {
    var lockedStreamKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(afrApplier, streamKey, autoFrameRateEnabled) {
        if (afrApplier == null || !autoFrameRateEnabled) {
            afrApplier?.restore()
            lockedStreamKey = null
            onAppliedHzChange(null)
        } else if (lockedStreamKey != null && lockedStreamKey != streamKey) {
            afrApplier.restore()
            lockedStreamKey = null
            onAppliedHzChange(null)
        }
    }

    LaunchedEffect(afrApplier, streamKey, autoFrameRateEnabled, videoFrameRateRaw) {
        val shouldApply = afrApplier != null && autoFrameRateEnabled && videoFrameRateRaw > 1f
        if (shouldApply && lockedStreamKey != streamKey) {
            lockedStreamKey = streamKey
            onAppliedHzChange(afrApplier!!.applyForVideoFps(videoFrameRateRaw))
        }
    }

    DisposableEffect(afrApplier) {
        onDispose {
            afrApplier?.restore()
            onAppliedHzChange(null)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerVideoSurface(
    controller: StreamPlayerController,
    keepScreenOn: Boolean,
    resizeMode: VideoResizeMode,
    useTextureView: Boolean,
) {
    val media3ResizeMode = when (resizeMode) {
        VideoResizeMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        VideoResizeMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        VideoResizeMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }
    val layoutRes = if (useTextureView) R.layout.player_view_texture else R.layout.player_view_surface
    key(layoutRes) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(layoutRes, null, false) as PlayerView).apply {
                    player = controller.exoPlayer
                    useController = false
                    this.keepScreenOn = keepScreenOn
                    this.resizeMode = media3ResizeMode
                }
            },
            update = { view ->
                if (view.player != controller.exoPlayer) {
                    view.player = controller.exoPlayer
                }
                if (view.keepScreenOn != keepScreenOn) {
                    view.keepScreenOn = keepScreenOn
                }
                if (view.resizeMode != media3ResizeMode) {
                    view.resizeMode = media3ResizeMode
                }
            },
            onRelease = { view ->
                view.player = null
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun PlayerCenterStatusOverlay(
    playback: ActivePlaybackState,
    playerState: PlayerUiState,
    isReconnecting: Boolean,
    callbacks: PlayerScreenCallbacks,
    modifier: Modifier = Modifier,
) {
    val combinedError = playback.errorMessage ?: playerState.errorMessage
    when {
        isReconnecting && playerState.reconnectAttempt > 0 -> TvLoadingBadge(
            text = "Переподключение (${playerState.reconnectAttempt}/${RECONNECT_BACKOFF_DELAYS_MS.size})...",
            modifier = modifier,
        )
        playback.isLoading -> TvLoadingBadge(text = "Загрузка потока...", modifier = modifier)
        combinedError != null -> PlayerErrorOverlay(
            message = combinedError,
            onRetry = callbacks.onRetry,
            onClose = callbacks.onClose,
            modifier = modifier,
        )
        playerState.isAudioOnly -> PlayerStatusBadge(
            text = "Режим радио • только звук",
            modifier = modifier,
        )
        playerState.isBuffering -> TvLoadingBadge(text = "Буферизация...", modifier = modifier)
    }
}

@Composable
private fun PlayerControlsOverlay(
    model: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(HudBottomScrimBrush)
            .padding(horizontal = 36.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlayerSubBarHost(
            model = model,
            controller = controller,
            primaryControlFocus = primaryControlFocus,
            callbacks = callbacks,
        )
        PlayerChannelHeader(
            playback = model.playback,
            spoilerFree = model.spoilerFreeVodMode && model.playback.contentKind != PlaybackContentKind.LIVE,
        )
        if (model.playback.contentKind != PlaybackContentKind.LIVE) {
            VodSeekProgressBar(
                positionMs = model.playerState.currentPositionMs,
                durationMs = model.playerState.durationMs,
                heatmapBuckets = model.vodHypeHeatmap,
                spoilerFree = model.spoilerFreeVodMode,
            )
        }
        PlayerHudButtonsRow(
            model = model,
            primaryControlFocus = primaryControlFocus,
            controller = controller,
            callbacks = callbacks,
            onToggleSubBar = { target ->
                model.onActiveSubBarChange(
                    if (model.activeSubBar == target) PlayerSubBar.NONE else target,
                )
            },
            onHideControls = onHideControls,
        )
    }
}
