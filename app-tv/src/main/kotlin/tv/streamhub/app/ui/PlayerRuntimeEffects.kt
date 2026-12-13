package tv.streamhub.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import tv.streamhub.core.domain.model.PlaybackContentKind
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode
import tv.streamhub.core.player.PlayerUiState
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.core.player.VideoSurfaceResolver
import tv.streamhub.core.player.setReconnectAttempt

private val RevealControlsKeys = setOf(
    Key.DirectionCenter,
    Key.Enter,
    Key.DirectionDown,
)
internal val RECONNECT_BACKOFF_DELAYS_MS = longArrayOf(2_000L, 5_000L, 10_000L)
private const val VIDEO_FRAME_WATCHDOG_MS = 3_500L
private const val TUNNELING_DISABLE_SETTLE_MS = 50L

internal data class PlayerKeyHandlers(
    val onRevealControls: () -> Unit,
    val onOpenChannelDrawer: () -> Unit,
    val onTogglePlayPause: () -> Unit,
    val onToggleMultistreamAudio: () -> Unit,
    val onRewind30s: () -> Unit,
)

internal fun buildPlayerKeyHandlers(
    isVodOrClip: Boolean,
    controller: StreamPlayerController,
    multistream: MultistreamStateModel,
    onReveal: () -> Unit,
    onOpenDrawer: () -> Unit,
): PlayerKeyHandlers = PlayerKeyHandlers(
    onRevealControls = onReveal,
    onOpenChannelDrawer = onOpenDrawer,
    onTogglePlayPause = controller::togglePlayPause,
    onToggleMultistreamAudio = {
        when {
            isVodOrClip -> controller.seekByMs(-10_000L)
            multistream.secondaryPlayback != null -> multistream.onToggleAudioFocus()
        }
    },
    onRewind30s = {
        if (isVodOrClip) controller.seekByMs(10_000L) else controller.rewindLive30s()
    },
)

internal fun handlePlayerKeyEvent(
    controlsVisible: Boolean,
    keyEvent: KeyEvent,
    handlers: PlayerKeyHandlers,
    callbacks: PlayerScreenCallbacks,
): Boolean {
    if (keyEvent.type != KeyEventType.KeyDown) return false
    val globalHandled = handleGlobalMediaKey(keyEvent.key, handlers, callbacks)
    if (globalHandled || controlsVisible) return globalHandled
    return handleHiddenHudKey(keyEvent.key, handlers, callbacks)
}

private fun handleGlobalMediaKey(
    key: Key,
    handlers: PlayerKeyHandlers,
    callbacks: PlayerScreenCallbacks,
): Boolean = when (key) {
    Key.ChannelUp -> {
        callbacks.onZapChannel(1)
        true
    }
    Key.ChannelDown -> {
        callbacks.onZapChannel(-1)
        true
    }
    Key.MediaPlayPause -> {
        handlers.onTogglePlayPause()
        true
    }
    Key.MediaRewind -> {
        handlers.onRewind30s()
        true
    }
    Key.Info -> {
        callbacks.onToggleStatsForNerds()
        true
    }
    else -> false
}

private fun handleHiddenHudKey(
    key: Key,
    handlers: PlayerKeyHandlers,
    callbacks: PlayerScreenCallbacks,
): Boolean = when (key) {
    Key.DirectionUp -> {
        handlers.onOpenChannelDrawer()
        true
    }
    in RevealControlsKeys -> {
        handlers.onRevealControls()
        true
    }
    Key.DirectionRight -> {
        callbacks.onCycleChatDisplayMode()
        true
    }
    Key.DirectionLeft -> {
        handlers.onToggleMultistreamAudio()
        true
    }
    else -> false
}

@Composable
internal fun rememberEffectiveUseTextureView(
    controller: StreamPlayerController,
    playerState: PlayerUiState,
    mode: VideoRenderSurfaceMode,
    tunneledPlaybackEnabled: Boolean,
): Boolean {
    var autoFallbackToTextureView by remember { mutableStateOf(false) }
    val baseUseTextureView = remember(mode, tunneledPlaybackEnabled) {
        VideoSurfaceResolver.shouldUseTextureView(
            mode = mode,
            tunneledPlaybackEnabled = tunneledPlaybackEnabled,
        )
    }
    val useTextureView = baseUseTextureView || (mode == VideoRenderSurfaceMode.AUTO && autoFallbackToTextureView)
    val shouldWatch = mode == VideoRenderSurfaceMode.AUTO && !useTextureView && isAwaitingFirstVideoFrame(playerState)
    LaunchedEffect(shouldWatch, controller, tunneledPlaybackEnabled) {
        if (!shouldWatch) return@LaunchedEffect
        delay(VIDEO_FRAME_WATCHDOG_MS)
        if (isAwaitingFirstVideoFrame(controller.uiState.value)) {
            if (tunneledPlaybackEnabled) {
                controller.setTunneledPlaybackEnabled(false)
                delay(TUNNELING_DISABLE_SETTLE_MS)
            }
            autoFallbackToTextureView = true
        }
    }
    return useTextureView
}

private fun isAwaitingFirstVideoFrame(state: PlayerUiState): Boolean =
    state.isPlaying &&
        !state.isBuffering &&
        state.playbackState == Player.STATE_READY &&
        !state.isAudioOnly &&
        !state.hasRenderedFirstFrame

@Composable
internal fun BindSmartAutoReconnect(
    controller: StreamPlayerController,
    playback: ActivePlaybackState,
    playerState: PlayerUiState,
    onReconnectingChange: (Boolean) -> Unit,
    onRetryFetchSources: () -> Unit,
) {
    var attemptCount by remember(playback.channel.compositeKey, playback.vodInfo?.compositeKey) {
        mutableIntStateOf(0)
    }
    LaunchedEffect(playerState.playbackState, playerState.hasRenderedFirstFrame) {
        if (playerState.playbackState == Player.STATE_READY || playerState.hasRenderedFirstFrame) {
            attemptCount = 0
            onReconnectingChange(false)
            if (playerState.reconnectAttempt != 0) {
                controller.setReconnectAttempt(0)
            }
        }
    }
    LaunchedEffect(playerState.errorMessage, playback.errorMessage, playback.sources) {
        val err = playerState.errorMessage
        val canRetry = err != null &&
            playback.errorMessage == null &&
            playback.sources.isNotEmpty() &&
            attemptCount < RECONNECT_BACKOFF_DELAYS_MS.size
        if (!canRetry) {
            onReconnectingChange(false)
            return@LaunchedEffect
        }
        val nextAttempt = attemptCount + 1
        attemptCount = nextAttempt
        onReconnectingChange(true)
        controller.setReconnectAttempt(nextAttempt)
        delay(RECONNECT_BACKOFF_DELAYS_MS[nextAttempt - 1])
        val tokenExpired = "401" in err!! || "403" in err || "410" in err
        if (tokenExpired || nextAttempt >= 2) {
            onRetryFetchSources()
        } else {
            val isLive = playback.contentKind == PlaybackContentKind.LIVE
            val resumePos = if (isLive) 0L else playerState.currentPositionMs.coerceAtLeast(playback.startPositionMs)
            controller.play(playback.sources, startPositionMs = resumePos, isLive = isLive)
        }
    }
}
