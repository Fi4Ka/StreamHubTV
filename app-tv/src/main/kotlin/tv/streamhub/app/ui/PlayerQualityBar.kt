package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import kotlin.math.roundToInt
import tv.streamhub.core.player.PlayerUiState
import tv.streamhub.core.player.VideoQualityOption

@Composable
internal fun QualityPickerBar(
    playerState: PlayerUiState,
    onSelectQuality: (String) -> Unit,
    onSelectSourceIndex: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val qualities = playerState.qualities.ifEmpty { listOf(VideoQualityOption.Auto) }
    val activeIdx = qualities.indexOfFirst { it.id == playerState.selectedQualityId }.coerceAtLeast(0)
    val initialFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()

    LaunchedEffect(activeIdx, qualities.size) {
        if (activeIdx in qualities.indices) {
            listState.scrollToItem(activeIdx)
        }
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
            text = "Качество видео (2K/4K • OK — применить, Назад — закрыть)",
            color = Color(0xFFB4C0CE),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
        )
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 16.dp),
        ) {
            items(qualities.size, key = { idx -> qualities[idx].id }) { index ->
                val option = qualities[index]
                val isSelected = option.id == playerState.selectedQualityId
                val chipModifier = if (index == activeIdx) Modifier.focusRequester(initialFocus) else Modifier
                val chipLabel = formatQualityChipLabel(option, isSelected)
                Button(
                    onClick = {
                        onSelectQuality(option.id)
                        onDismiss()
                    },
                    modifier = chipModifier,
                ) {
                    Text(text = chipLabel)
                }
            }
            item(key = "quality_close") {
                Button(onClick = onDismiss) {
                    Text(text = "Закрыть")
                }
            }
        }
        if (playerState.availableSources.size > 1) {
            SourceProtocolSwitcherRow(
                playerState = playerState,
                onSelectSourceIndex = { idx ->
                    onSelectSourceIndex(idx)
                    onDismiss()
                },
            )
        }
    }
}

@Composable
private fun SourceProtocolSwitcherRow(
    playerState: PlayerUiState,
    onSelectSourceIndex: (Int) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(end = 16.dp),
    ) {
        items(playerState.availableSources.size, key = { idx -> "src_$idx" }) { index ->
            val src = playerState.availableSources[index]
            val active = index == playerState.activeSourceIndex
            val prefix = if (active) "• " else ""
            val label = src.qualityLabel.ifBlank { src.protocol.name }
            Button(onClick = { onSelectSourceIndex(index) }) {
                Text(text = "${prefix}Поток: $label (${src.protocol.name})")
            }
        }
    }
}

internal fun formatQualityChipLabel(option: VideoQualityOption, isSelected: Boolean): String {
    val prefix = if (isSelected) "• " else ""
    val warnSuffix = if (option.exceedsCapabilities && "⚠" !in option.label) " ⚠" else ""
    return "$prefix${option.label}$warnSuffix"
}

internal fun formatHudQualityButtonLabel(playerState: PlayerUiState): String {
    val selected = playerState.qualities.firstOrNull { it.id == playerState.selectedQualityId }
        ?: VideoQualityOption.Auto
    if (selected.id != VideoQualityOption.AUTO_ID) {
        return "Качество: ${selected.label}"
    }
    val actual = formatActiveResolutionShort(
        resolution = playerState.stats.resolution,
        rawFps = playerState.stats.videoFrameRateRaw,
    )
    return if (actual != null) "Качество: Авто ($actual)" else "Качество: Авто"
}

internal fun formatActiveResolutionShort(resolution: String, rawFps: Float): String? {
    val height = resolution.substringAfter('x', "").toIntOrNull() ?: return null
    if (height <= 0) return null
    val fpsSuffix = if (rawFps >= 48f) "${rawFps.roundToInt()}" else ""
    return "${height}p$fpsSuffix"
}
