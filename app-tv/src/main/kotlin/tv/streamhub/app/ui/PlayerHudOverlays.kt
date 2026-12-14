package tv.streamhub.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.unit.dp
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
    extras: PlayerExtrasModel,
    primaryControlFocus: FocusRequester,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onToggleSubBar: (PlayerSubBar) -> Unit,
    onHideControls: () -> Unit,
) {
    val listState = rememberLazyListState()
    var moreExpanded by remember { mutableStateOf(false) }
    var prevSubBar by remember { mutableStateOf(model.activeSubBar) }
    var prevHadSecondary by remember { mutableStateOf(model.secondaryPlayback != null) }

    LaunchedEffect(model.controlsVisible) {
        if (!model.controlsVisible) moreExpanded = false
    }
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
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(end = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            primaryHudRowItems(
                model = model,
                extras = extras,
                primaryControlFocus = primaryControlFocus,
                controller = controller,
                callbacks = callbacks,
                moreExpanded = moreExpanded,
                onToggleMore = { moreExpanded = !moreExpanded },
                onToggleSubBar = onToggleSubBar,
            )
        }
        if (moreExpanded) {
            PlayerHudSecondaryRow(model, extras, controller, callbacks, onToggleSubBar, onHideControls)
        }
    }
}

@Suppress("LongParameterList")
private fun LazyListScope.primaryHudRowItems(
    model: PlayerControlsModel,
    extras: PlayerExtrasModel,
    primaryControlFocus: FocusRequester,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    moreExpanded: Boolean,
    onToggleMore: () -> Unit,
    onToggleSubBar: (PlayerSubBar) -> Unit,
) {
    leadingPriorityHudItems(model = model, callbacks = callbacks)
    val playerState = model.playerState
    val isArchive = model.playback.contentKind != PlaybackContentKind.LIVE
    item(key = "hud_play", contentType = "hud_btn") {
        Button(onClick = controller::togglePlayPause, modifier = Modifier.focusRequester(primaryControlFocus)) {
            Text(text = if (playerState.isPlaying) "Пауза" else "Смотреть")
        }
    }
    item(key = "hud_rewind", contentType = "hud_btn") {
        val label = if (isArchive) "−10с" else "−30с"
        val action: () -> Unit = {
            if (isArchive) controller.seekByMs(-VOD_SEEK_SHORT_MS) else controller.rewindLive30s()
        }
        Button(onClick = action) { Text(text = label) }
    }
    item(key = "hud_live_or_fwd", contentType = "hud_btn") {
        if (isArchive) {
            Button(onClick = { controller.seekByMs(VOD_SEEK_SHORT_MS) }) { Text(text = "+10с") }
        } else {
            Button(onClick = { controller.returnToLiveEdge() }) {
                Text(text = if (playerState.isRewoundBehindLive) "🔴 В эфир" else "● В эфир")
            }
        }
    }
    item(key = "hud_quality", contentType = "hud_btn") {
        Button(onClick = { onToggleSubBar(PlayerSubBar.QUALITY_PICKER) }) {
            Text(text = formatHudQualityButtonLabel(playerState))
        }
    }
    item(key = "hud_chat", contentType = "hud_btn") {
        Button(onClick = callbacks.onCycleChatDisplayMode) {
            Text(text = "Чат: ${mapChatDisplayModeLabel(model.chatDisplayMode)}")
        }
    }
    item(key = "hud_phone_audio", contentType = "hud_btn") {
        val active = extras.phoneAudioActive
        Button(onClick = { extras.phoneAudio?.toggle() }) {
            Text(text = if (active) "🎧 Звук в тел.: ВКЛ" else "🎧 Звук в тел.")
        }
    }
    item(key = "hud_more", contentType = "hud_btn") {
        Button(onClick = onToggleMore) { Text(text = if (moreExpanded) "⚙ Ещё ▲" else "⚙ Ещё") }
    }
}

@Composable
private fun PlayerHudSecondaryRow(
    model: PlayerControlsModel,
    extras: PlayerExtrasModel,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onToggleSubBar: (PlayerSubBar) -> Unit,
    onHideControls: () -> Unit,
) {
    val isArchive = model.playback.contentKind != PlaybackContentKind.LIVE
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(end = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!isArchive) {
            multistreamHudItems(model.multistream, callbacks) { onToggleSubBar(PlayerSubBar.SECONDARY_PICKER) }
            item(key = "hud_mosaic", contentType = "hud_btn") {
                Button(onClick = callbacks.onOpenMosaicQuad) { Text(text = "Квадратор 2×2") }
            }
            item(key = "hud_hype", contentType = "hud_btn") {
                val count = model.liveHypeMoments.size
                val label = if (count > 0) "🔥 Хайлайты ($count)" else "🔥 Хайлайты"
                Button(onClick = { onToggleSubBar(PlayerSubBar.HYPE_RADAR) }) { Text(text = label) }
            }
        } else {
            vodExtraHudItems(model = model, controller = controller, callbacks = callbacks)
        }
        playerUtilityHudItems(model, extras, controller, callbacks, onHideControls)
        extraContextHudItems(model, isArchive, callbacks, onToggleSubBar)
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

private fun LazyListScope.extraContextHudItems(
    model: PlayerControlsModel,
    isArchive: Boolean,
    callbacks: PlayerScreenCallbacks,
    onToggleSubBar: (PlayerSubBar) -> Unit,
) {
    item(key = "hud_fav", contentType = "hud_btn") {
        Button(onClick = callbacks.onToggleFavorite) {
            Text(text = if (model.isFavorite) "★ В избранном" else "☆ В избранное")
        }
    }
    if (isArchive) return
    item(key = "hud_channels", contentType = "hud_btn") {
        Button(onClick = { onToggleSubBar(PlayerSubBar.CHANNEL_SWITCHER) }) { Text(text = "📺 Каналы") }
    }
    mirrorHudItems(model = model, callbacks = callbacks)
    item(key = "hud_react", contentType = "hud_btn") {
        Button(onClick = { onToggleSubBar(PlayerSubBar.QUICK_REACTIONS) }) { Text(text = "Реакция") }
    }
    item(key = "hud_profile", contentType = "hud_btn") {
        Button(onClick = callbacks.onOpenChannelProfile) { Text(text = "Канал") }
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

private fun LazyListScope.mirrorHudItems(
    model: PlayerControlsModel,
    callbacks: PlayerScreenCallbacks,
) {
    val originalHybrid = model.playback.hybridOriginalVideoChannel
    val mirror = model.playback.crossPlatformMirror
    if (originalHybrid != null) {
        item(key = "hud_hybrid_restore", contentType = "hud_btn") {
            Button(onClick = callbacks.onRestoreOriginalVideo) {
                Text(text = "↩ Видео ${originalHybrid.platform.shortBadge}")
            }
        }
    } else if (mirror != null && !model.playerState.isAdBreakActive) {
        item(key = "hud_mirror", contentType = "hud_btn") {
            Button(onClick = { callbacks.onSwitchToMirrorVideo(mirror) }) {
                Text(text = "🔄 Зеркало: ${mirror.channel.platform.shortBadge}")
            }
        }
    }
}

private fun LazyListScope.vodExtraHudItems(
    model: PlayerControlsModel,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
) {
    if (!model.spoilerFreeVodMode && model.vodHypeHeatmap.isNotEmpty()) {
        item(key = "hud_vod_hype", contentType = "hud_btn") {
            Button(
                onClick = {
                    val targetMs = VodHypeHeatmapBuilder.findNextPeakOffsetMs(
                        currentPositionMs = model.playerState.currentPositionMs,
                        buckets = model.vodHypeHeatmap,
                        durationMs = model.playerState.durationMs,
                    )
                    if (targetMs != null) controller.seekByMs(targetMs - model.playerState.currentPositionMs)
                },
            ) { Text(text = "🔥 Хайлайты") }
        }
    }
    item(key = "hud_seek_m60", contentType = "hud_btn") {
        Button(onClick = { controller.seekByMs(-VOD_SEEK_LONG_MS) }) { Text(text = "−60с") }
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
    item(key = "hud_spoiler_free", contentType = "hud_btn") {
        Button(onClick = callbacks.onToggleSpoilerFreeVod) {
            Text(text = if (model.spoilerFreeVodMode) "🤫 Спойлеры: скрыты" else "🤫 Анти-спойлер")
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
            Button(onClick = onToggleSecondaryPicker) { Text(text = "Мультистрим") }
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
        Button(onClick = { ms.onNudgeSecondarySyncMs(CO_STREAM_SYNC_STEP_MS) }) { Text(text = "Sync −1с") }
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
    extras: PlayerExtrasModel,
    controller: StreamPlayerController,
    callbacks: PlayerScreenCallbacks,
    onHideControls: () -> Unit,
) {
    item(key = "hud_boost", contentType = "hud_btn") {
        Button(onClick = callbacks.onCycleAudioBoost) {
            val suffix = if (model.audioBoostDb > 0) "+${model.audioBoostDb} дБ" else "0 дБ"
            Text(text = "Усиление: $suffix")
        }
    }
    item(key = "hud_sleep", contentType = "hud_btn") {
        SleepTimerHudButton(model.sleepDeadlineEpochMs, model.onCycleSleepTimer)
    }
    item(key = "hud_stats", contentType = "hud_btn") {
        Button(onClick = callbacks.onToggleStatsForNerds) {
            Text(text = if (model.showStatsForNerds) "Статистика: ВКЛ" else "Статистика")
        }
    }
    item(key = "hud_clock", contentType = "hud_btn") {
        Button(onClick = extras.hooks.onToggleClockOverlay) {
            Text(text = if (model.showClockOverlay) "Часы: ВКЛ" else "Часы")
        }
    }
    item(key = "hud_surface", contentType = "hud_btn") {
        Button(onClick = extras.hooks.onCycleVideoRenderSurfaceMode) {
            Text(text = if (model.useTextureView) "Видеовывод: Texture" else "Видеовывод: Surface")
        }
    }
    item(key = "hud_resize", contentType = "hud_btn") {
        Button(onClick = model.onCycleResizeMode) { Text(text = "Экран: ${model.resizeMode.label}") }
    }
    item(key = "hud_audio_only", contentType = "hud_btn") {
        Button(onClick = controller::toggleAudioOnly) {
            Text(text = if (model.playerState.isAudioOnly) "Режим: Радио" else "Только звук")
        }
    }
    item(key = "hud_hide", contentType = "hud_btn") { Button(onClick = onHideControls) { Text(text = "Скрыть HUD") } }
    item(key = "hud_exit", contentType = "hud_btn") { Button(onClick = callbacks.onClose) { Text(text = "Выход") } }
}

@Composable
private fun SleepTimerHudButton(
    sleepDeadlineEpochMs: Long?,
    onCycleSleepTimer: () -> Unit,
) {
    val remainingSec = rememberSleepRemainingSeconds(sleepDeadlineEpochMs)
    val label = if (remainingSec > 0) formatSleepCountdown(remainingSec) else "Выкл"
    Button(onClick = onCycleSleepTimer) { Text(text = "Таймер сна: $label") }
}

internal fun mapChatDisplayModeLabel(mode: ChatDisplayMode): String = when (mode) {
    ChatDisplayMode.OVERLAY -> "Оверлей"
    ChatDisplayMode.FLOATING_OUTLINED -> "Контур"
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
