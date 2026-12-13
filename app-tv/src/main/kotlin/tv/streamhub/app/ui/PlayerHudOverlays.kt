package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.PlaybackContentKind
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.core.player.setPlaybackSpeed
import tv.streamhub.core.player.toggleAudioOnly

private const val CO_STREAM_SYNC_STEP_MS = 1_000L
private const val VOD_SEEK_SHORT_MS = 10_000L
private const val VOD_SEEK_LONG_MS = 60_000L
private val VOD_PLAYBACK_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@Composable
internal fun PlayerHudButtonsRow(
    model: PlayerControlsModel,
    primaryControlFocus: FocusRequester,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onToggleSubBar: (PlayerSubBar) -> Unit,
    onHideControls: () -> Unit,
) {
    val playerState = model.playerState
    val qualityButtonLabel = formatHudQualityButtonLabel(playerState)
    val chatModeLabel = mapChatDisplayModeLabel(model.chatDisplayMode)
    val listState = rememberLazyListState()
    var prevSubBar by remember { mutableStateOf(model.activeSubBar) }
    var prevHadSecondary by remember { mutableStateOf(model.secondaryPlayback != null) }

    LaunchedEffect(model.activeSubBar) {
        if (prevSubBar != PlayerSubBar.NONE && model.activeSubBar == PlayerSubBar.NONE) {
            listState.scrollToItem(0)
            runCatching { primaryControlFocus.requestFocus() }
        }
        prevSubBar = model.activeSubBar
    }
    LaunchedEffect(model.secondaryPlayback) {
        if (prevHadSecondary && model.secondaryPlayback == null && model.controlsVisible) {
            listState.scrollToItem(0)
            runCatching { primaryControlFocus.requestFocus() }
        }
        prevHadSecondary = model.secondaryPlayback != null
    }
    LazyRow(
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingPriorityHudItems(model = model, callbacks = callbacks)
        item(key = "hud_play", contentType = "hud_btn") {
            Button(onClick = controller::togglePlayPause, modifier = Modifier.focusRequester(primaryControlFocus)) {
                Text(text = if (playerState.isPlaying) "Пауза" else "Смотреть")
            }
        }
        val isArchive = model.playback.contentKind != PlaybackContentKind.LIVE
        if (isArchive) {
            vodSeekHudItems(model = model, controller = controller, callbacks = callbacks)
        } else {
            liveNavigationHudItems(
                model = model,
                controller = controller,
                callbacks = callbacks,
                onToggleSubBar = onToggleSubBar,
            )
        }
        commonHudItems(
            model = model,
            qualityButtonLabel = qualityButtonLabel,
            chatModeLabel = chatModeLabel,
            isArchive = isArchive,
            callbacks = callbacks,
            onToggleSubBar = onToggleSubBar,
        )
        playerUtilityHudItems(
            model = model,
            controller = controller,
            callbacks = callbacks,
            onHideControls = onHideControls,
        )
    }
}

private fun LazyListScope.leadingPriorityHudItems(
    model: PlayerControlsModel,
    callbacks: PlayerScreenCallbacks,
) {
    model.activeRaidAlert?.let { raid ->
        item(key = "hud_raid", contentType = "hud_btn") {
            Button(onClick = callbacks.onAcceptRaidAlert) { Text(text = "🚀 В рейд: ${raid.targetDisplayName}") }
        }
    }
    val adMirror = model.playback.crossPlatformMirror
        ?.takeIf { model.playback.hybridOriginalVideoChannel == null && model.playerState.isAdBreakActive }
    if (adMirror != null) {
        item(key = "hud_ad_mirror", contentType = "hud_btn") {
            Button(onClick = { callbacks.onSwitchToMirrorVideo(adMirror) }) {
                Text(text = "⚡ Видео ${adMirror.channel.platform.shortBadge} (без рекламы) + чат TTV")
            }
        }
    }
}

private fun LazyListScope.commonHudItems(
    model: PlayerControlsModel,
    qualityButtonLabel: String,
    chatModeLabel: String,
    isArchive: Boolean,
    callbacks: PlayerScreenCallbacks,
    onToggleSubBar: (PlayerSubBar) -> Unit,
) {
    item(key = "hud_quality", contentType = "hud_btn") {
        Button(onClick = { onToggleSubBar(PlayerSubBar.QUALITY_PICKER) }) {
            Text(text = qualityButtonLabel)
        }
    }
    item(key = "hud_fav", contentType = "hud_btn") {
        Button(onClick = callbacks.onToggleFavorite) {
            Text(text = if (model.isFavorite) "★ В избранном" else "☆ В избранное")
        }
    }
    item(key = "hud_chat", contentType = "hud_btn") {
        Button(onClick = callbacks.onCycleChatDisplayMode) { Text(text = "Чат: $chatModeLabel") }
    }
    if (!isArchive) {
        item(key = "hud_react", contentType = "hud_btn") {
            Button(onClick = { onToggleSubBar(PlayerSubBar.QUICK_REACTIONS) }) { Text(text = "Реакция") }
        }
        item(key = "hud_profile", contentType = "hud_btn") {
            Button(onClick = callbacks.onOpenChannelProfile) { Text(text = "Канал") }
        }
        multistreamHudItems(
            ms = model.multistream,
            callbacks = callbacks,
            onToggleSecondaryPicker = { onToggleSubBar(PlayerSubBar.SECONDARY_PICKER) },
        )
    }
}

private fun LazyListScope.liveNavigationHudItems(
    model: PlayerControlsModel,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onToggleSubBar: (PlayerSubBar) -> Unit,
) {
    val playerState = model.playerState
    item(key = "hud_channels", contentType = "hud_btn") {
        Button(onClick = { onToggleSubBar(PlayerSubBar.CHANNEL_SWITCHER) }) {
            Text(text = "📺 Каналы")
        }
    }
    val originalHybrid = model.playback.hybridOriginalVideoChannel
    val mirror = model.playback.crossPlatformMirror
    if (originalHybrid != null) {
        item(key = "hud_hybrid_restore", contentType = "hud_btn") {
            Button(onClick = callbacks.onRestoreOriginalVideo) {
                Text(text = "↩ Видео ${originalHybrid.platform.shortBadge}")
            }
        }
    } else if (mirror != null && !playerState.isAdBreakActive) {
        item(key = "hud_mirror", contentType = "hud_btn") {
            Button(onClick = { callbacks.onSwitchToMirrorVideo(mirror) }) {
                Text(text = "🔄 Зеркало: ${mirror.channel.platform.shortBadge}")
            }
        }
    }
    item(key = "hud_rewind", contentType = "hud_btn") {
        Button(onClick = { controller.rewindLive30s() }) {
            Text(text = "⟲ −30с")
        }
    }
    item(key = "hud_live_edge", contentType = "hud_btn") {
        Button(onClick = { controller.returnToLiveEdge() }) {
            Text(text = if (playerState.isRewoundBehindLive) "🔴 В эфир" else "● В эфир")
        }
    }
    item(key = "hud_hype", contentType = "hud_btn") {
        val count = model.liveHypeMoments.size
        val label = if (count > 0) "🔥 Хайлайты ($count)" else "🔥 Хайлайты"
        Button(onClick = { onToggleSubBar(PlayerSubBar.HYPE_RADAR) }) { Text(text = label) }
    }
    item(key = "hud_tournament", contentType = "hud_btn") {
        Button(onClick = { onToggleSubBar(PlayerSubBar.TOURNAMENT_CASTS) }) { Text(text = "🏆 Касты") }
    }
    if (model.hasPreviousChannel) {
        item(key = "hud_last_ch", contentType = "hud_btn") {
            Button(onClick = callbacks.onSwitchToLastChannel) { Text(text = "↩ Пред.") }
        }
    }
}

private fun LazyListScope.vodSeekHudItems(
    model: PlayerControlsModel,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
) {
    item(key = "hud_seek_m60", contentType = "hud_btn") {
        Button(onClick = { controller.seekByMs(-VOD_SEEK_LONG_MS) }) { Text(text = "−60с") }
    }
    item(key = "hud_seek_m10", contentType = "hud_btn") {
        Button(onClick = { controller.seekByMs(-VOD_SEEK_SHORT_MS) }) { Text(text = "−10с") }
    }
    item(key = "hud_seek_p10", contentType = "hud_btn") {
        Button(onClick = { controller.seekByMs(VOD_SEEK_SHORT_MS) }) { Text(text = "+10с") }
    }
    item(key = "hud_seek_p60", contentType = "hud_btn") {
        Button(onClick = { controller.seekByMs(VOD_SEEK_LONG_MS) }) { Text(text = "+60с") }
    }
    item(key = "hud_vod_speed", contentType = "hud_btn") {
        val currentSpeed = model.playerState.playbackSpeed
        Button(onClick = { controller.setPlaybackSpeed(nextVodPlaybackSpeed(currentSpeed)) }) {
            Text(text = formatSpeedLabel(currentSpeed))
        }
    }
    if (!model.spoilerFreeVodMode && model.vodHypeHeatmap.isNotEmpty()) {
        item(key = "hud_vod_hype", contentType = "hud_btn") {
            Button(
                onClick = {
                    val targetMs = VodHypeHeatmapBuilder.findNextPeakOffsetMs(
                        currentPositionMs = model.playerState.currentPositionMs,
                        buckets = model.vodHypeHeatmap,
                        durationMs = model.playerState.durationMs,
                    )
                    if (targetMs != null) {
                        controller.seekByMs(targetMs - model.playerState.currentPositionMs)
                    }
                },
            ) { Text(text = "⚡ Пик") }
        }
    }
    item(key = "hud_spoiler_free", contentType = "hud_btn") {
        Button(onClick = callbacks.onToggleSpoilerFreeVod) {
            Text(text = if (model.spoilerFreeVodMode) "🤫 Спойлеры: скрыты" else "🤫 Анти-спойлер")
        }
    }
}

@Composable
internal fun VodSeekProgressBar(
    positionMs: Long,
    durationMs: Long,
    heatmapBuckets: List<Float> = emptyList(),
    spoilerFree: Boolean = false,
) {
    val safeDur = durationMs.coerceAtLeast(1L)
    val fraction = if (spoilerFree) 0.5f else (positionMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!spoilerFree && heatmapBuckets.isNotEmpty()) {
            VodHypeHeatmapStrip(buckets = heatmapBuckets)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatDurationClock(positionMs / 1_000L),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = when {
                    spoilerFree -> "🤫 Анти-спойлер (длина скрыта)"
                    durationMs > 0L -> formatDurationClock(durationMs / 1_000L)
                    else -> "—"
                },
                color = if (spoilerFree) Color(0xFFFFB74D) else Color(0xFFB4C0CE),
                fontSize = 13.sp,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .background(Color(0x44FFFFFF), RoundedCornerShape(3.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(
                        if (spoilerFree) Color(0xFFFFB74D) else Color(0xFF4C9AFF),
                        RoundedCornerShape(3.dp),
                    ),
            )
        }
    }
}

private fun LazyListScope.multistreamHudItems(
    ms: MultistreamStateModel,
    callbacks: PlayerScreenCallbacks,
    onToggleSecondaryPicker: () -> Unit,
) {
    if (ms.secondaryPlayback == null) {
        item(key = "hud_ms_open", contentType = "hud_btn") {
            Button(onClick = onToggleSecondaryPicker) { Text(text = "2 окна") }
        }
        return
    }
    item(key = "hud_ms_layout", contentType = "hud_btn") {
        Button(onClick = ms.onCycleLayoutMode) { Text(text = "Макет: ${ms.layoutMode.label}") }
    }
    item(key = "hud_ms_audio", contentType = "hud_btn") {
        Button(onClick = ms.onToggleAudioFocus) {
            Text(text = if (ms.primaryAudioFocused) "Звук: 1-е" else "Звук: 2-е")
        }
    }
    item(key = "hud_ms_swap", contentType = "hud_btn") {
        Button(onClick = callbacks.onSwapMultistreamWindows) { Text(text = "⇄ Поменять") }
    }
    item(key = "hud_ms_xchat", contentType = "hud_btn") {
        Button(onClick = callbacks.onToggleUnifiedCrossChat) {
            Text(text = if (ms.unifiedCrossChatEnabled) "Кросс-чат: ВКЛ" else "Кросс-чат: ВЫКЛ")
        }
    }
    item(key = "hud_ms_sync_nudge", contentType = "hud_btn") {
        Button(onClick = { ms.onNudgeSecondarySyncMs(CO_STREAM_SYNC_STEP_MS) }) {
            Text(text = "Sync −1с")
        }
    }
    item(key = "hud_ms_auto_sync", contentType = "hud_btn") {
        Button(onClick = ms.onAutoSyncPdt) { Text(text = "Авто Sync") }
    }
    item(key = "hud_ms_close", contentType = "hud_btn") {
        Button(onClick = callbacks.onCloseSecondaryStream) { Text(text = "Закрыть 2-е") }
    }
}

private fun LazyListScope.playerUtilityHudItems(
    model: PlayerControlsModel,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
) {
    val playerState = model.playerState
    item(key = "hud_audio_only", contentType = "hud_btn") {
        Button(onClick = controller::toggleAudioOnly) {
            Text(text = if (playerState.isAudioOnly) "Режим: Радио" else "Только звук")
        }
    }
    item(key = "hud_resize", contentType = "hud_btn") {
        Button(onClick = model.onCycleResizeMode) { Text(text = "Экран: ${model.resizeMode.label}") }
    }
    item(key = "hud_boost", contentType = "hud_btn") {
        Button(onClick = callbacks.onCycleAudioBoost) {
            Text(text = if (model.audioBoostDb > 0) "Звук: +${model.audioBoostDb} дБ" else "Звук: 0 дБ")
        }
    }
    item(key = "hud_sleep", contentType = "hud_btn") {
        SleepTimerHudButton(
            sleepDeadlineEpochMs = model.sleepDeadlineEpochMs,
            onCycleSleepTimer = model.onCycleSleepTimer,
        )
    }
    item(key = "hud_stats", contentType = "hud_btn") {
        Button(onClick = callbacks.onToggleStatsForNerds) {
            Text(text = if (model.showStatsForNerds) "Stats: ВКЛ" else "Stats: ВЫКЛ")
        }
    }
    item(key = "hud_hide", contentType = "hud_btn") { Button(onClick = onHideControls) { Text(text = "Скрыть HUD") } }
    item(key = "hud_exit", contentType = "hud_btn") { Button(onClick = callbacks.onClose) { Text(text = "Выйти") } }
}

@Composable
private fun SleepTimerHudButton(
    sleepDeadlineEpochMs: Long?,
    onCycleSleepTimer: () -> Unit,
) {
    val remainingSec = rememberSleepRemainingSeconds(sleepDeadlineEpochMs)
    val label = if (remainingSec > 0) formatSleepCountdown(remainingSec) else "Выкл"
    Button(onClick = onCycleSleepTimer) { Text(text = "Сон: $label") }
}

private fun mapChatDisplayModeLabel(mode: ChatDisplayMode): String = when (mode) {
    ChatDisplayMode.OVERLAY -> "Оверлей"
    ChatDisplayMode.SIDEBAR -> "Сбоку"
    ChatDisplayMode.HIDDEN -> "Скрыт"
}

internal fun nextVodPlaybackSpeed(currentSpeed: Float): Float =
    VOD_PLAYBACK_SPEEDS.firstOrNull { it > currentSpeed + 0.05f } ?: VOD_PLAYBACK_SPEEDS.first()

private fun formatSpeedLabel(speed: Float): String = when {
    speed == 1.0f -> "1x"
    speed == 2.0f -> "2x"
    else -> "${speed}x"
}

@Composable
internal fun PlayerChannelHeader(
    playback: ActivePlaybackState,
    spoilerFree: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PlatformBadgeChip(
            text = playback.channel.platform.shortBadge,
            accentColor = Color(playback.channel.platform.accentColorHex),
        )
        Text(
            text = playback.channel.displayName,
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        if (playback.hybridOriginalVideoChannel != null) {
            PlatformBadgeChip(
                text = "Видео: ${playback.channel.platform.shortBadge} (без рекламы) • " +
                    "Чат: ${playback.chatChannel.platform.shortBadge}",
                accentColor = Color(0xFF53FC18),
                textColor = Color.White,
            )
        }
        if (playback.categoryName.isNotBlank()) {
            Text(
                text = "• ${playback.categoryName}",
                color = Color(0xFFB4C0CE),
                fontSize = 15.sp,
            )
        }
    }
    Text(
        text = SpoilerSanitizer.sanitizeTitle(playback.title, spoilerFree),
        color = Color(0xFFE6EDF3),
        fontSize = 16.sp,
        maxLines = 1,
    )
}
