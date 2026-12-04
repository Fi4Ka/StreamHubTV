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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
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
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient
import tv.streamhub.core.chatui.ChatOverlayPanel
import tv.streamhub.core.chatui.ChatPanelOptions
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.player.AutoFrameRateApplier
import tv.streamhub.core.player.PlayerUiState
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.feature.companion.CompanionPlayerAction

private enum class PlayerSubBar {
    NONE,
    QUICK_REACTIONS,
    SECONDARY_PICKER,
}

private data class PlayerControlsModel(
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
    val sleepTimerRemainingSec: Int,
    val quickReactionEmoteCodes: List<String>,
    val toastMessage: String?,
    val secondaryPlayback: ActivePlaybackState?,
    val primaryAudioFocused: Boolean,
    val multistreamCandidates: List<StreamInfo>,
    val httpClient: OkHttpClient?,
    val activeSubBar: PlayerSubBar,
    val onActiveSubBarChange: (PlayerSubBar) -> Unit,
    val onToggleAudioFocus: () -> Unit,
    val onCycleSleepTimer: () -> Unit,
)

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
    val multistreamCandidates: List<StreamInfo> = emptyList(),
)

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
    val movableVideoSurface = remember(controller) {
        movableContentOf<Boolean> { keepOn ->
            PlayerVideoSurface(controller = controller, keepScreenOn = keepOn)
        }
    }
    val playerState by controller.uiState.collectAsStateWithLifecycle()
    val emoteRevision by chat.emoteRegistry.revision.collectAsStateWithLifecycle()
    val quickEmoteCodes = remember(emoteRevision) {
        chat.emoteRegistry.listAvailableEmotes(limit = 10).map { it.code }
    }
    val toastMessage = hooks.toastMessageFlow?.collectAsStateWithLifecycle()?.value
    val secondaryPlayback = hooks.secondaryPlaybackFlow?.collectAsStateWithLifecycle()?.value
    val afrApplier = remember(context) { context.findActivity()?.window?.let(::AutoFrameRateApplier) }
    var appliedDisplayHz by remember { mutableStateOf<Float?>(null) }
    var sleepDeadlineEpochMs by remember { mutableStateOf<Long?>(null) }
    var sleepRemainingSec by remember { mutableIntStateOf(0) }
    var primaryAudioFocused by remember { mutableStateOf(true) }
    var controlsVisible by remember { mutableStateOf(true) }
    var activeSubBar by remember { mutableStateOf(PlayerSubBar.NONE) }
    var lastInteractionNonce by remember { mutableIntStateOf(0) }
    val primaryControlFocus = remember { FocusRequester() }
    val hasError = (playback.errorMessage ?: playerState.errorMessage) != null
    val controlsModel = PlayerControlsModel(
        playback, playerState, isFavorite, settings.showStatsForNerds,
        settings.chatDisplayMode, settings.autoFrameRateEnabled, appliedDisplayHz,
        settings.bufferProfile, controlsVisible, settings.audioBoostDb,
        settings.showClockOverlay, sleepRemainingSec, quickEmoteCodes, toastMessage,
        secondaryPlayback, primaryAudioFocused, hooks.multistreamCandidates, hooks.httpClient,
        activeSubBar, { activeSubBar = it }, { primaryAudioFocused = !primaryAudioFocused },
    ) {
        sleepDeadlineEpochMs = cycleSleepDeadlineEpochMs(sleepDeadlineEpochMs)
        sleepRemainingSec = computeSleepRemainingSeconds(sleepDeadlineEpochMs)
    }

    BindMultistreamAudioAndFocus(
        controller, secondaryPlayback, primaryAudioFocused, controlsVisible, primaryControlFocus,
    )
    BindAutoFrameRate(afrApplier, settings.autoFrameRateEnabled, playerState.stats.videoFrameRateRaw) {
        appliedDisplayHz = it
    }
    BindPlayerHardwareAndSleep(
        controller, settings, hasError, hooks, sleepDeadlineEpochMs,
        { sleepRemainingSec = it }, callbacks,
    )
    BindPlayerLifecycle(
        controller, controlsModel, controlsVisible, lastInteractionNonce, primaryControlFocus,
    ) { activeSubBar = PlayerSubBar.NONE; controlsVisible = false }

    BackHandler {
        if (activeSubBar != PlayerSubBar.NONE) {
            activeSubBar = PlayerSubBar.NONE
            runCatching { primaryControlFocus.requestFocus() }
        } else if (controlsVisible && !hasError) {
            controlsVisible = false
        } else {
            callbacks.onClose()
        }
    }

    val rootModifier = modifier
        .fillMaxSize()
        .background(Color.Black)
        .focusable()
        .onPreviewKeyEvent { keyEvent ->
            if (keyEvent.type == KeyEventType.KeyDown) lastInteractionNonce++
            handlePlayerKeyEvent(
                controlsVisible, keyEvent, { controlsVisible = true }, controller::togglePlayPause,
                { if (secondaryPlayback != null) primaryAudioFocused = !primaryAudioFocused },
                callbacks,
            )
        }

    PlayerScreenLayout(
        controller, movableVideoSurface, chat, controlsModel, primaryControlFocus, callbacks,
        { activeSubBar = PlayerSubBar.NONE; controlsVisible = false }, rootModifier,
    )
}

@Composable
private fun BindMultistreamAudioAndFocus(
    controller: StreamPlayerController,
    secondaryPlayback: ActivePlaybackState?,
    primaryAudioFocused: Boolean,
    controlsVisible: Boolean,
    primaryControlFocus: FocusRequester,
) {
    var hadSecondary by remember { mutableStateOf(false) }
    LaunchedEffect(controller, secondaryPlayback, primaryAudioFocused) {
        controller.setVolume(if (secondaryPlayback == null || primaryAudioFocused) 1f else 0f)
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
    videoSurface: @Composable (Boolean) -> Unit,
    chat: PlayerChatModel,
    controlsModel: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = chat.settings
    if (settings.chatDisplayMode == ChatDisplayMode.SIDEBAR) {
        Row(modifier = modifier) {
            PlayerVideoContainer(
                controller = controller,
                videoSurface = videoSurface,
                controlsModel = controlsModel,
                primaryControlFocus = primaryControlFocus,
                callbacks = callbacks,
                onHideControls = onHideControls,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
            LiveChatPanelHost(
                chat = chat,
                displayMode = ChatDisplayMode.SIDEBAR,
                modifier = Modifier
                    .width(380.dp)
                    .fillMaxHeight(),
            )
        }
    } else {
        Box(modifier = modifier) {
            PlayerVideoContainer(
                controller = controller,
                videoSurface = videoSurface,
                controlsModel = controlsModel,
                primaryControlFocus = primaryControlFocus,
                callbacks = callbacks,
                onHideControls = onHideControls,
                modifier = Modifier.fillMaxSize(),
            )
            if (settings.chatDisplayMode == ChatDisplayMode.OVERLAY) {
                LiveChatPanelHost(
                    chat = chat,
                    displayMode = ChatDisplayMode.OVERLAY,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 24.dp)
                        .width(380.dp)
                        .fillMaxHeight(0.75f),
                )
            }
        }
    }
}

@Composable
private fun LiveChatPanelHost(
    chat: PlayerChatModel,
    displayMode: ChatDisplayMode,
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
    settings: tv.streamhub.core.domain.model.AppSettings,
    hasError: Boolean,
    hooks: PlayerRuntimeHooks,
    sleepDeadlineEpochMs: Long?,
    onSleepTick: (Int) -> Unit,
    callbacks: PlayerScreenCallbacks,
) {
    LaunchedEffect(controller, settings.tunneledPlaybackEnabled) {
        controller.setTunneledPlaybackEnabled(settings.tunneledPlaybackEnabled)
    }
    LaunchedEffect(controller, settings.audioBoostDb) {
        controller.setAudioBoostDb(settings.audioBoostDb)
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
            if (action == CompanionPlayerAction.PLAY_PAUSE) controller.togglePlayPause()
        }
    }
    LaunchedEffect(sleepDeadlineEpochMs) {
        if (sleepDeadlineEpochMs == null) {
            onSleepTick(0)
            return@LaunchedEffect
        }
        while (true) {
            val left = computeSleepRemainingSeconds(sleepDeadlineEpochMs)
            onSleepTick(left)
            if (left <= 0) break
            delay(1_000L)
        }
        controller.pause()
        callbacks.onClose()
    }
}

@Composable
private fun PlayerVideoContainer(
    controller: StreamPlayerController,
    videoSurface: @Composable (Boolean) -> Unit,
    controlsModel: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val secondary = controlsModel.secondaryPlayback
    val keepScreenOn = controlsModel.playerState.isPlaying
    Box(modifier = modifier) {
        if (secondary != null) {
            Row(modifier = Modifier.fillMaxSize()) {
                val primaryBorder = if (controlsModel.primaryAudioFocused) Color(0xFF53FC18) else Color(0x44FFFFFF)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .border(2.dp, primaryBorder),
                ) {
                    videoSurface(keepScreenOn)
                }
                SecondaryPlayerPane(
                    secondary = secondary,
                    isAudioFocused = !controlsModel.primaryAudioFocused,
                    httpClient = controlsModel.httpClient,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        } else {
            videoSurface(keepScreenOn)
        }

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

        if (controlsModel.showClockOverlay || controlsModel.sleepTimerRemainingSec > 0) {
            PlayerTopRightBadges(
                showClock = controlsModel.showClockOverlay,
                sleepRemainingSec = controlsModel.sleepTimerRemainingSec,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(24.dp),
            )
        }

        controlsModel.toastMessage?.let { toast ->
            PlayerStatusBadge(
                text = toast,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp),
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
private fun BindPlayerLifecycle(
    controller: StreamPlayerController,
    controlsModel: PlayerControlsModel,
    controlsVisible: Boolean,
    lastInteractionNonce: Int,
    primaryControlFocus: FocusRequester,
    onAutoHideControls: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val playback = controlsModel.playback
    val isPlaying = controlsModel.playerState.isPlaying
    val hasError = (playback.errorMessage ?: controlsModel.playerState.errorMessage) != null
    val showStatsForNerds = controlsModel.showStatsForNerds

    var pausedByLifecycle by remember(controller) { mutableStateOf(false) }

    LaunchedEffect(controller, playback.sources) {
        if (playback.sources.isNotEmpty()) {
            controller.play(playback.sources)
        }
    }

    LaunchedEffect(controller, showStatsForNerds) {
        if (!showStatsForNerds) return@LaunchedEffect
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

    LaunchedEffect(controlsVisible) {
        if (controlsVisible) {
            runCatching { primaryControlFocus.requestFocus() }
        }
    }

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
    autoFrameRateEnabled: Boolean,
    videoFrameRateRaw: Float,
    onAppliedHzChange: (Float?) -> Unit,
) {
    LaunchedEffect(afrApplier, autoFrameRateEnabled, videoFrameRateRaw) {
        if (afrApplier == null) {
            onAppliedHzChange(null)
            return@LaunchedEffect
        }
        if (autoFrameRateEnabled && videoFrameRateRaw > 1f) {
            onAppliedHzChange(afrApplier.applyForVideoFps(videoFrameRateRaw))
        } else if (!autoFrameRateEnabled) {
            afrApplier.restore()
            onAppliedHzChange(null)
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
) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                player = controller.exoPlayer
                useController = false
                this.keepScreenOn = keepScreenOn
            }
        },
        update = { view ->
            if (view.player != controller.exoPlayer) {
                view.player = controller.exoPlayer
            }
            if (view.keepScreenOn != keepScreenOn) {
                view.keepScreenOn = keepScreenOn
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

@Composable
private fun PlayerHudButtonsRow(
    model: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onToggleQuickReactions: () -> Unit,
    onToggleSecondaryPicker: () -> Unit,
    onHideControls: () -> Unit,
) {
    val playerState = model.playerState
    val activeQualityLabel = playerState.qualities
        .firstOrNull { it.id == playerState.selectedQualityId }
        ?.label ?: "Авто"

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item {
            Button(
                onClick = controller::togglePlayPause,
                modifier = Modifier.focusRequester(primaryControlFocus),
            ) { Text(text = if (playerState.isPlaying) "Пауза" else "Смотреть") }
        }
        item {
            Button(
                onClick = {
                    val options = playerState.qualities
                    if (options.isNotEmpty()) {
                        val idx = options.indexOfFirst { it.id == playerState.selectedQualityId }
                        controller.selectQuality(options[(idx + 1) % options.size].id)
                    }
                },
            ) { Text(text = "Качество: $activeQualityLabel") }
        }
        item {
            Button(onClick = callbacks.onToggleFavorite) {
                Text(text = if (model.isFavorite) "★ В избранном" else "☆ В избранное")
            }
        }
        item {
            Button(onClick = callbacks.onCycleChatDisplayMode) {
                val chatModeLabel = when (model.chatDisplayMode) {
                    ChatDisplayMode.OVERLAY -> "Оверлей"
                    ChatDisplayMode.SIDEBAR -> "Сбоку"
                    ChatDisplayMode.HIDDEN -> "Скрыт"
                }
                Text(text = "Чат: $chatModeLabel")
            }
        }
        item { Button(onClick = onToggleQuickReactions) { Text(text = "Реакция") } }
        if (model.secondaryPlayback == null) {
            item { Button(onClick = onToggleSecondaryPicker) { Text(text = "2 окна") } }
        } else {
            item {
                Button(onClick = model.onToggleAudioFocus) {
                    Text(text = if (model.primaryAudioFocused) "Звук: Левый" else "Звук: Правый")
                }
            }
            item { Button(onClick = callbacks.onCloseSecondaryStream) { Text(text = "Закрыть 2-е") } }
        }
        item {
            Button(onClick = callbacks.onCycleAudioBoost) {
                val boostLabel = if (model.audioBoostDb > 0) "+${model.audioBoostDb} дБ" else "0 дБ"
                Text(text = "Звук: $boostLabel")
            }
        }
        item {
            Button(onClick = model.onCycleSleepTimer) {
                val sleepLabel = if (model.sleepTimerRemainingSec > 0) {
                    formatSleepCountdown(model.sleepTimerRemainingSec)
                } else {
                    "Выкл"
                }
                Text(text = "Сон: $sleepLabel")
            }
        }
        item {
            Button(onClick = callbacks.onToggleStatsForNerds) {
                Text(text = if (model.showStatsForNerds) "Stats: ВКЛ" else "Stats: ВЫКЛ")
            }
        }
        item { Button(onClick = onHideControls) { Text(text = "Скрыть HUD") } }
        item { Button(onClick = callbacks.onClose) { Text(text = "Выйти") } }
    }
}

@Composable
private fun PlayerChannelHeader(playback: ActivePlaybackState) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PlatformBadgeChip(
            text = playback.channel.platform.shortBadge,
            accentColor = Color(playback.channel.platform.accentColorHex),
        )
        Text(
            text = playback.channel.displayName,
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        if (playback.categoryName.isNotBlank()) {
            Text(
                text = "• ${playback.categoryName}",
                color = Color(0xFFB4C0CE),
                fontSize = 15.sp,
            )
        }
    }
    Text(
        text = playback.title,
        color = Color(0xFFE6EDF3),
        fontSize = 16.sp,
        maxLines = 1,
    )
}
