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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import okhttp3.OkHttpClient
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.player.StreamPlayerController

private const val MOSAIC_HYPE_WINDOW_MS = 4_000L

fun StreamHubViewModel.openMosaicQuad() {
    closePlayer()
    val state = uiState.value
    mutableMosaicQuadState.value = MosaicQuadState.autofill(
        topLive = state.liveStreams,
        favoritesLive = state.favoriteLiveStreams,
    )
}

fun StreamHubViewModel.closeMosaicQuad() {
    mutableMosaicQuadState.value = null
}

fun StreamHubViewModel.selectMosaicActiveSlot(index: Int) {
    val current = mutableMosaicQuadState.value ?: return
    mutableMosaicQuadState.value = current.withActive(index)
}

fun StreamHubViewModel.replaceMosaicSlot(index: Int, stream: StreamInfo) {
    val current = mutableMosaicQuadState.value ?: return
    mutableMosaicQuadState.value = current.withSlot(index, stream).withActive(index)
}

@Composable
internal fun MosaicQuadHost(
    mosaicState: MosaicQuadState,
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    httpClient: OkHttpClient?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val controller = remember(httpClient) {
        StreamPlayerController(
            context = context,
            bufferProfile = PlayerBufferProfile.LOW_RAM_1_5GB,
            okHttpClient = httpClient,
        )
    }
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    var pickerSlotIndex by remember { mutableIntStateOf(-1) }
    val activeStream = mosaicState.slots.getOrNull(mosaicState.activeIndex)

    LaunchedEffect(controller, activeStream?.channel?.compositeKey) {
        if (activeStream == null) {
            controller.exoPlayer.stop()
        } else {
            val sources = viewModel.resolveMosaicSlotSources(activeStream)
            if (sources.isNotEmpty()) {
                controller.play(sources)
            }
        }
    }

    val hypeSlots = rememberMosaicHypeSlots(slots = mosaicState.slots, viewModel = viewModel)
    val candidates = remember(state.favoriteLiveStreams, state.liveStreams) {
        (state.favoriteLiveStreams + state.liveStreams).distinctBy { it.channel.compositeKey }
    }

    Box(modifier = modifier.fillMaxSize()) {
        MosaicQuadScreen(
            slots = mosaicState.slots,
            activeSlotIndex = mosaicState.activeIndex,
            playerController = controller,
            hypeSlots = hypeSlots,
            onActiveSlotChange = viewModel::selectMosaicActiveSlot,
            onReplaceSlot = { slotIdx -> pickerSlotIndex = slotIdx },
            onOpenFullscreen = { stream ->
                viewModel.closeMosaicQuad()
                viewModel.openStream(stream)
            },
            onClose = viewModel::closeMosaicQuad,
            httpClient = httpClient,
            surfaceMode = state.settings.videoRenderSurfaceMode,
        )
        if (pickerSlotIndex >= 0) {
            MosaicSlotPickerDialog(
                slotIndex = pickerSlotIndex,
                candidates = candidates,
                onPick = { stream ->
                    viewModel.replaceMosaicSlot(pickerSlotIndex, stream)
                    pickerSlotIndex = -1
                },
                onDismiss = { pickerSlotIndex = -1 },
            )
        }
    }
}

@Composable
private fun rememberMosaicHypeSlots(
    slots: List<StreamInfo?>,
    viewModel: StreamHubViewModel,
): Set<Int> {
    var hypeSet by remember { mutableStateOf<Set<Int>>(emptySet()) }
    val prevViewers = remember { IntArray(MOSAIC_SLOT_COUNT) }

    LaunchedEffect(slots) {
        val next = HashSet<Int>()
        slots.forEachIndexed { idx, stream ->
            if (idx < MOSAIC_SLOT_COUNT && stream != null) {
                if (detectHype(prevViewers[idx], stream.viewerCount, 0f)) {
                    next += idx
                }
                prevViewers[idx] = stream.viewerCount
            }
        }
        hypeSet = next
    }

    slots.forEachIndexed { idx, stream ->
        LaunchedEffect(idx, stream?.channel?.compositeKey) {
            val ch = stream?.channel ?: return@LaunchedEffect
            val provider = viewModel.providers.firstOrNull { it.platform == ch.platform }
                ?: return@LaunchedEffect
            var windowStart = System.currentTimeMillis()
            var count = 0
            provider.observeChat(ch)
                .catch { /* ignore chat errors in mosaic */ }
                .collect {
                    count += 1
                    val now = System.currentTimeMillis()
                    val elapsed = now - windowStart
                    if (elapsed >= MOSAIC_HYPE_WINDOW_MS) {
                        val rate = count * 1_000f / elapsed.toFloat()
                        val hyped = detectHype(0, 0, rate)
                        hypeSet = if (hyped) hypeSet + idx else hypeSet - idx
                        windowStart = now
                        count = 0
                    }
                }
            delay(100)
        }
    }
    return hypeSet
}

@Composable
private fun MosaicSlotPickerDialog(
    slotIndex: Int,
    candidates: List<StreamInfo>,
    onPick: (StreamInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    BackHandler(onBack = onDismiss)
    LaunchedEffect(slotIndex, candidates.size) {
        runCatching { firstFocus.requestFocus() }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(520.dp)
                .heightIn(max = 520.dp)
                .background(Color(0xFF141B26), RoundedCornerShape(16.dp))
                .border(1.5.dp, Color(0xFF53FC18), RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "🎛 Заменить ячейку #${slotIndex + 1}",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
            )
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(candidates.take(24), key = { _, s -> s.channel.compositeKey }) { idx, stream ->
                    Button(
                        onClick = { onPick(stream) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (idx == 0) Modifier.focusRequester(firstFocus) else Modifier),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "[${stream.channel.platform.shortBadge}] ${stream.channel.displayName}" +
                                    stream.categoryName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(text = formatViewerCount(stream.viewerCount))
                        }
                    }
                }
            }
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text(text = "Отмена")
            }
        }
    }
}

@Composable
internal fun StreamHubGlobalOverlays(
    state: StreamHubUiState,
    viewModel: StreamHubViewModel,
    contextMenuTarget: ChannelContextMenuTarget?,
    onDismissContextMenu: () -> Unit,
) {
    val pendingUndo by viewModel.pendingUndoFavorite.collectAsStateWithLifecycle()
    val liveToast by viewModel.liveFavoriteToast.collectAsStateWithLifecycle()

    Box(modifier = Modifier.fillMaxSize()) {
        val toastStream = liveToast
        if (toastStream != null) {
            LiveFavoriteOnlineToast(
                stream = toastStream,
                canOpenSecondary = state.activePlayback != null,
                onSwitchNow = { stream ->
                    viewModel.dismissLiveFavoriteNotification()
                    viewModel.openStream(stream)
                },
                onOpenSecondWindow = { stream ->
                    viewModel.dismissLiveFavoriteNotification()
                    viewModel.openSecondaryStream(stream)
                },
                onDismiss = viewModel::dismissLiveFavoriteNotification,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 20.dp, end = 24.dp),
            )
        }
        val removed = pendingUndo
        if (removed != null) {
            FavoriteUndoRemovalBanner(
                removed = removed,
                onUndo = viewModel::undoRemoveFavorite,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp),
            )
        }
        if (contextMenuTarget != null) {
            val key = contextMenuTarget.channel.compositeKey
            ChannelContextMenuDialog(
                state = ChannelContextMenuState(
                    target = contextMenuTarget,
                    isFavorite = key in state.favoriteKeys,
                    isPinned = key in state.settings.pinnedFavoriteKeys,
                    canOpenSecondary = state.activePlayback != null,
                ),
                callbacks = ChannelContextMenuCallbacks(
                    onOpenSecondary = { target ->
                        onDismissContextMenu()
                        viewModel.openAsSecondWindowFromContext(target)
                    },
                    onTogglePin = { ch ->
                        onDismissContextMenu()
                        viewModel.togglePinFavorite(ch)
                    },
                    onOpenProfile = { ch ->
                        onDismissContextMenu()
                        viewModel.openChannelProfile(ch)
                    },
                    onToggleFavorite = { ch ->
                        onDismissContextMenu()
                        viewModel.toggleFavoriteWithUndo(ch)
                    },
                    onDismiss = onDismissContextMenu,
                ),
            )
        }
    }
}
