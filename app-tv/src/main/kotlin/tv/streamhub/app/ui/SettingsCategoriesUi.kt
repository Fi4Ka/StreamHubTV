package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.io.File
import tv.streamhub.app.system.OtaReleaseInfo
import tv.streamhub.app.system.OtaUpdateUiState
import tv.streamhub.core.domain.model.AdBreakBehavior
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatPanelPosition
import tv.streamhub.core.domain.model.DnsOverHttpsMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.HlsRelayScope
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.PreferredVideoQuality
import tv.streamhub.core.domain.model.VideoCodecPreference
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode
import tv.streamhub.feature.companion.CompanionServerState

internal enum class SettingsCategory(val title: String) {
    PLAYER("Плеер и 2K/4K"),
    CHAT("Чат и смайлы"),
    ACCOUNTS("Аккаунты и Компаньон"),
    NETWORK_OTA("Сеть, реклама и OTA"),
}

internal data class SettingsUiContext(
    val settings: AppSettings,
    val companion: CompanionServerState,
    val otaState: OtaUpdateUiState,
    val currentVersionName: String,
    val oauthState: TwitchOAuthUiState = TwitchOAuthUiState.Idle,
    val savedTwitchUsername: String? = null,
    val savedKickUsername: String? = null,
    val savedVkUsername: String? = null,
    val relayTestStatus: String? = null,
    val otaInstallFeedback: String? = null,
)

@Composable
internal fun CategorizedSettingsContent(
    uiContext: SettingsUiContext,
    callbacks: SettingsCallbacks,
    oauthCallbacks: OAuthLoginCallbacks,
) {
    var selectedCategory by remember { mutableStateOf(SettingsCategory.PLAYER) }
    val rightListState = rememberLazyListState()
    val hasOtaUpdate = uiContext.otaState is OtaUpdateUiState.Available ||
        uiContext.otaState is OtaUpdateUiState.ReadyToInstall

    LaunchedEffect(selectedCategory) {
        rightListState.scrollToItem(0)
    }
    val waitingForOAuthQr = uiContext.oauthState is TwitchOAuthUiState.WaitingForUser ||
        uiContext.oauthState is TwitchOAuthUiState.WaitingForDirectQr
    LaunchedEffect(uiContext.companion.isRunning, selectedCategory, waitingForOAuthQr) {
        if (selectedCategory == SettingsCategory.ACCOUNTS && uiContext.companion.isRunning && !waitingForOAuthQr) {
            rightListState.animateScrollToItem(0)
        }
    }
    LaunchedEffect(waitingForOAuthQr, selectedCategory) {
        if (selectedCategory == SettingsCategory.ACCOUNTS && waitingForOAuthQr) {
            rightListState.animateScrollToItem(1)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader(
            title = "Настройки StreamHub TV",
            subtitle = "Выберите раздел слева — все параметры сохраняются локально на ТВ",
        )
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SettingsCategoryRail(
                selected = selectedCategory,
                hasOtaUpdate = hasOtaUpdate,
                onSelect = { selectedCategory = it },
                modifier = Modifier
                    .width(236.dp)
                    .fillMaxHeight(),
            )
            LazyColumn(
                state = rightListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp, end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (selectedCategory) {
                    SettingsCategory.PLAYER -> playerCategoryItems(uiContext.settings, callbacks)
                    SettingsCategory.CHAT -> chatCategoryItems(uiContext.settings, callbacks)
                    SettingsCategory.ACCOUNTS -> accountsCategoryItems(uiContext, callbacks, oauthCallbacks)
                    SettingsCategory.NETWORK_OTA -> networkAndOtaCategoryItems(uiContext, callbacks)
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryRail(
    selected: SettingsCategory,
    hasOtaUpdate: Boolean,
    onSelect: (SettingsCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SettingsCategory.entries.forEach { category ->
            val isSelected = category == selected
            val prefix = if (isSelected) "• " else ""
            val badge = if (category == SettingsCategory.NETWORK_OTA && hasOtaUpdate) " ●" else ""
            Button(
                onClick = { onSelect(category) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "$prefix${category.title}$badge",
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun LazyListScope.playerCategoryItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    playerVideoQualityItems(settings = settings, callbacks = callbacks)
    playerHardwareItems(settings = settings, callbacks = callbacks)
}

private fun LazyListScope.playerVideoQualityItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    item(key = "set_pref_quality", contentType = "setting_item") {
        SettingActionCard(
            title = "Предпочтительное качество видео (2K / 4K)",
            value = formatPreferredQualityLabel(settings.preferredVideoQuality),
            onClick = callbacks.onCyclePreferredVideoQuality,
        )
    }
    item(key = "set_codec_pref", contentType = "setting_item") {
        SettingActionCard(
            title = "Видеокодеки Twitch (AV1 / HEVC / H.264)",
            value = when (settings.videoCodecPreference) {
                VideoCodecPreference.AUTO -> "Авто (аппаратные декодеры ТВ)"
                VideoCodecPreference.PREFER_HEVC_AV1 -> "Приоритет AV1 / HEVC (2K/4K)"
                VideoCodecPreference.H264_ONLY -> "Только H.264 (совместимость)"
            },
            onClick = callbacks.onCycleVideoCodecPreference,
        )
    }
    item(key = "set_buffer_profile", contentType = "setting_item") {
        SettingActionCard(
            title = "Профиль буфера плеера",
            value = when (settings.bufferProfile) {
                PlayerBufferProfile.LOW_RAM_1_5GB -> "Слабая приставка (1.5–2 ГБ ОЗУ)"
                PlayerBufferProfile.BALANCED -> "Сбалансированный (до 32 МБ)"
                PlayerBufferProfile.LOW_LATENCY -> "Минимальная задержка"
            },
            onClick = callbacks.onCycleBufferProfile,
        )
    }
    item(key = "set_video_surface", contentType = "setting_item") {
        SettingActionCard(
            title = "Режим видеовывода (если серый/чёрный экран)",
            value = when (settings.videoRenderSurfaceMode) {
                VideoRenderSurfaceMode.AUTO -> "Авто (SberBox / Android ≤ 9 → TextureView)"
                VideoRenderSurfaceMode.TEXTURE_VIEW -> "TextureView (совместимый режим)"
                VideoRenderSurfaceMode.SURFACE_VIEW -> "SurfaceView (стандартный)"
            },
            onClick = callbacks.onCycleVideoRenderSurfaceMode,
        )
    }
}

private fun LazyListScope.playerHardwareItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    item(key = "set_tunneled", contentType = "setting_item") {
        SettingActionCard(
            title = "Туннельный вывод видео (Tunneled Playback)",
            value = if (settings.tunneledPlaybackEnabled) "Включён (экономия CPU / 4K)" else "Выключен (совместимость)",
            onClick = callbacks.onToggleTunneledPlayback,
        )
    }
    item(key = "set_pip_home", contentType = "setting_item") {
        SettingActionCard(
            title = "Картинка-в-картинке (PiP) по кнопке Home",
            value = if (settings.pipOnHomeEnabled) "Включена (Android 8+)" else "Выключена",
            onClick = callbacks.onTogglePipOnHome,
        )
    }
    item(key = "set_hud_auto_hide", contentType = "setting_item") {
        val label = if (settings.hudAutoHideSeconds <= 0) {
            "Не скрывать (кнопкой Назад)"
        } else {
            "${settings.hudAutoHideSeconds} сек"
        }
        SettingActionCard(
            title = "Автоскрытие интерфейса плеера",
            value = label,
            onClick = callbacks.onCycleHudAutoHideSeconds,
        )
    }
    item(key = "set_afr", contentType = "setting_item") {
        SettingActionCard(
            title = "Автофреймрейт (AFR)",
            value = if (settings.autoFrameRateEnabled) "Включён (подстройка Гц ТВ)" else "Выключен",
            onClick = callbacks.onToggleAutoFrameRate,
        )
    }
    item(key = "set_audio_boost", contentType = "setting_item") {
        SettingActionCard(
            title = "Усиление громкости",
            value = if (settings.audioBoostDb > 0) "+${settings.audioBoostDb} дБ" else "Выключено (0 дБ)",
            onClick = callbacks.onCycleAudioBoost,
        )
    }
    item(key = "set_stats_nerds", contentType = "setting_item") {
        SettingActionCard(
            title = "Статистика кадров (Stats for Nerds)",
            value = if (settings.showStatsForNerds) "Включена" else "Выключена",
            onClick = callbacks.onToggleStatsForNerds,
        )
    }
    item(key = "set_clock_overlay", contentType = "setting_item") {
        SettingActionCard(
            title = "Часы поверх видеоплеера",
            value = if (settings.showClockOverlay) "Включены" else "Выключены",
            onClick = callbacks.onToggleClockOverlay,
        )
    }
    item(key = "set_spoiler_free", contentType = "setting_item") {
        SettingActionCard(
            title = "Анти-спойлер для записей турниров (VOD)",
            value = if (settings.spoilerFreeVodMode) "Включён (счёт, превью и длина скрыты)" else "Выключен",
            onClick = callbacks.onToggleSpoilerFreeVod,
        )
    }
}

private fun LazyListScope.chatCategoryItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    chatDisplayCategoryItems(settings, callbacks)
    chatFilterCategoryItems(settings, callbacks)
}

private fun LazyListScope.chatDisplayCategoryItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    item(key = "set_emote_mode", contentType = "setting_item") {
        SettingActionCard(
            title = "Режим смайлов 7TV / BTTV / FFZ",
            value = when (settings.emotePerformanceMode) {
                EmotePerformanceMode.ANIMATED -> "Анимированные (WebP / GIF)"
                EmotePerformanceMode.STATIC -> "Статичные (экономия ОЗУ/CPU)"
                EmotePerformanceMode.DISABLED -> "Отключены"
            },
            onClick = callbacks.onCycleEmoteMode,
        )
    }
    item(key = "set_chat_mode", contentType = "setting_item") {
        SettingActionCard(
            title = "Режим отображения чата",
            value = when (settings.chatDisplayMode) {
                ChatDisplayMode.OVERLAY -> "Оверлей"
                ChatDisplayMode.FLOATING_OUTLINED -> "Парящий (только текст)"
                ChatDisplayMode.SIDEBAR -> "Боковая панель"
                ChatDisplayMode.HIDDEN -> "Скрыт"
            },
            onClick = callbacks.onCycleChatDisplayMode,
        )
    }
    item(key = "set_floating_fade", contentType = "setting_item") {
        SettingActionCard(
            title = "Авто-скрытие парящего чата в тишине (15с)",
            value = if (settings.floatingChatAutoFade) "Включено" else "Выключено",
            onClick = callbacks.onToggleFloatingChatAutoFade,
        )
    }
    item(key = "set_chat_position", contentType = "setting_item") {
        SettingActionCard(
            title = "Позиция панели чата",
            value = if (settings.chatPosition == ChatPanelPosition.LEFT) "Слева" else "Справа",
            onClick = callbacks.onCycleChatPosition,
        )
    }
}

private fun LazyListScope.chatFilterCategoryItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    item(key = "set_chat_width", contentType = "setting_item") {
        val widthLabel = when (settings.chatWidthDp) {
            300 -> "Компактный (300 dp)"
            440 -> "Широкий (440 dp)"
            else -> "Стандартный (${settings.chatWidthDp} dp)"
        }
        SettingActionCard(
            title = "Ширина панели чата",
            value = widthLabel,
            onClick = callbacks.onCycleChatWidthDp,
        )
    }
    item(key = "set_chat_opacity", contentType = "setting_item") {
        SettingActionCard(
            title = "Прозрачность чата",
            value = "${(settings.chatOverlayOpacity * 100).toInt()}%",
            onClick = callbacks.onCycleChatOpacity,
        )
    }
    item(key = "set_chat_font", contentType = "setting_item") {
        SettingActionCard(
            title = "Размер шрифта чата",
            value = "${(settings.chatFontScale * 100).toInt()}%",
            onClick = callbacks.onCycleChatFontScale,
        )
    }
    item(key = "set_hide_bots", contentType = "setting_item") {
        SettingActionCard(
            title = "Скрывать ботов в чате (Nightbot / StreamElements)",
            value = if (settings.hideChatBots) "Включено" else "Выключено",
            onClick = callbacks.onToggleHideChatBots,
        )
    }
    item(key = "set_hide_cmds", contentType = "setting_item") {
        SettingActionCard(
            title = "Скрывать !команды в чате",
            value = if (settings.hideChatCommands) "Включено" else "Выключено",
            onClick = callbacks.onToggleHideChatCommands,
        )
    }
}

private fun LazyListScope.accountsCategoryItems(
    uiContext: SettingsUiContext,
    callbacks: SettingsCallbacks,
    oauthCallbacks: OAuthLoginCallbacks,
) {
    item(key = "settings_companion", contentType = "settings_card") {
        QrCompanionCard(
            companion = uiContext.companion,
            onToggle = callbacks.onToggleCompanionServer,
        )
    }
    item(key = "settings_twitch_oauth", contentType = "settings_card") {
        OAuthLoginCard(
            oauthState = uiContext.oauthState,
            savedTwitchUsername = uiContext.savedTwitchUsername,
            savedKickUsername = uiContext.savedKickUsername,
            savedVkUsername = uiContext.savedVkUsername,
            customTwitchClientIdConfigured = uiContext.settings.twitchOAuthClientId.isNotBlank(),
            callbacks = oauthCallbacks,
        )
    }
    item(key = "set_family_profile", contentType = "setting_item") {
        val profileLabel = when (uiContext.settings.activeProfileId) {
            "kids" -> "🧒 Детский (без чата и 18+/игр 18+)"
            "esports" -> "🏆 Киберспорт (отдельное избранное)"
            else -> "👤 Основной"
        }
        SettingActionCard(
            title = "Локальный профиль семьи (без аккаунта)",
            value = profileLabel,
            onClick = callbacks.onCycleFamilyProfile,
        )
    }
}

private fun LazyListScope.networkAndOtaCategoryItems(
    uiContext: SettingsUiContext,
    callbacks: SettingsCallbacks,
) {
    val settings = uiContext.settings
    item(key = "set_doh", contentType = "setting_item") {
        SettingActionCard(
            title = "DNS-over-HTTPS (DoH)",
            value = when (settings.dnsOverHttpsMode) {
                DnsOverHttpsMode.SYSTEM -> "Системный DNS"
                DnsOverHttpsMode.CLOUDFLARE -> "Cloudflare (1.1.1.1)"
                DnsOverHttpsMode.GOOGLE -> "Google (8.8.8.8)"
                DnsOverHttpsMode.QUAD9 -> "Quad9 (9.9.9.9)"
            },
            onClick = callbacks.onCycleDnsMode,
        )
    }
    item(key = "set_ad_break", contentType = "setting_item") {
        SettingActionCard(
            title = "Рекламные паузы Twitch (Авто-зеркало / Шторка / Mute)",
            value = when (settings.adBreakBehavior) {
                AdBreakBehavior.AUTO_SWITCH_MIRROR -> "⚡ Авто-зеркало VK/Kick + Шторка + Mute"
                AdBreakBehavior.DIM_10_PERCENT -> "Приглушать до 10% (2-е окно в Multistream)"
                AdBreakBehavior.MUTE -> "Выключать звук (Mute)"
                AdBreakBehavior.DIM_VIDEO_AND_MUTE -> "Ночная шторка + Mute + таймер"
                AdBreakBehavior.OFF -> "Без изменений"
            },
            onClick = callbacks.onCycleAdBreakBehavior,
        )
    }
    item(key = "set_hls_relay_card", contentType = "settings_card") {
        CustomHlsRelayCard(
            settings = settings,
            testStatus = uiContext.relayTestStatus,
            onCycleState = callbacks.onCycleCustomHlsRelayState,
            onTest = callbacks.onTestCustomHlsRelay,
            onResetUrl = callbacks.onClearCustomHlsRelay,
        )
    }
    item(key = "settings_ota", contentType = "settings_card") {
        OtaUpdateCard(
            otaState = uiContext.otaState,
            currentVersionName = uiContext.currentVersionName,
            installFeedback = uiContext.otaInstallFeedback,
            onCheck = callbacks.onCheckOtaUpdate,
            onDownload = callbacks.onDownloadOtaUpdate,
            onInstall = callbacks.onInstallOtaApk,
        )
    }
}

@Composable
private fun CustomHlsRelayCard(
    settings: AppSettings,
    testStatus: String?,
    onCycleState: () -> Unit,
    onTest: () -> Unit,
    onResetUrl: () -> Unit,
) {
    val cleanUrl = settings.customHlsRelayUrl.trim()
    val stateLabel = when {
        cleanUrl.isEmpty() -> "URL не задан"
        !settings.customHlsRelayEnabled -> "Выключен (URL сохранён)"
        settings.customHlsRelayScope == HlsRelayScope.TWITCH_ONLY -> "Вкл (Только Twitch)"
        else -> "Вкл (Все площадки)"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Пользовательский HLS Relay / Proxy (BYO)",
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = if (cleanUrl.isEmpty()) {
                "Задайте свой URL релея (например https://relay.host/playlist/{channel}.m3u8) в QR-Компаньоне. " +
                    "При сбое сработает авто-возврат."
            } else {
                "Статус: $stateLabel • ${cleanUrl.take(54)}"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!testStatus.isNullOrBlank()) {
            Text(
                text = testStatus,
                color = if (testStatus.startsWith("✓")) Color(0xFF7EE787) else Color(0xFFFFB74D),
                fontSize = 13.sp,
            )
        }
        if (cleanUrl.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onCycleState) {
                    Text(text = stateLabel)
                }
                Button(onClick = onTest) {
                    Text(text = "🔍 Проверить Relay")
                }
                Button(onClick = onResetUrl) {
                    Text(text = "Сбросить URL")
                }
            }
        }
    }
}

private fun formatPreferredQualityLabel(pref: PreferredVideoQuality): String = when (pref) {
    PreferredVideoQuality.AUTO -> "Авто (адаптивно)"
    PreferredVideoQuality.MAX_AVAILABLE -> "Максимум (4K / 2K)"
    PreferredVideoQuality.CAP_2160P -> "До 4K (2160p)"
    PreferredVideoQuality.CAP_1440P -> "До 2K (1440p)"
    PreferredVideoQuality.CAP_1080P -> "До 1080p"
    PreferredVideoQuality.CAP_720P -> "До 720p (экономия)"
}
