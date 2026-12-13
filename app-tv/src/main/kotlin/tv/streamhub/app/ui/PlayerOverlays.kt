package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.player.PlayerStatsSnapshot

private val SLEEP_TIMER_PRESETS_MIN = listOf(0, 15, 30, 60, 90)
private val DEFAULT_QUICK_REACTIONS = listOf("GG", "F", "🔥", "+", "Привет!", "Хаха")
private const val SECONDS_PER_MINUTE = 60
private const val CLOCK_REFRESH_MS = 15_000L
private const val OLED_SHIFT_INTERVAL_MS = 120_000L
private val OLED_SHIFT_STEPS = listOf(
    IntOffset(0, 0),
    IntOffset(4, 0),
    IntOffset(4, 4),
    IntOffset(0, 4),
)

@Composable
internal fun rememberOledPixelShiftState(): State<IntOffset> {
    val shiftState = remember { mutableStateOf(OLED_SHIFT_STEPS[0]) }
    LaunchedEffect(Unit) {
        var step = 0
        while (true) {
            delay(OLED_SHIFT_INTERVAL_MS)
            step = (step + 1) % OLED_SHIFT_STEPS.size
            shiftState.value = OLED_SHIFT_STEPS[step]
        }
    }
    return shiftState
}

@Composable
internal fun rememberSleepRemainingSeconds(deadlineEpochMs: Long?): Int {
    var remainingSec by remember(deadlineEpochMs) {
        mutableIntStateOf(computeSleepRemainingSeconds(deadlineEpochMs))
    }
    LaunchedEffect(deadlineEpochMs) {
        if (deadlineEpochMs == null) {
            remainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val left = computeSleepRemainingSeconds(deadlineEpochMs)
            remainingSec = left
            if (left <= 0) break
            delay(1_000L)
        }
    }
    return remainingSec
}

@Composable
internal fun QuickReactionBar(
    emoteCodes: List<String>,
    onSendReaction: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val chips = remember(emoteCodes) {
        (DEFAULT_QUICK_REACTIONS + emoteCodes.take(8)).distinct()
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
            text = "Быстрая отправка в чат с пульта (OK)",
            color = Color(0xFFB4C0CE),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(chips.size) { index ->
                val label = chips[index]
                val btnModifier = if (index == 0) Modifier.focusRequester(initialFocus) else Modifier
                Button(onClick = { onSendReaction(label) }, modifier = btnModifier) {
                    Text(text = label)
                }
            }
            item {
                val dismissModifier = if (chips.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                Button(onClick = onDismiss, modifier = dismissModifier) {
                    Text(text = "Скрыть")
                }
            }
        }
    }
}

internal fun nextSleepTimerSeconds(currentRemainingSec: Int): Int {
    val currentMinutes = if (currentRemainingSec <= 0) {
        0
    } else {
        (currentRemainingSec + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE
    }
    val nextMinutes = SLEEP_TIMER_PRESETS_MIN.firstOrNull { it > currentMinutes } ?: 0
    return nextMinutes * SECONDS_PER_MINUTE
}

internal fun computeSleepRemainingSeconds(
    deadlineEpochMs: Long?,
    nowEpochMs: Long = System.currentTimeMillis(),
): Int {
    val deadline = deadlineEpochMs ?: return 0
    val remainingMs = (deadline - nowEpochMs).coerceAtLeast(0L)
    return ((remainingMs + 999L) / 1_000L).toInt()
}

internal fun cycleSleepDeadlineEpochMs(
    currentDeadlineEpochMs: Long?,
    nowEpochMs: Long = System.currentTimeMillis(),
): Long? {
    val currentRemaining = computeSleepRemainingSeconds(currentDeadlineEpochMs, nowEpochMs)
    val nextSec = nextSleepTimerSeconds(currentRemaining)
    return if (nextSec <= 0) null else nowEpochMs + nextSec * 1_000L
}

internal fun formatSleepCountdown(remainingSec: Int): String {
    val clamped = remainingSec.coerceAtLeast(0)
    val mins = clamped / SECONDS_PER_MINUTE
    val secs = clamped % SECONDS_PER_MINUTE
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

@Composable
internal fun StatsForNerdsOverlay(
    stats: PlayerStatsSnapshot,
    bufferProfile: PlayerBufferProfile,
    sourceLabel: String,
    autoFrameRateEnabled: Boolean,
    appliedDisplayHz: Float?,
    authStatusNote: String? = null,
    modifier: Modifier = Modifier,
) {
    val afrText = when {
        !autoFrameRateEnabled -> "OFF"
        appliedDisplayHz != null -> "${String.format(Locale.US, "%.2f", appliedDisplayHz)} Hz (AFR)"
        else -> "AUTO"
    }
    val oledShiftState = rememberOledPixelShiftState()
    Column(
        modifier = modifier
            .graphicsLayer {
                val shift = oledShiftState.value
                translationX = shift.x.toFloat()
                translationY = shift.y.toFloat()
            }
            .width(320.dp)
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
        val latencyLabel = stats.liveLatencyMs?.let {
            String.format(Locale.US, "%.1f s", it / 1_000f)
        } ?: "—"
        StatLine("Latency", latencyLabel)
        if (!authStatusNote.isNullOrBlank()) {
            StatLine("Auth", authStatusNote.take(36))
        }
    }
}

@Composable
internal fun PlayerTopRightBadges(
    showClock: Boolean,
    sleepDeadlineEpochMs: Long?,
    modifier: Modifier = Modifier,
) {
    var clockText by remember { mutableStateOf("") }
    LaunchedEffect(showClock) {
        if (!showClock) return@LaunchedEffect
        val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            clockText = formatter.format(Date())
            delay(CLOCK_REFRESH_MS)
        }
    }

    val sleepRemainingSec = rememberSleepRemainingSeconds(sleepDeadlineEpochMs)
    val oledShiftState = rememberOledPixelShiftState()
    Row(
        modifier = modifier.graphicsLayer {
            val shift = oledShiftState.value
            translationX = shift.x.toFloat()
            translationY = shift.y.toFloat()
        },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (sleepRemainingSec > 0) {
            PlayerStatusBadge(text = "Сон ${formatSleepCountdown(sleepRemainingSec)}")
        }
        if (showClock && clockText.isNotEmpty()) {
            PlayerStatusBadge(text = clockText)
        }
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
internal fun RaidRadarBanner(
    raid: RaidAlertInfo,
    modifier: Modifier = Modifier,
) {
    val viewersText = if (raid.viewerCount > 0) " (${raid.viewerCount} зр.)" else ""
    Box(
        modifier = modifier
            .background(Color(0xE6301B5A), RoundedCornerShape(10.dp))
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Text(
            text = "🚀 Рейд → ${raid.targetDisplayName}$viewersText • Откройте HUD → «Перейти в рейд»",
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
internal fun InteractiveEventPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(Color(0xD9162844), RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = "📌 $text",
            color = Color(0xFFE6EDF3),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
        )
    }
}

@Composable
internal fun PlayerStatusBadge(text: String, modifier: Modifier = Modifier) {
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
internal fun PlayerErrorOverlay(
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
