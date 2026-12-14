package tv.streamhub.app.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import okhttp3.OkHttpClient
import tv.streamhub.app.R
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.core.player.VideoSurfaceResolver

private val HypeBorderColor = Color(0xFFFF6A00)
private val ActiveBorderColor = Color(0xFF53FC18)
private val IdleBorderColor = Color(0x33FFFFFF)
private val CellBackgroundColor = Color(0xFF10131A)
private val OverlayScrimColor = Color(0xB8000000)
private const val HYPE_PULSE_MS = 650

/**
 * KF-4 'Турнирный Квадратор 2×2 Lite'.
 *
 * Stateless 2x2 grid where ONLY [activeSlotIndex] binds a hardware decoder via [playerController]
 * (rendered through [VideoSurfaceResolver]), while the other 3 cells refresh 320x180 RGB_565
 * preview frames every 12 seconds.
 *
 * Controls:
 * - D-Pad arrows (←/↑/→/↓): move focus between cells ([onActiveSlotChange]) so the single player follows focus
 * - OK / Enter on active cell: [onOpenFullscreen] (or [onReplaceSlot] if the cell is empty)
 * - Long OK or Menu / Bookmark / Info key: [onReplaceSlot]
 * - Back: [onClose] (caller releases player)
 */
@OptIn(UnstableApi::class)
@Composable
fun MosaicQuadScreen(
    slots: List<StreamInfo?>,
    activeSlotIndex: Int,
    playerController: StreamPlayerController,
    hypeSlots: Set<Int> = emptySet(),
    onActiveSlotChange: (Int) -> Unit = {},
    onReplaceSlot: (Int) -> Unit = {},
    onOpenFullscreen: (StreamInfo) -> Unit = {},
    onClose: () -> Unit = {},
    modifier: Modifier = Modifier,
    httpClient: OkHttpClient? = null,
    surfaceMode: VideoRenderSurfaceMode = VideoRenderSurfaceMode.AUTO,
) {
    val normalizedSlots = remember(slots) { normalizeMosaicSlots(slots) }
    val clampedActive = activeSlotIndex.coerceIn(0, MOSAIC_SLOT_COUNT - 1)
    val effectiveHttpClient = httpClient
    val loader = remember(effectiveHttpClient) { MosaicPreviewLoader(effectiveHttpClient) }
    val useTextureView = remember(surfaceMode) {
        VideoSurfaceResolver.shouldUseTextureView(mode = surfaceMode, tunneledPlaybackEnabled = false)
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    BackHandler(onBack = onClose)

    val keyHandler = rememberMosaicKeyHandler(
        activeIndex = clampedActive,
        onMove = { next -> if (next != clampedActive) onActiveSlotChange(next) },
        onConfirm = {
            val activeStream = normalizedSlots[clampedActive]
            if (activeStream != null) onOpenFullscreen(activeStream) else onReplaceSlot(clampedActive)
        },
        onReplace = { onReplaceSlot(clampedActive) },
    )

    val cellShape = RoundedCornerShape(8.dp)
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(8.dp)
            .focusRequester(focusRequester)
            .onPreviewKeyEvent(keyHandler)
            .focusable(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (row in 0 until MOSAIC_COLUMNS) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (col in 0 until MOSAIC_COLUMNS) {
                    val cellIndex = row * MOSAIC_COLUMNS + col
                    MosaicQuadCell(
                        stream = normalizedSlots[cellIndex],
                        slotNumber = cellIndex + 1,
                        isActive = cellIndex == clampedActive,
                        isHype = cellIndex in hypeSlots,
                        playerController = playerController,
                        useTextureView = useTextureView,
                        loader = loader,
                        modifier = Modifier.weight(1f).fillMaxSize().clip(cellShape),
                    )
                }
            }
        }
    }
}

@Composable
private fun rememberMosaicKeyHandler(
    activeIndex: Int,
    onMove: (Int) -> Unit,
    onConfirm: () -> Unit,
    onReplace: () -> Unit,
): (KeyEvent) -> Boolean {
    val currentActive by rememberUpdatedState(activeIndex)
    val currentMove by rememberUpdatedState(onMove)
    val currentConfirm by rememberUpdatedState(onConfirm)
    val currentReplace by rememberUpdatedState(onReplace)
    val longPressConsumed = remember { booleanArrayOf(false) }

    return remember {
        { event ->
            val code = event.key.nativeKeyCode
            val repeat = event.nativeKeyEvent.repeatCount
            when {
                isReplaceShortcutKey(code) && event.type == KeyEventType.KeyDown && repeat == 0 -> {
                    currentReplace()
                    true
                }
                isConfirmKey(code) -> {
                    dispatchConfirmKey(event.type, repeat, longPressConsumed, currentConfirm, currentReplace)
                    true
                }
                event.type == KeyEventType.KeyDown -> {
                    val next = resolveDirectionalMove(code, currentActive)
                    if (next != null) currentMove(next)
                    next != null
                }
                else -> false
            }
        }
    }
}

private fun isConfirmKey(code: Int): Boolean =
    code == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
        code == AndroidKeyEvent.KEYCODE_ENTER ||
        code == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER

private fun isReplaceShortcutKey(code: Int): Boolean =
    code == AndroidKeyEvent.KEYCODE_MENU ||
        code == AndroidKeyEvent.KEYCODE_BOOKMARK ||
        code == AndroidKeyEvent.KEYCODE_INFO ||
        code == AndroidKeyEvent.KEYCODE_PROG_YELLOW

private fun dispatchConfirmKey(
    type: KeyEventType,
    repeat: Int,
    longPressConsumed: BooleanArray,
    onConfirm: () -> Unit,
    onReplace: () -> Unit,
) {
    if (type == KeyEventType.KeyDown) {
        if (repeat == 0) {
            longPressConsumed[0] = false
        } else if (!longPressConsumed[0]) {
            longPressConsumed[0] = true
            onReplace()
        }
    } else if (type == KeyEventType.KeyUp && !longPressConsumed[0]) {
        onConfirm()
    }
}

private fun resolveDirectionalMove(code: Int, index: Int): Int? = when (code) {
    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> moveMosaicFocus(index, -1, 0)
    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> moveMosaicFocus(index, 1, 0)
    AndroidKeyEvent.KEYCODE_DPAD_UP -> moveMosaicFocus(index, 0, -1)
    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> moveMosaicFocus(index, 0, 1)
    else -> null
}

@OptIn(UnstableApi::class)
@Composable
private fun MosaicQuadCell(
    stream: StreamInfo?,
    slotNumber: Int,
    isActive: Boolean,
    isHype: Boolean,
    playerController: StreamPlayerController,
    useTextureView: Boolean,
    loader: MosaicPreviewLoader,
    modifier: Modifier = Modifier,
) {
    val pulseAlpha by rememberInfiniteTransition(label = "mosaicHypePulse").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(HYPE_PULSE_MS, easing = LinearEasing), RepeatMode.Reverse),
        label = "mosaicHypeAlpha",
    )
    val shape = RoundedCornerShape(8.dp)
    val borderColor = when {
        isHype -> HypeBorderColor.copy(alpha = pulseAlpha)
        isActive -> ActiveBorderColor
        else -> IdleBorderColor
    }
    val borderWidth = if (isActive || isHype) 3.dp else 1.dp

    Box(
        modifier = modifier
            .background(CellBackgroundColor, shape)
            .border(borderWidth, borderColor, shape),
    ) {
        if (stream == null) {
            MosaicEmptyCellBody(slotNumber = slotNumber, isActive = isActive)
        } else {
            MosaicStreamCellContent(
                stream = stream,
                isActive = isActive,
                isHype = isHype,
                playerController = playerController,
                useTextureView = useTextureView,
                loader = loader,
            )
        }
    }
}

@Composable
private fun MosaicEmptyCellBody(slotNumber: Int, isActive: Boolean) {
    Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
        val hint = if (isActive) {
            "Слот $slotNumber пуст — OK / Меню: выбрать стрим"
        } else {
            "Слот $slotNumber пуст"
        }
        Text(text = hint, color = Color(0xFFB0B8C4), fontSize = 14.sp)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun MosaicStreamCellContent(
    stream: StreamInfo,
    isActive: Boolean,
    isHype: Boolean,
    playerController: StreamPlayerController,
    useTextureView: Boolean,
    loader: MosaicPreviewLoader,
) {
    val preview by rememberMosaicPreview(
        loader = loader,
        url = stream.thumbnailUrl ?: stream.channel.previewImageUrl,
        enabled = !isActive,
    )
    Box(Modifier.fillMaxSize()) {
        if (isActive) {
            MosaicActivePlayerSurface(
                controller = playerController,
                useTextureView = useTextureView,
            )
        } else {
            preview?.let { bitmap ->
                Image(
                    bitmap = bitmap,
                    contentDescription = stream.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        MosaicCellHud(stream = stream, isActive = isActive, isHype = isHype)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun MosaicActivePlayerSurface(
    controller: StreamPlayerController,
    useTextureView: Boolean,
) {
    val playerState by controller.uiState.collectAsStateWithLifecycle()
    val layoutRes = if (useTextureView) R.layout.player_view_texture else R.layout.player_view_surface
    key(layoutRes) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(layoutRes, null, false) as PlayerView).apply {
                    player = controller.exoPlayer
                    useController = false
                    keepScreenOn = true
                }
            },
            update = { view ->
                if (view.player != controller.exoPlayer) {
                    view.player = controller.exoPlayer
                }
                val keepAwake = playerState.isPlaying || playerState.isBuffering
                if (view.keepScreenOn != keepAwake) {
                    view.keepScreenOn = keepAwake
                }
            },
            onRelease = { view ->
                if (view.player == controller.exoPlayer) {
                    view.player = null
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun MosaicCellHud(
    stream: StreamInfo,
    isActive: Boolean,
    isHype: Boolean,
) {
    Box(Modifier.fillMaxSize().padding(8.dp)) {
        Row(
            modifier = Modifier.align(Alignment.TopStart),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MosaicBadge(
                text = stream.channel.platform.shortBadge,
                background = Color(stream.channel.platform.accentColorHex),
            )
            if (isActive) {
                MosaicBadge(text = "🔊 LIVE", background = Color(0xFFE53935))
            }
            if (isHype) {
                MosaicBadge(text = "🔥 ХАЙП В ЧАТЕ", background = HypeBorderColor)
            }
        }
        MosaicBadge(
            text = "👁 ${formatViewerCount(stream.viewerCount)}",
            background = OverlayScrimColor,
            modifier = Modifier.align(Alignment.TopEnd),
        )
        MosaicBottomBar(
            stream = stream,
            isActive = isActive,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
        )
    }
}

@Composable
private fun MosaicBottomBar(
    stream: StreamInfo,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(OverlayScrimColor, RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = stream.channel.displayName,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (stream.title.isNotBlank()) {
                Text(
                    text = stream.title,
                    color = Color(0xFFCFD6E0),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (isActive) {
            Text(
                text = "OK: весь экран • Долгий OK: заменить",
                color = Color(0xFFB8FFC8),
                fontSize = 10.sp,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

@Composable
private fun MosaicBadge(
    text: String,
    background: Color,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        modifier = modifier
            .background(background, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = Color.White,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
    )
}
