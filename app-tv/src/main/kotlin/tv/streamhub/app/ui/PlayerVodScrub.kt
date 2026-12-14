package tv.streamhub.app.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.streamhub.core.player.StreamPlayerController

private val SCRUB_STEPS_MS = longArrayOf(10_000L, 30_000L, 120_000L, 300_000L)
private const val SCRUB_STREAK_WINDOW_MS = 1_200L
private const val SCRUB_SEEK_DEBOUNCE_MS = 350L
private const val SCRUB_LABEL_LINGER_MS = 900L

/** Step size for the n-th consecutive scrub press: 10s -> 30s -> 2m -> 5m. */
internal fun scrubStepMs(streak: Int): Long = SCRUB_STEPS_MS[streak.coerceIn(0, SCRUB_STEPS_MS.lastIndex)]

/**
 * Accelerated VOD scrubbing for D-Pad / media keys. Consecutive presses in the same direction within
 * [SCRUB_STREAK_WINDOW_MS] escalate the step; the real seek is deferred (debounced) until presses stop.
 */
@Stable
internal class VodScrubber(
    private val controller: StreamPlayerController,
    private val scope: CoroutineScope,
) {
    var targetMs by mutableStateOf<Long?>(null)
        private set
    var lastStepMs by mutableStateOf(0L)
        private set
    private var streak = 0
    private var lastDirection = 0
    private var lastPressUptimeMs = 0L
    private var job: Job? = null

    fun step(direction: Int) {
        val now = SystemClock.uptimeMillis()
        val consecutive = direction == lastDirection && now - lastPressUptimeMs <= SCRUB_STREAK_WINDOW_MS
        streak = if (consecutive) streak + 1 else 0
        lastDirection = direction
        lastPressUptimeMs = now
        val stepMs = scrubStepMs(streak)
        val state = controller.uiState.value
        val duration = state.durationMs
        val base = targetMs ?: state.currentPositionMs
        val raw = (base + direction * stepMs).coerceAtLeast(0L)
        val target = if (duration > 0L) raw.coerceAtMost(duration) else raw
        targetMs = target
        lastStepMs = direction * stepMs
        job?.cancel()
        job = scope.launch {
            delay(SCRUB_SEEK_DEBOUNCE_MS)
            controller.seekByMs(target - controller.exoPlayer.currentPosition)
            delay(SCRUB_LABEL_LINGER_MS)
            targetMs = null
            streak = 0
        }
    }
}

@Composable
internal fun rememberVodScrubber(controller: StreamPlayerController): VodScrubber {
    val scope = rememberCoroutineScope()
    return remember(controller) { VodScrubber(controller, scope) }
}

internal fun formatScrubStep(stepMs: Long): String {
    val sign = if (stepMs < 0) "−" else "+"
    val abs = kotlin.math.abs(stepMs) / 1_000L
    return if (abs >= 60L) "$sign${abs / 60L}м" else "$sign${abs}с"
}

@Composable
internal fun VodScrubTargetBadge(
    scrubber: VodScrubber,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    val target = scrubber.targetMs ?: return
    val total = if (durationMs > 0L) " / ${formatDurationClock(durationMs / 1_000L)}" else ""
    PlayerStatusBadge(
        text = "⏩ ${formatDurationClock(target / 1_000L)}$total (${formatScrubStep(scrubber.lastStepMs)})",
        modifier = modifier.padding(bottom = 140.dp),
    )
}
