package tv.streamhub.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import tv.streamhub.feature.companion.QrCodeMatrix

/**
 * Renders a crisp black-on-white QR code with a white quiet zone for reliable TV-to-phone scanning.
 */
@Composable
fun QrCodeView(
    matrix: QrCodeMatrix,
    modifier: Modifier = Modifier,
    sizeDp: androidx.compose.ui.unit.Dp = 152.dp,
) {
    Box(
        modifier = modifier
            .size(sizeDp)
            .background(Color.White, RoundedCornerShape(10.dp))
            .padding(10.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val count = matrix.size
            if (count <= 0) return@Canvas
            val cellSize = size.minDimension / count.toFloat()
            val drawSize = Size(width = cellSize + 0.5f, height = cellSize + 0.5f)
            for (y in 0 until count) {
                for (x in 0 until count) {
                    if (matrix.isDark(x, y)) {
                        drawRect(
                            color = Color.Black,
                            topLeft = Offset(x = x * cellSize, y = y * cellSize),
                            size = drawSize,
                        )
                    }
                }
            }
        }
    }
}
