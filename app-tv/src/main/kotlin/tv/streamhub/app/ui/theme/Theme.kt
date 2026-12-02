package tv.streamhub.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

private val StreamHubDarkColors = darkColorScheme(
    primary = Color(0xFF4C9AFF),
    onPrimary = Color(0xFF09131F),
    secondary = Color(0xFF9146FF),
    onSecondary = Color.White,
    tertiary = Color(0xFF53FC18),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFF0F6FC),
    surface = Color(0xFF161B22),
    onSurface = Color(0xFFF0F6FC),
    surfaceVariant = Color(0xFF21262D),
    onSurfaceVariant = Color(0xFF9BA7B4),
)

@Composable
fun StreamHubTvTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StreamHubDarkColors,
        content = content,
    )
}
