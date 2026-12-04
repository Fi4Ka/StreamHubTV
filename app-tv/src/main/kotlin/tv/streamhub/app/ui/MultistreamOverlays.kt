package tv.streamhub.app.ui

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import okhttp3.OkHttpClient
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.player.StreamPlayerController

private const val SECONDARY_MAX_VIDEO_HEIGHT_PX = 720

@OptIn(UnstableApi::class)
@Composable
internal fun SecondaryPlayerPane(
    secondary: ActivePlaybackState,
    isAudioFocused: Boolean,
    httpClient: OkHttpClient?,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val controller = remember(httpClient) {
        StreamPlayerController(
            context = context,
            bufferProfile = PlayerBufferProfile.LOW_RAM_1_5GB,
            okHttpClient = httpClient,
        ).apply {
            setMaxVideoHeight(SECONDARY_MAX_VIDEO_HEIGHT_PX)
        }
    }
    val playerState by controller.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(secondary.sources) {
        if (secondary.sources.isNotEmpty()) {
            controller.play(secondary.sources)
        }
    }

    LaunchedEffect(controller, isAudioFocused) {
        controller.setVolume(if (isAudioFocused) 1f else 0f)
    }

    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    val borderColor = if (isAudioFocused) Color(0xFF53FC18) else Color(0x44FFFFFF)
    Box(
        modifier = modifier
            .background(Color.Black)
            .border(width = 2.dp, color = borderColor),
    ) {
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

        SecondaryPaneHeader(
            secondary = secondary,
            isAudioFocused = isAudioFocused,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp),
        )

        val combinedErr = secondary.errorMessage ?: playerState.errorMessage
        when {
            secondary.isLoading -> PlayerStatusBadge(
                text = "Загрузка 2-го окна...",
                modifier = Modifier.align(Alignment.Center),
            )
            combinedErr != null -> PlayerStatusBadge(
                text = combinedErr,
                modifier = Modifier.align(Alignment.Center),
            )
            playerState.isBuffering -> PlayerStatusBadge(
                text = "Буферизация...",
                modifier = Modifier.align(Alignment.Center),
            )
        }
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
            items(options, key = { it.channel.compositeKey }) { stream ->
                Button(onClick = { onPick(stream) }) {
                    Text(text = "[${stream.channel.platform.shortBadge}] ${stream.channel.displayName}")
                }
            }
            item {
                Button(onClick = onDismiss) {
                    Text(text = "Отмена")
                }
            }
        }
    }
}
