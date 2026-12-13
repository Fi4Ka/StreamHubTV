package tv.streamhub.app.ui

import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import okhttp3.OkHttpClient
import tv.streamhub.app.R
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.player.StreamPlayerController

private const val SECONDARY_MAX_VIDEO_HEIGHT_PX = 720
private const val SECONDARY_MAX_VIDEO_FPS = 30

@OptIn(UnstableApi::class)
@Composable
internal fun SecondaryPlayerPane(
    secondary: ActivePlaybackState,
    isAudioFocused: Boolean,
    httpClient: OkHttpClient?,
    modifier: Modifier = Modifier,
    maxVideoHeightPx: Int = SECONDARY_MAX_VIDEO_HEIGHT_PX,
    audioOnly: Boolean = false,
    headerAlignEnd: Boolean = false,
    syncDeltaStepNonce: Int = 0,
    pendingSyncDeltaMs: Long = 0L,
    onProgramDateTimeUpdate: (Long?) -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val controller = remember(httpClient) {
        StreamPlayerController(
            context = context,
            bufferProfile = PlayerBufferProfile.LOW_RAM_1_5GB,
            okHttpClient = httpClient,
            handleAudioFocus = false,
            enableMediaSession = false,
            detectAdBreaks = false,
        )
    }
    val playerState by controller.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(controller, maxVideoHeightPx, audioOnly) {
        controller.setMaxVideoCap(
            maxHeightPx = maxVideoHeightPx,
            maxFps = SECONDARY_MAX_VIDEO_FPS,
        )
        controller.setAudioOnly(audioOnly)
    }
    LaunchedEffect(controller, secondary.sources) {
        if (secondary.sources.isNotEmpty()) {
            controller.play(secondary.sources)
        }
    }
    LaunchedEffect(controller, isAudioFocused) {
        controller.setVolume(if (isAudioFocused) 1f else 0f)
    }
    LaunchedEffect(controller, syncDeltaStepNonce) {
        if (syncDeltaStepNonce > 0 && pendingSyncDeltaMs != 0L) {
            controller.adjustLiveOffsetMs(pendingSyncDeltaMs)
        }
    }
    LaunchedEffect(playerState.programDateTimeMs) {
        onProgramDateTimeUpdate(playerState.programDateTimeMs)
    }
    BindSecondaryPlayerLifecycle(controller = controller)

    if (audioOnly) {
        AudioMixStatusBadge(
            secondary = secondary,
            isBuffering = playerState.isBuffering,
            playerError = playerState.errorMessage,
            modifier = modifier,
        )
        return
    }

    val borderColor = if (isAudioFocused) Color(0xFF53FC18) else Color(0x44FFFFFF)
    Box(
        modifier = modifier
            .background(Color.Black)
            .border(width = 2.dp, color = borderColor),
    ) {
        SecondaryPlayerSurface(controller = controller, keepScreenOn = playerState.isPlaying)
        SecondaryPaneHeader(
            secondary = secondary,
            isAudioFocused = isAudioFocused,
            modifier = Modifier
                .align(if (headerAlignEnd) Alignment.TopEnd else Alignment.TopStart)
                .padding(12.dp),
        )
        SecondaryPaneStatusOverlay(
            secondary = secondary,
            playerError = playerState.errorMessage,
            isBuffering = playerState.isBuffering,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

@Composable
private fun AudioMixStatusBadge(
    secondary: ActivePlaybackState,
    isBuffering: Boolean,
    playerError: String?,
    modifier: Modifier = Modifier,
) {
    val statusText = when {
        secondary.isLoading || isBuffering -> "⏳ Подключение аудио..."
        secondary.errorMessage != null || playerError != null -> "⚠ Ошибка аудио"
        else -> "🎧 Аудио-микс: ${secondary.channel.displayName} (${secondary.channel.platform.shortBadge})"
    }
    Box(
        modifier = modifier
            .background(Color(0xD9101620), RoundedCornerShape(10.dp))
            .border(1.5.dp, Color(0xFF53FC18), RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = statusText,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BindSecondaryPlayerLifecycle(controller: StreamPlayerController) {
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

@OptIn(UnstableApi::class)
@Composable
private fun SecondaryPlayerSurface(
    controller: StreamPlayerController,
    keepScreenOn: Boolean,
) {
    AndroidView(
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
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
        onRelease = { view ->
            view.player = null
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun SecondaryPaneStatusOverlay(
    secondary: ActivePlaybackState,
    playerError: String?,
    isBuffering: Boolean,
    modifier: Modifier = Modifier,
) {
    val combinedErr = secondary.errorMessage ?: playerError
    when {
        secondary.isLoading -> TvLoadingBadge(text = "Загрузка 2-го окна...", modifier = modifier)
        combinedErr != null -> PlayerStatusBadge(text = combinedErr, modifier = modifier)
        isBuffering -> TvLoadingBadge(text = "Буферизация...", modifier = modifier)
    }
}

@Composable
private fun SecondaryPaneHeader(
    secondary: ActivePlaybackState,
    isAudioFocused: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(Color(0xCC0D1117), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformBadgeChip(
            text = secondary.channel.platform.shortBadge,
            accentColor = Color(secondary.channel.platform.accentColorHex),
        )
        Text(
            text = secondary.channel.displayName,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isAudioFocused) {
            PlatformBadgeChip(text = "ЗВУК", accentColor = Color(0xFF53FC18))
        }
    }
}

@Composable
internal fun SecondaryStreamPickerBar(
    candidates: List<StreamInfo>,
    primaryCompositeKey: String,
    onPick: (StreamInfo) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = remember(candidates, primaryCompositeKey) {
        candidates.filter { it.channel.compositeKey != primaryCompositeKey }.take(12)
    }
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { initialFocus.requestFocus() }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xE6161B22), RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Мультистрим • выберите 2-й канал (VK / Twitch / Kick)",
            color = Color(0xFFB4C0CE),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(options.size, key = { idx -> options[idx].channel.compositeKey }) { index ->
                val stream = options[index]
                val btnModifier = if (index == 0) Modifier.focusRequester(initialFocus) else Modifier
                Button(onClick = { onPick(stream) }, modifier = btnModifier) {
                    Text(text = "[${stream.channel.platform.shortBadge}] ${stream.channel.displayName}")
                }
            }
            item {
                val dismissModifier = if (options.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                Button(onClick = onDismiss, modifier = dismissModifier) {
                    Text(text = "Отмена")
                }
            }
        }
    }
}
