package tv.streamhub.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import tv.streamhub.core.player.AutoFrameRateApplier
import kotlin.math.abs

private val AFR_FPS_BUCKETS = intArrayOf(24, 25, 30, 50, 60)
private const val AFR_DEBOUNCE_MS = 1_500L

/** Rounds a raw video fps to the nearest standard bucket (24/25/30/50/60); 0 when unknown. */
internal fun afrFpsBucket(fps: Float): Int {
    if (fps <= 1f) return 0
    return AFR_FPS_BUCKETS.minBy { abs(it - fps) }
}

/** Applies display refresh rate per (stream, fps bucket) so 30<->60 fps or quality changes re-switch Hz. */
@Composable
internal fun BindAutoFrameRate(
    afrApplier: AutoFrameRateApplier?,
    streamKey: String,
    autoFrameRateEnabled: Boolean,
    videoFrameRateRaw: Float,
    onAppliedHzChange: (Float?) -> Unit,
) {
    var lockedKey by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val bucket = afrFpsBucket(videoFrameRateRaw)

    LaunchedEffect(afrApplier, streamKey, autoFrameRateEnabled) {
        val locked = lockedKey
        if (afrApplier == null || !autoFrameRateEnabled) {
            afrApplier?.restore()
            lockedKey = null
            onAppliedHzChange(null)
        } else if (locked != null && locked.first != streamKey) {
            afrApplier.restore()
            lockedKey = null
            onAppliedHzChange(null)
        }
    }

    LaunchedEffect(afrApplier, streamKey, autoFrameRateEnabled, bucket) {
        if (afrApplier == null || !autoFrameRateEnabled) return@LaunchedEffect
        if (bucket == 0) {
            lockedKey = null
            return@LaunchedEffect
        }
        val key = streamKey to bucket
        if (lockedKey == key) return@LaunchedEffect
        delay(AFR_DEBOUNCE_MS)
        lockedKey = key
        onAppliedHzChange(afrApplier.applyForVideoFps(videoFrameRateRaw))
    }

    DisposableEffect(afrApplier) {
        onDispose {
            afrApplier?.restore()
            onAppliedHzChange(null)
        }
    }
}
