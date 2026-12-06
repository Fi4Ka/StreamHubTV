package tv.streamhub.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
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
import tv.streamhub.core.chatui.ChatOverlayPanel
import tv.streamhub.core.chatui.ChatPanelOptions
import tv.streamhub.core.domain.model.AdBreakBehavior
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.PlaybackContentKind
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.player.AutoFrameRateApplier
import tv.streamhub.core.player.MultistreamLayoutMode
import tv.streamhub.core.player.PlayerUiState
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.core.player.VideoResizeMode
import tv.streamhub.feature.companion.CompanionPlayerAction

internal enum class PlayerSubBar {
    NONE,
    QUICK_REACTIONS,
    SECONDARY_PICKER,
}

internal data class MultistreamStateModel(
    val secondaryPlayback: ActivePlaybackState?,
    val layoutMode: MultistreamLayoutMode,
    val primaryAudioFocused: Boolean,
    val unifiedCrossChatEnabled: Boolean,
    val syncStepNonce: Int,
    val pendingSyncDeltaMs: Long,
    val onCycleLayoutMode: () -> Unit,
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
    val httpClient: OkHttpClient?,
    val activeSubBar: PlayerSubBar,
    val resizeMode: VideoResizeMode,
    val adBreakBehavior: AdBreakBehavior = AdBreakBehavior.DIM_10_PERCENT,
    val onActiveSubBarChange: (PlayerSubBar) -> Unit,
    val onCycleResizeMode: () -> Unit,
    val onCycleSleepTimer: () -> Unit,
) {
    val secondaryPlayback: ActivePlaybackState?
        get() = multistream.secondaryPlayback
    val primaryAudioFocused: Boolean
        get() = multistream.primaryAudioFocused
}

private val RevealControlsKeys = setOf(
    Key.DirectionCenter,
    Key.Enter,
    Key.DirectionUp,
    Key.DirectionDown,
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
    val multistreamCandidates: List<StreamInfo> = emptyList(),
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
    val multistream = rememberMultistreamUiState(controller, hooks, playerState.programDateTimeMs)
    val afrApplier = remember(context) { context.findActivity()?.window?.let(::AutoFrameRateApplier) }
    var appliedDisplayHz by remember { mutableStateOf<Float?>(null) }
    var sleepDeadlineEpochMs by remember { mutableStateOf<Long?>(null) }
    var controlsVisible by remember { mutableStateOf(true) }
    var activeSubBar by remember { mutableStateOf(PlayerSubBar.NONE) }
    var resizeMode by remember { mutableStateOf(VideoResizeMode.FIT) }
    var lastInteractionNonce by remember { mutableIntStateOf(0) }
    val primaryControlFocus = remember { FocusRequester() }
    val rootFocusRequester = remember { FocusRequester() }
    val hasError = (playback.errorMessage ?: playerState.errorMessage) != null
    val controlsModel = PlayerControlsModel(
        playback, playerState, isFavorite, settings.showStatsForNerds,
        settings.chatDisplayMode, settings.autoFrameRateEnabled, appliedDisplayHz,
        settings.bufferProfile, controlsVisible, settings.audioBoostDb,
        settings.showClockOverlay, sleepDeadlineEpochMs, quickEmoteCodes, toastMessage,
        activeRaidAlert, interactiveEventPill, hasPreviousChannel, multistream,
        hooks.multistreamCandidates, hooks.httpClient, activeSubBar, resizeMode,
        settings.adBreakBehavior, { activeSubBar = it },
        { resizeMode = VideoResizeMode.entries[(resizeMode.ordinal + 1) % VideoResizeMode.entries.size] },
    ) { sleepDeadlineEpochMs = cycleSleepDeadlineEpochMs(sleepDeadlineEpochMs) }
    val effectiveTunneling = settings.tunneledPlaybackEnabled &&
        multistream.secondaryPlayback == null && settings.audioBoostDb == 0
    BindMultistreamAudioAndFocus(
        controller, multistream.secondaryPlayback, multistream.primaryAudioFocused,
        playerState.isAdBreakActive, settings.adBreakBehavior, controlsVisible, primaryControlFocus,
    )
    BindAutoFrameRate(
        afrApplier, playback.channel.compositeKey, settings.autoFrameRateEnabled,
        playerState.stats.videoFrameRateRaw,
    ) { appliedDisplayHz = it }
    BindPlayerHardwareAndSleep(
        controller, controlsModel, effectiveTunneling, hooks, sleepDeadlineEpochMs, callbacks,
    )
    BindPlayerLifecycle(
        controller, controlsModel, controlsVisible, lastInteractionNonce,
        primaryControlFocus, rootFocusRequester,
    ) { activeSubBar = PlayerSubBar.NONE; controlsVisible = false }
    BindPlayerBackHandler(
        activeSubBar, controlsVisible, hasError, primaryControlFocus,
        { activeSubBar = PlayerSubBar.NONE }, { controlsVisible = false }, callbacks.onClose,
    )
    val isVodOrClip = playback.contentKind != PlaybackContentKind.LIVE
    val onLeftAction = {
        when {
            isVodOrClip -> controller.seekByMs(-10_000L)
            multistream.secondaryPlayback != null -> multistream.onToggleAudioFocus()
        }
    }
    val onRewindAction = { if (isVodOrClip) controller.seekByMs(10_000L) else controller.rewindLive30s() }
    val rootModifier = modifier.fillMaxSize().background(Color.Black)
        .focusRequester(rootFocusRequester).focusable()
        .onPreviewKeyEvent { keyEvent ->
            if (keyEvent.type == KeyEventType.KeyDown) lastInteractionNonce++
            handlePlayerKeyEvent(
                controlsVisible, keyEvent, { controlsVisible = true }, controller::togglePlayPause,
                { onLeftAction() }, { onRewindAction() }, callbacks,
            )
        }
    PlayerScreenLayout(
        controller, chat, controlsModel, primaryControlFocus, callbacks,
        { activeSubBar = PlayerSubBar.NONE; controlsVisible = false }, rootModifier,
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
    secondaryPlayback: ActivePlaybackState?,
    primaryAudioFocused: Boolean,
    isAdBreakActive: Boolean,
    adBreakBehavior: AdBreakBehavior,
    controlsVisible: Boolean,
    primaryControlFocus: FocusRequester,
) {
    var hadSecondary by remember { mutableStateOf(false) }
    LaunchedEffect(controller, secondaryPlayback, primaryAudioFocused, isAdBreakActive, adBreakBehavior) {
        val baseVol = if (secondaryPlayback == null || primaryAudioFocused) 1f else 0f
        val effectiveVol = if (isAdBreakActive && baseVol > 0f) {
            when {
                secondaryPlayback != null && adBreakBehavior != AdBreakBehavior.OFF -> 0f
                adBreakBehavior == AdBreakBehavior.MUTE -> 0f
                adBreakBehavior == AdBreakBehavior.DIM_10_PERCENT -> 0.10f
                else -> baseVol
            }
        } else {
            baseVol
        }
        controller.setVolume(effectiveVol)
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
    val displayMode = chat.settings.chatDisplayMode
    val showPlatformTag = controlsModel.secondaryPlayback != null &&
        controlsModel.multistream.unifiedCrossChatEnabled
    Row(modifier = modifier) {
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
                LiveChatPanelHost(
                    chat = chat,
                    displayMode = ChatDisplayMode.OVERLAY,
                    showPlatformTag = showPlatformTag,
                    modifier = Modifier
                        .align(if (isPipActive) Alignment.BottomEnd else Alignment.CenterEnd)
                        .padding(end = 24.dp, bottom = if (isPipActive) 24.dp else 0.dp)
                        .width(380.dp)
                        .fillMaxHeight(if (isPipActive) 0.52f else 0.75f),
                )
            }
        }
        if (displayMode == ChatDisplayMode.SIDEBAR) {
            LiveChatPanelHost(
                chat = chat,
                displayMode = ChatDisplayMode.SIDEBAR,
                showPlatformTag = showPlatformTag,
                modifier = Modifier
                    .width(380.dp)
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
    ChatOverlayPanel(
        messages = messages,
        emoteRegistry = chat.emoteRegistry,
        emoteMode = settings.emotePerformanceMode,
        displayMode = displayMode,
        options = ChatPanelOptions(
            opacity = settings.chatOverlayOpacity,
            fontScale = settings.chatFontScale,
            hideBots = settings.hideChatBots,
            hideCommands = settings.hideChatCommands,
            highlightNickname = chat.highlightNickname,
            showPlatformTag = showPlatformTag,
        ),
        imageLoader = chat.imageLoader,
        modifier = modifier,
    )
}

private fun handlePlayerKeyEvent(
    controlsVisible: Boolean,
    keyEvent: androidx.compose.ui.input.key.KeyEvent,
    onRevealControls: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onToggleMultistreamAudio: () -> Unit,
    onRewind30s: () -> Unit,
    callbacks: PlayerScreenCallbacks,
): Boolean {
    if (keyEvent.type != KeyEventType.KeyDown) return false
    val globalHandled = when (keyEvent.key) {
        Key.ChannelUp -> {
            callbacks.onZapChannel(1)
            true
        }
        Key.ChannelDown -> {
            callbacks.onZapChannel(-1)
            true
        }
        Key.MediaPlayPause -> {
            onTogglePlayPause()
            true
        }
        Key.MediaRewind -> {
            onRewind30s()
            true
        }
        Key.Info -> {
            callbacks.onToggleStatsForNerds()
            true
        }
        else -> false
    }
    if (globalHandled || controlsVisible) return globalHandled
    return when (keyEvent.key) {
        in RevealControlsKeys -> {
            onRevealControls()
            true
        }
        Key.DirectionRight -> {
            callbacks.onCycleChatDisplayMode()
            true
        }
        Key.DirectionLeft -> {
            onToggleMultistreamAudio()
            true
        }
        else -> false
    }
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

        if (controlsModel.showStatsForNerds) {
            StatsForNerdsOverlay(
                stats = controlsModel.playerState.stats,
                bufferProfile = controlsModel.bufferProfile,
                sourceLabel = controlsModel.playerState.activeSourceLabel,
                autoFrameRateEnabled = controlsModel.autoFrameRateEnabled,
                appliedDisplayHz = controlsModel.appliedDisplayHz,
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

        PlayerTopCenterBanner(
            controlsModel = controlsModel,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 24.dp),
        )

        controlsModel.interactiveEventPill?.let { pillText ->
            InteractiveEventPill(
                text = pillText,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 74.dp),
            )
        }

        PlayerCenterStatusOverlay(
            playback = controlsModel.playback,
            playerState = controlsModel.playerState,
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
private fun PlayerTopCenterBanner(
    controlsModel: PlayerControlsModel,
    modifier: Modifier = Modifier,
) {
    val raid = controlsModel.activeRaidAlert
    when {
        raid != null -> RaidRadarBanner(raid = raid, modifier = modifier)
        controlsModel.playerState.isAdBreakActive -> {
            val remSec = controlsModel.playerState.adBreakRemainingSec
            val timerSuffix = if (remSec > 0) " (~${remSec}с)" else ""
            val adText = when {
                controlsModel.secondaryPlayback != null && controlsModel.adBreakBehavior != AdBreakBehavior.OFF ->
                    "🔇 Рекламная пауза$timerSuffix • звук на 2-м окне"
                controlsModel.adBreakBehavior == AdBreakBehavior.MUTE ->
                    "🔇 Рекламная пауза$timerSuffix • звук выключен"
                controlsModel.adBreakBehavior == AdBreakBehavior.DIM_10_PERCENT ->
                    "🔉 Рекламная пауза$timerSuffix • громкость 10% • эфир продолжится сам"
                else -> "📺 Рекламная пауза Twitch$timerSuffix • эфир продолжится автоматически"
            }
            PlayerStatusBadge(text = adText, modifier = modifier)
        }
        controlsModel.toastMessage != null -> PlayerStatusBadge(text = controlsModel.toastMessage, modifier = modifier)
    }
}

@Composable
private fun PlayerVideoRow(
    controller: StreamPlayerController,
    controlsModel: PlayerControlsModel,
) {
    val ms = controlsModel.multistream
    val secondary = ms.secondaryPlayback
    val keepScreenOn = controlsModel.playerState.isPlaying
    if (secondary != null && ms.layoutMode != MultistreamLayoutMode.SPLIT_50_50) {
        val isAudioMix = ms.layoutMode == MultistreamLayoutMode.AUDIO_MIX
        Box(modifier = Modifier.fillMaxSize()) {
            PlayerVideoSurface(
                controller = controller,
                keepScreenOn = keepScreenOn,
                resizeMode = controlsModel.resizeMode,
            )
            val secondaryHasAudio = isAudioMix || !ms.primaryAudioFocused ||
                (controlsModel.playerState.isAdBreakActive && controlsModel.adBreakBehavior != AdBreakBehavior.OFF)
            SecondaryPlayerPane(
                secondary = secondary,
                isAudioFocused = secondaryHasAudio,
                httpClient = controlsModel.httpClient,
                maxVideoHeightPx = 480,
                audioOnly = isAudioMix,
                syncDeltaStepNonce = ms.syncStepNonce,
                pendingSyncDeltaMs = ms.pendingSyncDeltaMs,
                onProgramDateTimeUpdate = ms.onSecondaryPdtChanged,
                modifier = if (isAudioMix) {
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 20.dp, end = 20.dp)
                } else {
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 20.dp, end = 20.dp)
                        .width(336.dp)
                        .height(189.dp)
                },
            )
        }
        return
    }
    Row(modifier = Modifier.fillMaxSize()) {
        val primaryBorder = when {
            secondary == null -> Color.Transparent
            ms.primaryAudioFocused -> Color(0xFF53FC18)
            else -> Color(0x44FFFFFF)
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .then(if (secondary != null) Modifier.border(2.dp, primaryBorder) else Modifier),
        ) {
            PlayerVideoSurface(
                controller = controller,
                keepScreenOn = keepScreenOn,
                resizeMode = controlsModel.resizeMode,
            )
        }
        if (secondary != null) {
            val secondaryHasAudio = !ms.primaryAudioFocused ||
                (controlsModel.playerState.isAdBreakActive && controlsModel.adBreakBehavior != AdBreakBehavior.OFF)
            SecondaryPlayerPane(
                secondary = secondary,
                isAudioFocused = secondaryHasAudio,
                httpClient = controlsModel.httpClient,
                syncDeltaStepNonce = ms.syncStepNonce,
                pendingSyncDeltaMs = ms.pendingSyncDeltaMs,
                onProgramDateTimeUpdate = ms.onSecondaryPdtChanged,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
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
    val needPeriodicStats = showStatsForNerds || controlsModel.playerState.isAdBreakActive
    LaunchedEffect(controller, needPeriodicStats) {
        if (!needPeriodicStats) return@LaunchedEffect
        while (true) {
            controller.refreshStats()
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
) {
    val media3ResizeMode = when (resizeMode) {
        VideoResizeMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        VideoResizeMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        VideoResizeMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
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
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun PlayerCenterStatusOverlay(
    playback: ActivePlaybackState,
    playerState: PlayerUiState,
    callbacks: PlayerScreenCallbacks,
    modifier: Modifier = Modifier,
) {
    val combinedError = playback.errorMessage ?: playerState.errorMessage
    when {
        playback.isLoading -> PlayerStatusBadge(text = "Загрузка потока...", modifier = modifier)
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
        playerState.isBuffering -> PlayerStatusBadge(text = "Буферизация...", modifier = modifier)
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
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0xE60B0F17)),
                ),
            )
            .padding(horizontal = 36.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (model.activeSubBar == PlayerSubBar.QUICK_REACTIONS) {
            QuickReactionBar(
                emoteCodes = model.quickReactionEmoteCodes,
                onSendReaction = { reaction ->
                    callbacks.onSendQuickReaction(reaction)
                    model.onActiveSubBarChange(PlayerSubBar.NONE)
                    runCatching { primaryControlFocus.requestFocus() }
                },
                onDismiss = {
                    model.onActiveSubBarChange(PlayerSubBar.NONE)
                    runCatching { primaryControlFocus.requestFocus() }
                },
            )
        }
        if (model.activeSubBar == PlayerSubBar.SECONDARY_PICKER) {
            SecondaryStreamPickerBar(
                candidates = model.multistreamCandidates,
                primaryCompositeKey = model.playback.channel.compositeKey,
                onPick = { stream ->
                    callbacks.onOpenSecondaryStream(stream)
                    model.onActiveSubBarChange(PlayerSubBar.NONE)
                    runCatching { primaryControlFocus.requestFocus() }
                },
                onDismiss = {
                    model.onActiveSubBarChange(PlayerSubBar.NONE)
                    runCatching { primaryControlFocus.requestFocus() }
                },
            )
        }
        PlayerChannelHeader(playback = model.playback)
        if (model.playback.contentKind != PlaybackContentKind.LIVE) {
            VodSeekProgressBar(
                positionMs = model.playerState.currentPositionMs,
                durationMs = model.playerState.durationMs,
            )
        }
        PlayerHudButtonsRow(
            model = model,
            primaryControlFocus = primaryControlFocus,
            controller = controller,
            callbacks = callbacks,
            onToggleQuickReactions = {
                model.onActiveSubBarChange(
                    if (model.activeSubBar == PlayerSubBar.QUICK_REACTIONS) {
                        PlayerSubBar.NONE
                    } else {
                        PlayerSubBar.QUICK_REACTIONS
                    },
                )
            },
            onToggleSecondaryPicker = {
                model.onActiveSubBarChange(
                    if (model.activeSubBar == PlayerSubBar.SECONDARY_PICKER) {
                        PlayerSubBar.NONE
                    } else {
                        PlayerSubBar.SECONDARY_PICKER
                    },
                )
            },
            onHideControls = onHideControls,
        )
    }
}
