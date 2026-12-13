package tv.streamhub.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text

private const val SPINNER_DURATION_MS = 900
private const val SHIMMER_DURATION_MS = 1_100
private const val SPINNER_SWEEP_DEGREES = 105f
private val SkeletonCardBg = Color(0xFF161B22)
private val SkeletonPlaceholderColor = Color(0xFF2B3442)

/**
 * Lightweight, low-RAM Canvas loading spinner tuned for 1.5-2 GB Android TV devices.
 */
@Composable
internal fun TvLoadingSpinner(
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    strokeWidth: Dp = 3.dp,
    color: Color = Color(0xFF4C9AFF),
    trackColor: Color = Color(0x33FFFFFF),
) {
    val transition = rememberInfiniteTransition(label = "tv_spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SPINNER_DURATION_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "tv_spinner_angle",
    )
    Canvas(modifier = modifier.size(size)) {
        val strokePx = strokeWidth.toPx()
        drawArc(
            color = trackColor,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            style = Stroke(width = strokePx),
        )
        drawArc(
            color = color,
            startAngle = angle,
            sweepAngle = SPINNER_SWEEP_DEGREES,
            useCenter = false,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}

@Composable
internal fun TvLoadingBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(Color(0xD90E1117), RoundedCornerShape(12.dp))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvLoadingSpinner(size = 20.dp, strokeWidth = 2.6.dp)
        Text(
            text = text,
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun TvStreamSkeletonCard(
    width: Dp = 300.dp,
    thumbnailHeight: Dp = 156.dp,
    pulseAlphaState: State<Float>,
) {
    Column(
        modifier = Modifier
            .width(width)
            .clip(RoundedCornerShape(12.dp))
            .background(SkeletonCardBg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(thumbnailHeight)
                .graphicsLayer { alpha = pulseAlphaState.value }
                .background(SkeletonPlaceholderColor),
        )
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.78f)
                    .height(14.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .graphicsLayer { alpha = pulseAlphaState.value }
                    .background(SkeletonPlaceholderColor),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.45f)
                    .height(11.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .graphicsLayer { alpha = pulseAlphaState.value }
                    .background(SkeletonPlaceholderColor),
            )
        }
    }
}

@Composable
internal fun rememberTvSkeletonPulseAlphaState(): State<Float> {
    val transition = rememberInfiniteTransition(label = "tv_skeleton_pulse")
    return transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = SHIMMER_DURATION_MS, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "tv_skeleton_alpha",
    )
}

@Composable
internal fun TvSkeletonCardRow(
    count: Int = 4,
    cardWidth: Dp = 300.dp,
    thumbnailHeight: Dp = 156.dp,
) {
    val pulseAlphaState = rememberTvSkeletonPulseAlphaState()
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        items(count, key = { "skel_$it" }, contentType = { "skeleton_card" }) {
            TvStreamSkeletonCard(
                width = cardWidth,
                thumbnailHeight = thumbnailHeight,
                pulseAlphaState = pulseAlphaState,
            )
        }
    }
}
