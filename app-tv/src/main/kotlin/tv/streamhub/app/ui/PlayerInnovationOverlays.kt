package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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
import tv.streamhub.core.domain.model.AdBreakBehavior
import tv.streamhub.core.domain.model.ChatPanelPosition
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.player.MultistreamLayoutMode
import tv.streamhub.core.player.StreamPlayerController

internal fun computePrimaryAudioVolume(
    hasSecondary: Boolean,
    primaryFocused: Boolean,
    isAdBreakActive: Boolean,
    adBreakBehavior: AdBreakBehavior,
    privateListeningActive: Boolean,
): Float {
    if (privateListeningActive) return 0f
    if (hasSecondary && !primaryFocused) return 0f
    if (!isAdBreakActive) return 1f
    return when {
        hasSecondary && adBreakBehavior != AdBreakBehavior.OFF -> 0f
        adBreakBehavior == AdBreakBehavior.MUTE ||
            adBreakBehavior == AdBreakBehavior.DIM_VIDEO_AND_MUTE ||
            adBreakBehavior == AdBreakBehavior.AUTO_SWITCH_MIRROR -> 0f
        adBreakBehavior == AdBreakBehavior.DIM_10_PERCENT -> 0.10f
        else -> 1f
    }
}

internal fun computeSecondaryHasAudio(
    privateListeningActive: Boolean,
    isAudioMix: Boolean,
    primaryAudioFocused: Boolean,
    isAdBreakActive: Boolean,
    adBreakBehavior: AdBreakBehavior,
): Boolean {
    if (privateListeningActive) return false
    val adOverride = isAdBreakActive && adBreakBehavior != AdBreakBehavior.OFF
    return isAudioMix || !primaryAudioFocused || adOverride
}

internal fun computeOverlayChatPlacement(
    controlsVisible: Boolean,
    isPipActive: Boolean,
    chatPosition: ChatPanelPosition = ChatPanelPosition.RIGHT,
): Triple<Alignment, androidx.compose.ui.unit.Dp, Float> {
    val isLeft = chatPosition == ChatPanelPosition.LEFT
    return when {
        controlsVisible -> Triple(if (isLeft) Alignment.TopStart else Alignment.TopEnd, 188.dp, 0.52f)
        isPipActive -> Triple(if (isLeft) Alignment.BottomStart else Alignment.BottomEnd, 24.dp, 0.52f)
        else -> Triple(if (isLeft) Alignment.CenterStart else Alignment.CenterEnd, 0.dp, 0.75f)
    }
}

@Composable
internal fun AdBreakAutoShieldAndCurtain(
    controlsModel: PlayerControlsModel,
    onSwitchToMirror: (StreamInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!controlsModel.playerState.isAdBreakActive || controlsModel.secondaryPlayback != null) return
    val mirror = controlsModel.playback.crossPlatformMirror
        ?.takeIf { controlsModel.playback.hybridOriginalVideoChannel == null }
    val behavior = controlsModel.adBreakBehavior
    val autoSwitch = behavior == AdBreakBehavior.AUTO_SWITCH_MIRROR && mirror != null
    LaunchedEffect(autoSwitch, mirror?.channel?.compositeKey) {
        if (autoSwitch && mirror != null) {
            onSwitchToMirror(mirror)
        }
    }
    if (behavior == AdBreakBehavior.DIM_VIDEO_AND_MUTE || behavior == AdBreakBehavior.AUTO_SWITCH_MIRROR) {
        AdBreakNightCurtainOverlay(
            platformName = controlsModel.playback.channel.platform.displayName,
            remainingSec = controlsModel.playerState.adBreakRemainingSec,
            mirror = mirror,
            onSwitchToMirror = onSwitchToMirror,
            modifier = modifier,
        )
    }
}

@Composable
internal fun AdBreakNightCurtainOverlay(
    platformName: String,
    remainingSec: Int,
    mirror: StreamInfo?,
    onSwitchToMirror: (StreamInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    val timerLabel = if (remainingSec > 0) " (~${remainingSec}с)" else ""
    Box(
        modifier = modifier.background(Color(0xCC0D1117)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .background(Color(0xE6161B22), RoundedCornerShape(14.dp))
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "🌙 Реклама $platformName$timerLabel",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Звук выключен • экран затемнён • эфир вернётся автоматически",
                color = Color(0xFFB4C0CE),
                fontSize = 14.sp,
            )
            if (mirror != null) {
                Button(onClick = { onSwitchToMirror(mirror) }) {
                    Text(
                        text = "⚡ Перейти на ${mirror.channel.platform.displayName} (без рекламы / 2K) + чат Twitch",
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerTopCenterBanner(
    controlsModel: PlayerControlsModel,
    modifier: Modifier = Modifier,
) {
    val raid = controlsModel.activeRaidAlert
    val mirror = controlsModel.playback.crossPlatformMirror
        ?.takeIf { controlsModel.playback.hybridOriginalVideoChannel == null }
    when {
        raid != null -> RaidRadarBanner(raid = raid, modifier = modifier)
        controlsModel.playerState.isAdBreakActive && controlsModel.adBreakBehavior != AdBreakBehavior.OFF -> {
            val remSec = controlsModel.playerState.adBreakRemainingSec
            val timerSuffix = if (remSec > 0) " (~${remSec}с)" else ""
            val platformName = controlsModel.playback.channel.platform.displayName
            val mirrorHint = mirror?.let { " • OK → ${it.channel.platform.shortBadge} без рекламы" }.orEmpty()
            val adText = when {
                controlsModel.secondaryPlayback != null ->
                    "🔇 Рекламная пауза$timerSuffix • звук на 2-м окне"
                controlsModel.adBreakBehavior == AdBreakBehavior.AUTO_SWITCH_MIRROR ->
                    "⚡ Авто-щит: реклама $platformName$timerSuffix$mirrorHint"
                controlsModel.adBreakBehavior == AdBreakBehavior.DIM_VIDEO_AND_MUTE ->
                    "🌙 Ночная шторка: реклама $platformName$timerSuffix$mirrorHint"
                controlsModel.adBreakBehavior == AdBreakBehavior.MUTE ->
                    "🔇 Рекламная пауза $platformName$timerSuffix • звук выключен$mirrorHint"
                else ->
                    "🔉 Рекламная пауза $platformName$timerSuffix • громкость 10%$mirrorHint"
            }
            PlayerStatusBadge(text = adText, modifier = modifier)
        }
        controlsModel.privateListeningActive ->
            PlayerStatusBadge(text = "🎧 Ночной режим • 24 кГц ADPCM в телефон", modifier = modifier)
        controlsModel.toastMessage != null -> PlayerStatusBadge(text = controlsModel.toastMessage, modifier = modifier)
    }
}

@Composable
internal fun PlayerSubBarHost(
    model: PlayerControlsModel,
    controller: StreamPlayerController,
    primaryControlFocus: FocusRequester,
    callbacks: PlayerScreenCallbacks,
) {
    val dismiss = {
        model.onActiveSubBarChange(PlayerSubBar.NONE)
        runCatching { primaryControlFocus.requestFocus() }
        Unit
    }
    when (model.activeSubBar) {
        PlayerSubBar.NONE -> Unit
        PlayerSubBar.QUALITY_PICKER -> QualityPickerBar(
            playerState = model.playerState,
            onSelectQuality = controller::selectQuality,
            onSelectSourceIndex = controller::selectSourceIndex,
            onDismiss = dismiss,
        )
        PlayerSubBar.CHANNEL_SWITCHER -> PlayerChannelSwitcherBar(
            favoriteLiveStreams = model.favoriteLiveStreams,
            watchHistory = model.watchHistory,
            liveStreams = model.multistreamCandidates,
            activeCompositeKey = model.playback.channel.compositeKey,
            onSelectStream = { stream ->
                callbacks.onOpenChannelFromDrawer(stream)
                dismiss()
            },
            onDismiss = dismiss,
        )
        PlayerSubBar.QUICK_REACTIONS -> QuickReactionBar(
            emoteCodes = model.quickReactionEmoteCodes,
            onSendReaction = { reaction ->
                callbacks.onSendQuickReaction(reaction)
                dismiss()
            },
            onDismiss = dismiss,
        )
        PlayerSubBar.SECONDARY_PICKER -> SecondaryStreamPickerBar(
            candidates = model.multistreamCandidates,
            primaryCompositeKey = model.playback.channel.compositeKey,
            onPick = { stream ->
                callbacks.onOpenSecondaryStream(stream)
                dismiss()
            },
            onDismiss = dismiss,
        )
        PlayerSubBar.HYPE_RADAR -> HypeMomentsRadarBar(
            moments = model.liveHypeMoments,
            onJumpToMoment = { moment ->
                val ageMs = (System.currentTimeMillis() - moment.timestampEpochMs).coerceAtLeast(5_000L)
                val targetRewindMs = (ageMs + 15_000L).coerceIn(15_000L, 10 * 60_000L)
                if (!controller.seekByMs(-targetRewindMs, fromLiveEdge = true)) {
                    controller.rewindLive30s()
                }
                dismiss()
            },
            onDismiss = dismiss,
        )
        PlayerSubBar.TOURNAMENT_CASTS -> TournamentCastsSubBarHost(
            model = model,
            callbacks = callbacks,
            onDismiss = dismiss,
        )
    }
}

@Composable
private fun TournamentCastsSubBarHost(
    model: PlayerControlsModel,
    callbacks: PlayerScreenCallbacks,
    onDismiss: () -> Unit,
) {
    val matches = remember(
        model.playback.channel.compositeKey,
        model.playback.categoryName,
        model.playback.title,
        model.multistreamCandidates,
    ) {
        TournamentStreamMatcher.findMatchingCasts(
            primaryCompositeKey = model.playback.channel.compositeKey,
            primaryCategory = model.playback.categoryName,
            primaryTitle = model.playback.title,
            candidates = model.multistreamCandidates,
        )
    }
    TournamentCastsBar(
        matches = matches,
        onOpenSplitOrPip = { stream ->
            model.multistream.onSelectLayoutMode(MultistreamLayoutMode.SPLIT_50_50)
            callbacks.onOpenSecondaryStream(stream)
            onDismiss()
        },
        onOpenAudioMix = { stream ->
            model.multistream.onSelectLayoutMode(MultistreamLayoutMode.AUDIO_MIX)
            callbacks.onOpenSecondaryStream(stream)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}

@Composable
internal fun HypeMomentsRadarBar(
    moments: List<HypeMoment>,
    onJumpToMoment: (HypeMoment) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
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
            text = if (moments.isEmpty()) {
                "🔥 Радар хайлайтов активен — ждём всплеск эмоций в чате"
            } else {
                "🔥 Что я пропустил? Нажмите OK — отмотаем за 15с до пика"
            },
            color = Color(0xFFFFB74D),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(moments.size) { index ->
                val moment = moments[index]
                val ageSec = ((System.currentTimeMillis() - moment.timestampEpochMs) / 1_000L).coerceAtLeast(1L)
                val ageLabel = if (ageSec >= 60L) "${ageSec / 60L}м назад" else "${ageSec}с назад"
                val btnMod = if (index == 0) Modifier.focusRequester(initialFocus) else Modifier
                Button(
                    onClick = { onJumpToMoment(moment) },
                    modifier = btnMod,
                ) {
                    Text(text = "⚡ $ageLabel • ${moment.topToken} (${moment.messageCount})")
                }
            }
            item {
                val closeMod = if (moments.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                Button(onClick = onDismiss, modifier = closeMod) {
                    Text(text = "Закрыть")
                }
            }
        }
    }
}

@Composable
internal fun TournamentCastsBar(
    matches: List<TournamentCastMatch>,
    onOpenSplitOrPip: (StreamInfo) -> Unit,
    onOpenAudioMix: (StreamInfo) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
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
            text = if (matches.isEmpty()) {
                "🏆 Параллельные касты этого матча на VK / Twitch / Kick не найдены"
            } else {
                "🏆 Турнирный Комбайн • Альтернативные касты (Видео здесь + Звук оттуда или 2 окна)"
            },
            color = Color(0xFF90CAF9),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(matches.size) { index ->
                val match = matches[index]
                val s = match.stream
                val tagSuffix = match.sharedTags.take(2).joinToString("/").let {
                    if (it.isNotEmpty()) " • $it" else ""
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val audioMod = if (index == 0) Modifier.focusRequester(initialFocus) else Modifier
                    Button(
                        onClick = { onOpenAudioMix(s) },
                        modifier = audioMod,
                    ) {
                        Text(text = "🎧 Звук: ${s.channel.platform.shortBadge} ${s.channel.displayName}$tagSuffix")
                    }
                    Button(onClick = { onOpenSplitOrPip(s) }) {
                        Text(text = "2 окна")
                    }
                }
            }
            item {
                val closeMod = if (matches.isEmpty()) Modifier.focusRequester(initialFocus) else Modifier
                Button(onClick = onDismiss, modifier = closeMod) {
                    Text(text = "Закрыть")
                }
            }
        }
    }
}

@Composable
internal fun VodHypeHeatmapStrip(
    buckets: List<Float>,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(22.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        buckets.forEach { intensity ->
            val clamped = intensity.coerceIn(0.08f, 1f)
            val barColor = when {
                clamped >= 0.70f -> Color(0xFFFF6D00)
                clamped >= 0.45f -> Color(0xFFFFB74D)
                else -> Color(0x55FFB74D)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(clamped)
                    .background(barColor, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)),
            )
        }
    }
}
