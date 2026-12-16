package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import tv.streamhub.core.domain.model.PlaybackContentKind

@Composable
internal fun VodSeekProgressBar(
    positionMs: Long,
    durationMs: Long,
    heatmapBuckets: List<Float> = emptyList(),
    spoilerFree: Boolean = false,
    scrubber: VodScrubber? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val displayPos = scrubber?.targetMs ?: positionMs
    val safeDur = durationMs.coerceAtLeast(1L)
    val fraction = if (spoilerFree) 0.5f else (displayPos.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    val focusMod = if (scrubber != null) {
        Modifier
            .onFocusChanged { focused = it.isFocused }
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> {
                        scrubber.step(-1)
                        true
                    }
                    Key.DirectionRight -> {
                        scrubber.step(1)
                        true
                    }
                    else -> false
                }
            }
            .focusable()
    } else {
        Modifier
    }
    Column(
        modifier = focusMod
            .then(
                if (focused) {
                    Modifier.border(2.dp, Color(0xFF53FC18), RoundedCornerShape(6.dp)).padding(6.dp)
                } else {
                    Modifier
                },
            ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!spoilerFree && heatmapBuckets.isNotEmpty()) {
            VodHypeHeatmapStrip(buckets = heatmapBuckets)
        }
        VodSeekTimestampsRow(displayPos = displayPos, durationMs = durationMs, spoilerFree = spoilerFree)
        VodSeekTrack(fraction = fraction, spoilerFree = spoilerFree, focused = focused)
    }
}

@Composable
private fun VodSeekTimestampsRow(
    displayPos: Long,
    durationMs: Long,
    spoilerFree: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = formatDurationClock(displayPos / 1_000L),
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = when {
                spoilerFree -> "🤫 Анти-спойлер (длина скрыта)"
                durationMs > 0L -> formatDurationClock(durationMs / 1_000L)
                else -> "—"
            },
            color = if (spoilerFree) Color(0xFFFFB74D) else Color(0xFFB4C0CE),
            fontSize = 13.sp,
        )
    }
}

@Composable
private fun VodSeekTrack(
    fraction: Float,
    spoilerFree: Boolean,
    focused: Boolean,
) {
    val barColor = when {
        focused -> Color(0xFF53FC18)
        spoilerFree -> Color(0xFFFFB74D)
        else -> Color(0xFF4C9AFF)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (focused) 10.dp else 6.dp)
            .background(Color(0x44FFFFFF), RoundedCornerShape(5.dp)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction)
                .fillMaxHeight()
                .background(barColor, RoundedCornerShape(5.dp)),
        )
    }
}

@Composable
internal fun PlayerChannelHeader(
    playback: ActivePlaybackState,
    spoilerFree: Boolean = false,
) {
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
        if (playback.hybridOriginalVideoChannel != null) {
            PlatformBadgeChip(
                text = "Видео: ${playback.channel.platform.shortBadge} (без рекламы) • " +
                    "Чат: ${playback.chatChannel.platform.shortBadge}",
                accentColor = Color(0xFF53FC18),
                textColor = Color.White,
            )
        }
        if (playback.categoryName.isNotBlank()) {
            Text(
                text = "• ${playback.categoryName}",
                color = Color(0xFFB4C0CE),
                fontSize = 15.sp,
            )
        }
        if (playback.contentKind == PlaybackContentKind.LIVE && playback.viewerCount > 0) {
            PlatformBadgeChip(
                text = "👁 ${formatViewerCount(playback.viewerCount)}",
                accentColor = Color(0xFFE53935),
                textColor = Color.White,
            )
        }
        val liveStartMs = playback.startedAtEpochMs
        if (playback.contentKind == PlaybackContentKind.LIVE && liveStartMs != null && liveStartMs > 0L) {
            LiveUptimeHudChip(startedAtEpochMs = liveStartMs)
        }
    }
    Text(
        text = SpoilerSanitizer.sanitizeTitle(playback.title, spoilerFree),
        color = Color(0xFFE6EDF3),
        fontSize = 16.sp,
        maxLines = 1,
    )
}

@Composable
private fun LiveUptimeHudChip(startedAtEpochMs: Long) {
    var nowMs by remember(startedAtEpochMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAtEpochMs) {
        while (true) {
            delay(UPTIME_TICK_MS)
            nowMs = System.currentTimeMillis()
        }
    }
    val clockText = formatLiveUptimeClock(startedAtEpochMs, nowMs) ?: return
    Box(
        modifier = Modifier
            .background(Color(0xAA1F2937), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = "⏱ $clockText",
            color = Color(0xFFE6EDF3),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
        )
    }
}

@Composable
@Suppress("LongParameterList")
internal fun BindHudAutoHide(
    controlsVisible: Boolean,
    isPlaying: Boolean,
    hasError: Boolean,
    activeSubBar: PlayerSubBar,
    autoHideSeconds: Int,
    lastInteractionNonce: Int,
    onAutoHideControls: () -> Unit,
) {
    val canAutoHideHud = controlsVisible && isPlaying && !hasError && autoHideSeconds > 0
    LaunchedEffect(canAutoHideHud, lastInteractionNonce, activeSubBar, autoHideSeconds) {
        if (canAutoHideHud && activeSubBar == PlayerSubBar.NONE) {
            delay(autoHideSeconds * 1_000L)
            onAutoHideControls()
        }
    }
}

private const val UPTIME_TICK_MS = 1_000L
