package tv.streamhub.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import java.io.File
import tv.streamhub.app.system.OtaReleaseInfo
import tv.streamhub.app.system.OtaUpdateUiState
import tv.streamhub.core.domain.model.AdBreakBehavior
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.DnsOverHttpsMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode
import tv.streamhub.feature.companion.CompanionServerState

private val QuickSearchPresets = listOf("Dota", "CS2", "Tarkov", "Танки", "GTA")

internal data class SearchCallbacks(
    val onQueryChange: (String) -> Unit,
    val onSubmitSearch: (String) -> Unit,
    val onSelectPlatform: (Platform?) -> Unit,
    val onOpenChannel: (Channel) -> Unit,
    val onOpenChannelProfile: (Channel) -> Unit = {},
    val onToggleFavorite: (Channel) -> Unit,
    val onOpenSettings: () -> Unit,
)

@Composable
internal fun SearchScreen(
    search: SearchUiState,
    favoriteKeys: Set<String>,
    callbacks: SearchCallbacks,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader(
            title = "Поиск каналов и трансляций",
            subtitle = "Введите запрос, выберите тег с D-Pad или отправьте с телефона по QR",
        )

        SearchInputRow(
            query = search.query,
            isSearching = search.isSearching,
            onQueryChange = callbacks.onQueryChange,
            onSubmit = { callbacks.onSubmitSearch(search.query) },
            onOpenSettings = callbacks.onOpenSettings,
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(QuickSearchPresets, key = { it }, contentType = { "preset_chip" }) { preset ->
                Button(onClick = { callbacks.onSubmitSearch(preset) }) {
                    Text(text = preset)
                }
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "search_plat_all", contentType = "platform_chip") {
                Button(onClick = { callbacks.onSelectPlatform(null) }) {
                    Text(text = if (search.selectedPlatform == null) "• Все" else "Все")
                }
            }
            items(Platform.entries, key = { it.name }, contentType = { "platform_chip" }) { platform ->
                Button(onClick = { callbacks.onSelectPlatform(platform) }) {
                    val mark = if (search.selectedPlatform == platform) "• " else ""
                    Text(text = "$mark${platform.shortBadge}")
                }
            }
        }

        SearchResultsContent(
            search = search,
            favoriteKeys = favoriteKeys,
            onOpenChannel = callbacks.onOpenChannel,
            onOpenChannelProfile = callbacks.onOpenChannelProfile,
            onToggleFavorite = callbacks.onToggleFavorite,
        )
    }
}

@Composable
private fun SearchInputRow(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SearchQueryFieldBox(
            query = query,
            onQueryChange = onQueryChange,
            onSubmit = onSubmit,
            modifier = Modifier.weight(1f),
        )
        Button(onClick = onSubmit) {
            Text(text = if (isSearching) "Поиск..." else "Найти")
        }
        Button(onClick = onOpenSettings) {
            Text(text = "QR-Поиск с телефона")
        }
    }
}

@Composable
private fun SearchQueryFieldBox(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isEditing by remember { mutableStateOf(false) }
    var isCardFocused by remember { mutableStateOf(false) }
    val textFieldFocus = remember { FocusRequester() }
    val cardFocus = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    BackHandler(enabled = isEditing) {
        isEditing = false
        keyboardController?.hide()
        runCatching { cardFocus.requestFocus() }
    }
    LaunchedEffect(isEditing) {
        if (isEditing) {
            runCatching { textFieldFocus.requestFocus() }
            keyboardController?.show()
        }
    }

    val borderColor = if (isEditing || isCardFocused) MaterialTheme.colorScheme.primary else Color.Transparent
    val cardModifier = if (!isEditing) {
        Modifier
            .focusRequester(cardFocus)
            .onFocusChanged { isCardFocused = it.isFocused }
            .focusable()
            .clickable { isEditing = true }
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
            .border(width = 2.dp, color = borderColor, shape = RoundedCornerShape(10.dp))
            .then(cardModifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (isEditing) {
            SearchBasicTextInput(
                query = query,
                textFieldFocus = textFieldFocus,
                onQueryChange = onQueryChange,
                onSearchSubmit = {
                    isEditing = false
                    keyboardController?.hide()
                    onSubmit()
                    runCatching { cardFocus.requestFocus() }
                },
            )
        } else {
            Text(
                text = query.ifBlank { "Нажмите OK для ввода запроса (VK / Twitch / Kick)..." },
                color = if (query.isBlank()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                fontSize = 15.sp,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SearchBasicTextInput(
    query: String,
    textFieldFocus: FocusRequester,
    onQueryChange: (String) -> Unit,
    onSearchSubmit: () -> Unit,
) {
    if (query.isEmpty()) {
        Text(
            text = "Введите ник стримера или игру...",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 15.sp,
        )
    }
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(textFieldFocus),
    )
}

@Composable
private fun SearchResultsContent(
    search: SearchUiState,
    favoriteKeys: Set<String>,
    onOpenChannel: (Channel) -> Unit,
    onOpenChannelProfile: (Channel) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
) {
    when {
        search.isSearching && search.results.isEmpty() -> {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                TvLoadingBadge(text = "Поиск по VK Видео Live, Twitch и Kick...")
                TvSkeletonCardRow(count = 3, cardWidth = 280.dp, thumbnailHeight = 110.dp)
            }
        }

        search.errorMessage != null -> {
            EmptyStateTvCard(
                title = "Ошибка поиска",
                description = search.errorMessage,
                badgeText = "ERROR",
                badgeColor = Color(0xFFE53935),
                onClick = {},
            )
        }

        search.results.isEmpty() -> {
            EmptyStateTvCard(
                title = if (search.query.isBlank()) "Готов к поиску" else "Ничего не найдено",
                description = "Выберите тег выше (например, Dota или Tarkov), " +
                    "чтобы увидеть живые каналы VK / Twitch / Kick.",
                badgeText = search.selectedPlatform?.shortBadge ?: "ALL",
                badgeColor = Color(search.selectedPlatform?.accentColorHex ?: Platform.VK_VIDEO.accentColorHex),
                onClick = {},
            )
        }

        else -> {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(search.results, key = { it.compositeKey }, contentType = { "search_card" }) { channel ->
                    SearchResultCard(
                        channel = channel,
                        isFavorite = channel.compositeKey in favoriteKeys,
                        onOpen = { onOpenChannel(channel) },
                        onOpenProfile = { onOpenChannelProfile(channel) },
                        onToggleFavorite = { onToggleFavorite(channel) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultCard(
    channel: Channel,
    isFavorite: Boolean,
    onOpen: () -> Unit,
    onOpenProfile: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface),
    ) {
        SearchCardThumbnail(channel = channel)
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SearchCardChannelIdentity(channel = channel)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpen) {
                    Text(text = if (channel.isLive) "Эфир" else "Открыть")
                }
                Button(onClick = onOpenProfile) {
                    Text(text = "Канал")
                }
                Button(onClick = onToggleFavorite) {
                    Text(text = if (isFavorite) "★" else "☆")
                }
            }
        }
    }
}

@Composable
private fun SearchCardThumbnail(channel: Channel) {
    val accent = Color(channel.platform.accentColorHex)
    val imageUrl = channel.previewImageUrl?.takeIf { it.isNotBlank() }
    val avatarFallback = channel.avatarUrl?.takeIf { it.isNotBlank() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(118.dp)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF1A2230), accent.copy(alpha = 0.28f), Color(0xFF141B26)),
                ),
            ),
    ) {
        if (imageUrl != null) {
            SearchCoilImage(
                url = imageUrl,
                contentDescription = channel.displayName,
                targetWidthDp = 320,
                targetHeightDp = 118,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (avatarFallback != null) {
            SearchCoilImage(
                url = avatarFallback,
                contentDescription = channel.displayName,
                targetWidthDp = 96,
                targetHeightDp = 96,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(72.dp)
                    .align(Alignment.Center)
                    .clip(CircleShape)
                    .border(2.dp, accent.copy(alpha = 0.7f), CircleShape),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopStart)
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlatformBadgeChip(text = channel.platform.shortBadge, accentColor = accent)
            PlatformBadgeChip(
                text = if (channel.isLive) "LIVE" else "OFFLINE",
                accentColor = if (channel.isLive) Color(0xFFE53935) else Color(0xFF58657A),
                textColor = Color.White,
            )
        }
    }
}

@Composable
private fun SearchCardChannelIdentity(channel: Channel) {
    val avatar = channel.avatarUrl?.takeIf { it.isNotBlank() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (avatar != null) {
            SearchCoilImage(
                url = avatar,
                contentDescription = channel.displayName,
                targetWidthDp = 40,
                targetHeightDp = 40,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1F2733)),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = channel.displayName,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "@${channel.slug}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SearchCoilImage(
    url: String,
    contentDescription: String,
    targetWidthDp: Int,
    targetHeightDp: Int,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val widthPx = remember(density, targetWidthDp) {
        with(density) { targetWidthDp.dp.roundToPx() }.coerceIn(64, SEARCH_IMG_MAX_WIDTH_PX)
    }
    val heightPx = remember(density, targetHeightDp) {
        with(density) { targetHeightDp.dp.roundToPx() }.coerceIn(64, SEARCH_IMG_MAX_HEIGHT_PX)
    }
    val request = remember(url, widthPx, heightPx) {
        ImageRequest.Builder(context)
            .data(url)
            .size(widthPx, heightPx)
            .precision(Precision.INEXACT)
            .allowHardware(true)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = contentDescription,
        contentScale = contentScale,
        modifier = modifier,
    )
}

private const val SEARCH_IMG_MAX_WIDTH_PX = 640
private const val SEARCH_IMG_MAX_HEIGHT_PX = 360

internal data class SettingsCallbacks(
    val onCycleEmoteMode: () -> Unit,
    val onCycleBufferProfile: () -> Unit,
    val onCycleChatDisplayMode: () -> Unit,
    val onCycleChatOpacity: () -> Unit,
    val onCycleChatFontScale: () -> Unit,
    val onToggleStatsForNerds: () -> Unit,
    val onToggleAutoFrameRate: () -> Unit,
    val onToggleTunneledPlayback: () -> Unit,
    val onCycleVideoRenderSurfaceMode: () -> Unit = {},
    val onCycleAudioBoost: () -> Unit,
    val onToggleClockOverlay: () -> Unit,
    val onToggleHideChatBots: () -> Unit,
    val onToggleHideChatCommands: () -> Unit,
    val onCycleDnsMode: () -> Unit,
    val onCycleAdBreakBehavior: () -> Unit = {},
    val onClearCustomHlsRelay: () -> Unit = {},
    val onToggleSpoilerFreeVod: () -> Unit = {},
    val onCycleFamilyProfile: () -> Unit = {},
    val onToggleCompanionServer: () -> Unit,
    val onCheckOtaUpdate: () -> Unit,
    val onDownloadOtaUpdate: (OtaReleaseInfo) -> Unit,
    val onInstallOtaApk: (File) -> Unit,
)

@Composable
internal fun SettingsScreen(
    settings: AppSettings,
    companion: CompanionServerState,
    otaState: OtaUpdateUiState,
    currentVersionName: String,
    callbacks: SettingsCallbacks,
    oauthState: TwitchOAuthUiState = TwitchOAuthUiState.Idle,
    savedTwitchUsername: String? = null,
    savedKickUsername: String? = null,
    savedVkUsername: String? = null,
    oauthCallbacks: OAuthLoginCallbacks = OAuthLoginCallbacks(),
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "settings_header", contentType = "settings_header") {
            SectionHeader(
                title = "Настройки ТВ-хаба (DataStore)",
                subtitle = "Изменения сохраняются локально и оптимизированы под ТВ-приставки (1.5–2 ГБ ОЗУ)",
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
        item(key = "settings_companion", contentType = "settings_card") {
            QrCompanionCard(
                companion = companion,
                onToggle = callbacks.onToggleCompanionServer,
            )
        }
        item(key = "settings_twitch_oauth", contentType = "settings_card") {
            OAuthLoginCard(
                oauthState = oauthState,
                savedTwitchUsername = savedTwitchUsername,
                savedKickUsername = savedKickUsername,
                savedVkUsername = savedVkUsername,
                callbacks = oauthCallbacks,
            )
        }
        settingsOptionItems(settings = settings, callbacks = callbacks)
        item(key = "settings_ota", contentType = "settings_card") {
            OtaUpdateCard(
                otaState = otaState,
                currentVersionName = currentVersionName,
                onCheck = callbacks.onCheckOtaUpdate,
                onDownload = callbacks.onDownloadOtaUpdate,
                onInstall = callbacks.onInstallOtaApk,
            )
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.settingsOptionItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    chatAndEmoteSettingItems(settings = settings, callbacks = callbacks)
    playerAndSystemSettingItems(settings = settings, callbacks = callbacks)
    networkAndAdSettingItems(settings = settings, callbacks = callbacks)
    item(key = "set_spoiler_free", contentType = "setting_item") {
        SettingActionCard(
            title = "Анти-спойлер для записей турниров (VOD)",
            value = if (settings.spoilerFreeVodMode) "Включён (счёт, превью и длина скрыты)" else "Выключен",
            onClick = callbacks.onToggleSpoilerFreeVod,
        )
    }
    item(key = "set_family_profile", contentType = "setting_item") {
        val profileLabel = when (settings.activeProfileId) {
            "kids" -> "🧒 Детский (без чата и 18+/казино)"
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

private fun androidx.compose.foundation.lazy.LazyListScope.chatAndEmoteSettingItems(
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
                ChatDisplayMode.SIDEBAR -> "Боковая панель"
                ChatDisplayMode.HIDDEN -> "Скрыт"
            },
            onClick = callbacks.onCycleChatDisplayMode,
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

private fun androidx.compose.foundation.lazy.LazyListScope.playerAndSystemSettingItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    item(key = "set_buffer_profile", contentType = "setting_item") {
        SettingActionCard(
            title = "Профиль буфера ExoPlayer (Media3)",
            value = when (settings.bufferProfile) {
                PlayerBufferProfile.LOW_RAM_1_5GB -> "Слабая приставка (1.5–2 ГБ ОЗУ)"
                PlayerBufferProfile.BALANCED -> "Сбалансированный"
                PlayerBufferProfile.LOW_LATENCY -> "Минимальная задержка"
            },
            onClick = callbacks.onCycleBufferProfile,
        )
    }
    item(key = "set_stats_nerds", contentType = "setting_item") {
        SettingActionCard(
            title = "Статистика кадров (Stats for Nerds)",
            value = if (settings.showStatsForNerds) "Включена" else "Выключена",
            onClick = callbacks.onToggleStatsForNerds,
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
            title = "Усиление громкости (LoudnessEnhancer)",
            value = if (settings.audioBoostDb > 0) "+${settings.audioBoostDb} дБ" else "Выключено (0 дБ)",
            onClick = callbacks.onCycleAudioBoost,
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
    item(key = "set_tunneled", contentType = "setting_item") {
        SettingActionCard(
            title = "Туннельный вывод видео (Tunneled Playback)",
            value = if (settings.tunneledPlaybackEnabled) "Включён (экономия CPU / 4K)" else "Выключен (совместимость)",
            onClick = callbacks.onToggleTunneledPlayback,
        )
    }
    item(key = "set_clock_overlay", contentType = "setting_item") {
        SettingActionCard(
            title = "Часы поверх видеоплеера",
            value = if (settings.showClockOverlay) "Включены" else "Выключены",
            onClick = callbacks.onToggleClockOverlay,
        )
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.networkAndAdSettingItems(
    settings: AppSettings,
    callbacks: SettingsCallbacks,
) {
    item(key = "set_doh", contentType = "setting_item") {
        SettingActionCard(
            title = "DNS-over-HTTPS (DoH)",
            value = when (settings.dnsOverHttpsMode) {
                DnsOverHttpsMode.SYSTEM -> "Системный DNS"
                DnsOverHttpsMode.CLOUDFLARE -> "Cloudflare (1.1.1.1)"
                DnsOverHttpsMode.GOOGLE -> "Google (8.8.8.8)"
            },
            onClick = callbacks.onCycleDnsMode,
        )
    }
    item(key = "set_ad_break", contentType = "setting_item") {
        SettingActionCard(
            title = "Рекламные паузы в HLS (Auto-Mute / 2-е окно)",
            value = when (settings.adBreakBehavior) {
                AdBreakBehavior.DIM_10_PERCENT -> "Приглушать до 10% (2-е окно в Multistream)"
                AdBreakBehavior.MUTE -> "Выключать звук (Mute)"
                AdBreakBehavior.OFF -> "Без изменений"
            },
            onClick = callbacks.onCycleAdBreakBehavior,
        )
    }
    item(key = "set_hls_relay", contentType = "setting_item") {
        val relayLabel = settings.customHlsRelayUrl.trim().takeIf { it.isNotEmpty() }
            ?.let { "Активен (OK = сбросить): ${it.take(36)}" }
            ?: "Выключен (настраивается в QR-Компаньоне)"
        SettingActionCard(
            title = "Пользовательский HLS Relay / Proxy (BYO)",
            value = relayLabel,
            onClick = callbacks.onClearCustomHlsRelay,
        )
    }
}

private data class OtaCardPresentation(
    val statusText: String,
    val actionLabel: String,
    val isError: Boolean,
    val onAction: () -> Unit,
)

private fun buildOtaCardPresentation(
    otaState: OtaUpdateUiState,
    currentVersionName: String,
    onCheck: () -> Unit,
    onDownload: (OtaReleaseInfo) -> Unit,
    onInstall: (File) -> Unit,
): OtaCardPresentation = when (otaState) {
    OtaUpdateUiState.Idle -> OtaCardPresentation(
        statusText = "Текущая версия: v$currentVersionName • GitHub Releases (SHA-256)",
        actionLabel = "Проверить обновления",
        isError = false,
        onAction = onCheck,
    )
    OtaUpdateUiState.Checking -> OtaCardPresentation(
        statusText = "Проверка новых релизов на GitHub...",
        actionLabel = "Проверка...",
        isError = false,
        onAction = {},
    )
    is OtaUpdateUiState.UpToDate -> OtaCardPresentation(
        statusText = "Установлена актуальная версия v${otaState.currentVersion}",
        actionLabel = "Проверить обновления",
        isError = false,
        onAction = onCheck,
    )
    is OtaUpdateUiState.Available -> OtaCardPresentation(
        statusText = "Доступно обновление ${otaState.release.tagName} (${otaState.release.apkName})",
        actionLabel = "Скачать ${otaState.release.tagName}",
        isError = false,
        onAction = { onDownload(otaState.release) },
    )
    is OtaUpdateUiState.Downloading -> OtaCardPresentation(
        statusText = "Загрузка ${otaState.release.tagName}: ${otaState.progressPercent}%",
        actionLabel = "Загрузка ${otaState.progressPercent}%...",
        isError = false,
        onAction = {},
    )
    is OtaUpdateUiState.ReadyToInstall -> OtaCardPresentation(
        statusText = "APK ${otaState.release.tagName} проверен (SHA-256) и готов к установке",
        actionLabel = "Установить APK",
        isError = false,
        onAction = { onInstall(otaState.apkFile) },
    )
    is OtaUpdateUiState.Error -> OtaCardPresentation(
        statusText = otaState.message,
        actionLabel = "Повторить",
        isError = true,
        onAction = onCheck,
    )
}

@Composable
private fun OtaUpdateCard(
    otaState: OtaUpdateUiState,
    currentVersionName: String,
    onCheck: () -> Unit,
    onDownload: (OtaReleaseInfo) -> Unit,
    onInstall: (File) -> Unit,
) {
    val ui = buildOtaCardPresentation(otaState, currentVersionName, onCheck, onDownload, onInstall)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(20.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "Обновление приложения (GitHub OTA)",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = ui.statusText,
                color = if (ui.isError) Color(0xFFFF6B6B) else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(16.dp))
        Button(onClick = ui.onAction) {
            Text(text = ui.actionLabel)
        }
    }
}

@Composable
private fun QrCompanionCard(
    companion: CompanionServerState,
    onToggle: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "QR-Компаньон (управление со смартфона)",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Добавляйте каналы, ищите на ТВ и управляйте токенами по локальному Wi-Fi",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            Button(onClick = onToggle) {
                Text(text = if (companion.isRunning) "Остановить сервер" else "Запустить QR-компаньон")
            }
        }

        companion.errorMessage?.let { error ->
            Text(
                text = "Ошибка: $error",
                color = Color(0xFFFF6B6B),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        if (companion.isRunning) {
            QrCompanionRunningContent(companion = companion)
        }
    }
}

@Composable
private fun QrCompanionRunningContent(companion: CompanionServerState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        companion.qrMatrix?.let { matrix ->
            QrCodeView(matrix = matrix)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = companion.localUrl ?: "http://0.0.0.0:${companion.port}",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "PIN: ${companion.sessionPin}",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Подключено телефонов: ${companion.connectedClients}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
            )
            companion.lastEventMessage?.let { eventMsg ->
                Text(
                    text = "Последнее действие: $eventMsg",
                    color = Color(0xFF7EE787),
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SettingActionCard(
    title: String,
    value: String,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = value,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
