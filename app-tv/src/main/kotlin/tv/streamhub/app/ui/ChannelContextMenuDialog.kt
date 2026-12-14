package tv.streamhub.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.StreamInfo

private const val CONTEXT_MENU_HOLD_MS = 450L

internal data class ChannelContextMenuTarget(
    val channel: Channel,
    val stream: StreamInfo? = null,
)

internal val LocalOpenChannelContextMenu = compositionLocalOf<(ChannelContextMenuTarget) -> Unit> { {} }

internal fun StreamInfo.toContextMenuTarget(): ChannelContextMenuTarget =
    ChannelContextMenuTarget(channel = channel, stream = this)

internal data class ChannelContextMenuState(
    val target: ChannelContextMenuTarget,
    val isFavorite: Boolean,
    val isPinned: Boolean,
    val canOpenSecondary: Boolean,
)

internal data class ChannelContextMenuCallbacks(
    val onOpenSecondary: (ChannelContextMenuTarget) -> Unit,
    val onTogglePin: (Channel) -> Unit,
    val onOpenProfile: (Channel) -> Unit,
    val onToggleFavorite: (Channel) -> Unit,
    val onDismiss: () -> Unit,
)

@Composable
internal fun Modifier.tvContextMenuTrigger(
    onOpenMenu: (() -> Unit)?,
): Modifier {
    if (onOpenMenu == null) return this
    val latestOnOpen by rememberUpdatedState(onOpenMenu)
    val scope = rememberCoroutineScope()
    val state = remember { TvContextMenuHoldState() }

    DisposableEffect(state) {
        onDispose { state.reset() }
    }

    return this
        .onFocusChanged { focusState ->
            if (!focusState.hasFocus) state.reset()
        }
        .onPreviewKeyEvent { event ->
            handleContextMenuKeyEvent(event, state, scope) { latestOnOpen() }
        }
}

private class TvContextMenuHoldState {
    var holdJob: Job? = null
    var downAtMs: Long = 0L
    var triggeredForPress: Boolean = false

    fun reset() {
        holdJob?.cancel()
        holdJob = null
        downAtMs = 0L
        triggeredForPress = false
    }
}

private fun handleContextMenuKeyEvent(
    event: androidx.compose.ui.input.key.KeyEvent,
    state: TvContextMenuHoldState,
    scope: kotlinx.coroutines.CoroutineScope,
    onOpen: () -> Unit,
): Boolean {
    if (event.key == Key.Menu) {
        if (event.type == KeyEventType.KeyUp) {
            state.reset()
            onOpen()
        }
        return true
    }
    if (!isOkOrEnterKey(event.key)) return false
    return when (event.type) {
        KeyEventType.KeyDown -> handleOkKeyDown(state, scope, onOpen)
        KeyEventType.KeyUp -> handleOkKeyUp(state, onOpen)
        else -> false
    }
}

private fun handleOkKeyDown(
    state: TvContextMenuHoldState,
    scope: kotlinx.coroutines.CoroutineScope,
    onOpen: () -> Unit,
): Boolean {
    if (state.downAtMs == 0L) {
        state.downAtMs = System.currentTimeMillis()
        state.triggeredForPress = false
        state.holdJob?.cancel()
        state.holdJob = scope.launch {
            delay(CONTEXT_MENU_HOLD_MS)
            state.triggeredForPress = true
            onOpen()
        }
    }
    return state.triggeredForPress
}

private fun handleOkKeyUp(
    state: TvContextMenuHoldState,
    onOpen: () -> Unit,
): Boolean {
    val elapsed = if (state.downAtMs > 0L) System.currentTimeMillis() - state.downAtMs else 0L
    val alreadyTriggered = state.triggeredForPress
    val wasTriggered = alreadyTriggered || elapsed >= CONTEXT_MENU_HOLD_MS
    state.reset()
    if (wasTriggered && !alreadyTriggered) {
        onOpen()
    }
    return wasTriggered
}

private fun isOkOrEnterKey(key: Key): Boolean =
    key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

@Composable
internal fun ChannelContextMenuDialog(
    state: ChannelContextMenuState,
    callbacks: ChannelContextMenuCallbacks,
) {
    val firstFocus = remember { FocusRequester() }
    val channel = state.target.channel
    BackHandler(onBack = callbacks.onDismiss)
    LaunchedEffect(channel.compositeKey) {
        runCatching { firstFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB3000000)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .background(Color(0xFF141B26), RoundedCornerShape(16.dp))
                .border(1.5.dp, Color(channel.platform.accentColorHex), RoundedCornerShape(16.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ContextMenuChannelHeader(channel = channel, isPinned = state.isPinned)
            Button(
                onClick = { callbacks.onOpenSecondary(state.target) },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(firstFocus),
            ) {
                val label = if (state.canOpenSecondary) {
                    "▶ Открыть 2-м окном (Multistream)"
                } else {
                    "▶ Открыть эфир + готовность к 2-му окну"
                }
                Text(text = label)
            }
            if (state.isFavorite || state.isPinned) {
                Button(
                    onClick = { callbacks.onTogglePin(channel) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(text = if (state.isPinned) "📌 Открепить из начала" else "📌 Закрепить первым")
                }
            }
            Button(
                onClick = { callbacks.onOpenProfile(channel) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = "🎬 Канал, записи и клипы")
            }
            Button(
                onClick = { callbacks.onToggleFavorite(channel) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = if (state.isFavorite) "🗑 Удалить из избранного" else "★ В избранное")
            }
            Button(
                onClick = callbacks.onDismiss,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = "Закрыть")
            }
        }
    }
}

@Composable
private fun ContextMenuChannelHeader(
    channel: Channel,
    isPinned: Boolean,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlatformBadgeChip(
            text = channel.platform.shortBadge,
            accentColor = Color(channel.platform.accentColorHex),
        )
        if (isPinned) {
            PlatformBadgeChip(
                text = "📌 ЗАКРЕПЛЁН",
                accentColor = Color(0xFFFFB300),
                textColor = Color.Black,
            )
        }
        Text(
            text = channel.displayName,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun FavoriteUndoRemovalBanner(
    removed: FavoriteChannel,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val undoFocus = remember { FocusRequester() }
    LaunchedEffect(removed.compositeKey) {
        runCatching { undoFocus.requestFocus() }
    }
    Row(
        modifier = modifier
            .background(Color(0xEE182130), RoundedCornerShape(12.dp))
            .border(1.dp, Color(0xFF4C9AFF), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "🗑 «${removed.displayName}» удалён из избранного",
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Button(
            onClick = onUndo,
            modifier = Modifier.focusRequester(undoFocus),
        ) {
            Text(text = "Отменить")
        }
    }
}

@Composable
internal fun LiveFavoriteOnlineToast(
    stream: StreamInfo,
    canOpenSecondary: Boolean,
    onSwitchNow: (StreamInfo) -> Unit,
    onOpenSecondWindow: (StreamInfo) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gameSuffix = stream.categoryName.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
    Column(
        modifier = modifier
            .width(380.dp)
            .background(Color(0xF0141B26), RoundedCornerShape(12.dp))
            .border(1.5.dp, Color(0xFFE53935), RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "🔴 [${stream.channel.platform.shortBadge}] ${stream.channel.displayName} начал эфир$gameSuffix",
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onSwitchNow(stream) }) {
                Text(text = "Переключить")
            }
            if (canOpenSecondary) {
                Button(onClick = { onOpenSecondWindow(stream) }) {
                    Text(text = "2-е окно")
                }
            }
            Button(onClick = onDismiss) {
                Text(text = "✕")
            }
        }
    }
}
