package tv.streamhub.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontFamily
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
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.util.Locale
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import tv.streamhub.core.chatui.ChatOverlayPanel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.player.AutoFrameRateApplier
import tv.streamhub.core.player.PlayerStatsSnapshot
import tv.streamhub.core.player.PlayerUiState
import tv.streamhub.core.player.StreamPlayerController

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
)

private val RevealControlsKeys = setOf(
    Key.DirectionCenter,
    Key.Enter,
    Key.DirectionUp,
    Key.DirectionDown,
)

private const val HUD_AUTO_HIDE_MS = 5_000L

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    playback: ActivePlaybackState,
    chat: PlayerChatModel,
    isFavorite: Boolean,
    callbacks: PlayerScreenCallbacks,
    modifier: Modifier = Modifier,
    httpClient: OkHttpClient? = null,
) {
    val context = LocalContext.current
    val settings = chat.settings
    val controller = remember(settings.bufferProfile, httpClient) {
        StreamPlayerController(context, settings.bufferProfile, httpClient)
    }
    val movableVideoSurface = remember(controller) {
        movableContentOf { PlayerVideoSurface(controller = controller) }
    }
    val playerState by controller.uiState.collectAsStateWithLifecycle()
    val activityWindow = remember(context) { context.findActivity()?.window }
    val afrApplier = remember(activityWindow) { activityWindow?.let(::AutoFrameRateApplier) }
    var appliedDisplayHz by remember { mutableStateOf<Float?>(null) }

    var controlsVisible by remember { mutableStateOf(true) }
    var lastInteractionNonce by remember { mutableIntStateOf(0) }
    val primaryControlFocus = remember { FocusRequester() }
    val controlsModel = PlayerControlsModel(
        playback = playback,
        playerState = playerState,
        isFavorite = isFavorite,
        showStatsForNerds = settings.showStatsForNerds,
        chatDisplayMode = settings.chatDisplayMode,
        autoFrameRateEnabled = settings.autoFrameRateEnabled,
        appliedDisplayHz = appliedDisplayHz,
        bufferProfile = settings.bufferProfile,
        controlsVisible = controlsVisible,
    )

    BindAutoFrameRate(
        afrApplier = afrApplier,
        autoFrameRateEnabled = settings.autoFrameRateEnabled,
        videoFrameRateRaw = playerState.stats.videoFrameRateRaw,
        onAppliedHzChange = { appliedDisplayHz = it },
    )

    BindPlayerLifecycle(
        controller = controller,
        controlsModel = controlsModel,
        controlsVisible = controlsVisible,
        lastInteractionNonce = lastInteractionNonce,
        primaryControlFocus = primaryControlFocus,
        onAutoHideControls = { controlsVisible = false },
    )

    BackHandler {
        if (controlsVisible && playerState.isPlaying) {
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
            if (keyEvent.type == KeyEventType.KeyDown) {
                lastInteractionNonce++
            }
            handleHiddenHudKey(
                controlsVisible = controlsVisible,
                keyEvent = keyEvent,
                onRevealControls = { controlsVisible = true },
                onCycleChatDisplayMode = callbacks.onCycleChatDisplayMode,
            )
        }

    PlayerScreenLayout(
        controller = controller,
        videoSurface = movableVideoSurface,
        chat = chat,
        controlsModel = controlsModel,
        primaryControlFocus = primaryControlFocus,
        callbacks = callbacks,
        onHideControls = { controlsVisible = false },
        modifier = rootModifier,
    )
}

@Composable
private fun PlayerScreenLayout(
    controller: StreamPlayerController,
    videoSurface: @Composable () -> Unit,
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
        opacity = settings.chatOverlayOpacity,
        fontScale = settings.chatFontScale,
        imageLoader = chat.imageLoader,
        modifier = modifier,
    )
}

private fun handleHiddenHudKey(
    controlsVisible: Boolean,
    keyEvent: androidx.compose.ui.input.key.KeyEvent,
    onRevealControls: () -> Unit,
    onCycleChatDisplayMode: () -> Unit,
): Boolean {
    if (controlsVisible || keyEvent.type != KeyEventType.KeyDown) return false
    return when {
        keyEvent.key in RevealControlsKeys -> {
            onRevealControls()
            true
        }

        keyEvent.key == Key.DirectionRight -> {
            onCycleChatDisplayMode()
            true
        }

        else -> false
    }
}

@Composable
private fun PlayerVideoContainer(
    controller: StreamPlayerController,
    videoSurface: @Composable () -> Unit,
    controlsModel: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        videoSurface()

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

    LaunchedEffect(playback.sources) {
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

    LaunchedEffect(controlsVisible, isPlaying, hasError, lastInteractionNonce) {
        if (controlsVisible && isPlaying && !hasError) {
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
            if (event == Lifecycle.Event.ON_STOP) {
                controller.pause()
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
private fun PlayerVideoSurface(controller: StreamPlayerController) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                player = controller.exoPlayer
                useController = false
                keepScreenOn = true
            }
        },
        update = { view ->
            if (view.player != controller.exoPlayer) {
                view.player = controller.exoPlayer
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
    val playback = model.playback
    val playerState = model.playerState
    val isFavorite = model.isFavorite
    val showStatsForNerds = model.showStatsForNerds
    val activeQualityLabel = playerState.qualities
        .firstOrNull { it.id == playerState.selectedQualityId }
        ?.label ?: "Авто"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Color(0xE60B0F17)),
                ),
            )
            .padding(horizontal = 36.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PlayerChannelHeader(playback = playback)

        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = controller::togglePlayPause,
                modifier = Modifier.focusRequester(primaryControlFocus),
            ) {
                Text(text = if (playerState.isPlaying) "Пауза" else "Смотреть")
            }
            Button(
                onClick = {
                    val options = playerState.qualities
                    if (options.isNotEmpty()) {
                        val idx = options.indexOfFirst { it.id == playerState.selectedQualityId }
                        controller.selectQuality(options[(idx + 1) % options.size].id)
                    }
                },
            ) {
                Text(text = "Качество: $activeQualityLabel")
            }
            Button(onClick = callbacks.onToggleFavorite) {
                Text(text = if (isFavorite) "★ В избранном" else "☆ В избранное")
            }
            Button(onClick = callbacks.onCycleChatDisplayMode) {
                val chatModeLabel = when (model.chatDisplayMode) {
                    ChatDisplayMode.OVERLAY -> "Оверлей"
                    ChatDisplayMode.SIDEBAR -> "Сбоку"
                    ChatDisplayMode.HIDDEN -> "Скрыт"
                }
                Text(text = "Чат: $chatModeLabel")
            }
            Button(onClick = callbacks.onToggleStatsForNerds) {
                Text(text = if (showStatsForNerds) "Stats: ВКЛ" else "Stats: ВЫКЛ")
            }
            Button(onClick = onHideControls) {
                Text(text = "Скрыть HUD")
            }
            Button(onClick = callbacks.onClose) {
                Text(text = "Выйти")
            }
        }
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

@Composable
private fun StatsForNerdsOverlay(
    stats: PlayerStatsSnapshot,
    bufferProfile: PlayerBufferProfile,
    sourceLabel: String,
    autoFrameRateEnabled: Boolean,
    appliedDisplayHz: Float?,
    modifier: Modifier = Modifier,
) {
    val afrText = when {
        !autoFrameRateEnabled -> "OFF"
        appliedDisplayHz != null -> "${String.format(Locale.US, "%.2f", appliedDisplayHz)} Hz (AFR)"
        else -> "AUTO"
    }
    Column(
        modifier = modifier
            .width(300.dp)
            .background(Color(0xCC0D1117), RoundedCornerShape(10.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "STATS FOR NERDS",
            color = Color(0xFF53FC18),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
        )
        StatLine("State", stats.playbackStateLabel)
        StatLine("Source", sourceLabel.ifBlank { "—" })
        StatLine("Video", "${stats.resolution} @ ${stats.fps}")
        StatLine("AFR", afrText)
        StatLine("Bitrate", if (stats.videoBitrateKbps > 0) "${stats.videoBitrateKbps} kbps" else "—")
        StatLine("Codecs", "${stats.videoCodec} / ${stats.audioCodec}")
        StatLine("Dropped", "${stats.droppedFrames} frames")
        StatLine("Buffer", "${stats.bufferedMs} ms (${bufferProfile.name})")
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = Color(0xFF8B949E),
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
        )
        Text(
            text = value,
            color = Color(0xFFF0F6FC),
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlayerStatusBadge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(Color(0xCC0D1117), RoundedCornerShape(10.dp))
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun PlayerErrorOverlay(
    message: String,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val retryFocus = remember { FocusRequester() }
    LaunchedEffect(message) {
        runCatching { retryFocus.requestFocus() }
    }

    Column(
        modifier = modifier
            .background(Color(0xE6161B22), RoundedCornerShape(14.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Не удалось запустить трансляцию",
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = message,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = onRetry,
                modifier = Modifier.focusRequester(retryFocus),
            ) {
                Text(text = "Повторить")
            }
            Button(onClick = onClose) {
                Text(text = "Назад")
            }
        }
    }
}
