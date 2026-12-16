package tv.streamhub.app.ui

import android.os.Build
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.feature.companion.CompanionServerState

private val QuickSearchPresets = listOf("Dota", "CS2", "Tarkov", "Танки", "GTA")

internal data class SearchCallbacks(
    val onQueryChange: (String) -> Unit,
    val onSubmitSearch: (String) -> Unit,
    val onSelectPlatform: (Platform?) -> Unit,
    val onOpenChannel: (Channel) -> Unit,
    val onOpenChannelProfile: (Channel) -> Unit = {},
    val onToggleFavorite: (Channel) -> Unit,
    val onOpenCategory: (String) -> Unit = {},
    val onOpenSettings: () -> Unit,
)

@Composable
internal fun SearchScreen(
    search: SearchUiState,
    favoriteKeys: Set<String>,
    recentQueries: List<String> = emptyList(),
    liveCategoryTags: List<String> = emptyList(),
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
            onVoiceQuery = callbacks.onSubmitSearch,
            onOpenSettings = callbacks.onOpenSettings,
        )

        val matchingCategories = remember(search.query, liveCategoryTags, search.results) {
            findMatchingGameCategories(search.query, liveCategoryTags, search.results)
        }
        SearchMatchingCategoriesRow(
            categories = matchingCategories,
            onSelectCategory = callbacks.onOpenCategory,
        )

        val suggestionTags = remember(recentQueries, liveCategoryTags) {
            (recentQueries.take(6) + liveCategoryTags.take(6) + QuickSearchPresets)
                .distinctBy { it.lowercase() }
                .take(10)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(suggestionTags, key = { "tag_$it" }, contentType = { "preset_chip" }) { tag ->
                val isRecent = recentQueries.any { it.equals(tag, ignoreCase = true) }
                Button(onClick = { callbacks.onSubmitSearch(tag) }) {
                    Text(text = if (isRecent) "↺ $tag" else tag)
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
            recentQueries = recentQueries,
            liveCategoryTags = liveCategoryTags,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun SearchInputRow(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onVoiceQuery: (String) -> Unit,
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
        VoiceSearchActionButton(onRecognizedQuery = onVoiceQuery)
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
    recentQueries: List<String>,
    liveCategoryTags: List<String>,
    callbacks: SearchCallbacks,
) {
    val gridState = rememberLazyGridState()
    LaunchedEffect(search.selectedPlatform, search.query) {
        if (gridState.firstVisibleItemIndex > 0) {
            gridState.scrollToItem(0)
        }
    }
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
            val quickPicks = (liveCategoryTags.ifEmpty { QuickSearchPresets }).take(6)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                EmptyStateTvCard(
                    title = if (search.query.isBlank()) "Быстрый поиск без клавиатуры" else "Ничего не найдено",
                    description = if (recentQueries.isNotEmpty()) {
                        "Последние запросы доступны выше (↺) или выберите популярную игру прямо сейчас."
                    } else {
                        "Выберите популярную игру ниже или отправьте запрос с телефона через QR."
                    },
                    badgeText = search.selectedPlatform?.shortBadge ?: "ALL",
                    badgeColor = Color(search.selectedPlatform?.accentColorHex ?: Platform.VK_VIDEO.accentColorHex),
                    onClick = { quickPicks.firstOrNull()?.let(callbacks.onSubmitSearch) },
                )
                if (search.query.isBlank() && quickPicks.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(quickPicks, key = { "live_tag_$it" }, contentType = { "live_tag_chip" }) { tag ->
                            Button(onClick = { callbacks.onSubmitSearch(tag) }) {
                                Text(text = "🔥 $tag")
                            }
                        }
                    }
                }
            }
        }

        else -> {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(search.results, key = { it.compositeKey }, contentType = { "search_card" }) { channel ->
                    val openContextMenu = LocalOpenChannelContextMenu.current
                    SearchResultCard(
                        channel = channel,
                        isFavorite = channel.compositeKey in favoriteKeys,
                        onPrimaryClick = {
                            if (channel.isLive) {
                                callbacks.onOpenChannel(channel)
                            } else {
                                callbacks.onOpenChannelProfile(channel)
                            }
                        },
                        onOpenMenu = { openContextMenu(ChannelContextMenuTarget(channel = channel)) },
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
    onPrimaryClick: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    Card(
        onClick = onPrimaryClick,
        modifier = Modifier
            .fillMaxWidth()
            .tvContextMenuTrigger(onOpenMenu),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            SearchCardThumbnail(channel = channel, isFavorite = isFavorite)
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                SearchCardChannelIdentity(channel = channel)
                SearchCardLiveMetadata(channel = channel)
            }
        }
    }
}

@Composable
private fun SearchCardThumbnail(
    channel: Channel,
    isFavorite: Boolean = false,
) {
    val accent = Color(channel.platform.accentColorHex)
    val bgGradient = remember(accent) {
        Brush.linearGradient(
            colors = listOf(Color(0xFF1A2230), accent.copy(alpha = 0.28f), Color(0xFF141B26)),
        )
    }
    val imageUrl = channel.previewImageUrl?.takeIf { it.isNotBlank() }
    val avatarFallback = channel.avatarUrl?.takeIf { it.isNotBlank() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(118.dp)
            .background(bgGradient),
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
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PlatformBadgeChip(text = channel.platform.shortBadge, accentColor = accent)
                if (isFavorite) {
                    PlatformBadgeChip(
                        text = "★",
                        accentColor = Color(0xFFFFB300),
                        textColor = Color.Black,
                    )
                }
            }
            val liveBadge = if (channel.isLive) {
                val viewers = channel.liveViewerCount
                    ?.takeIf { it > 0 }
                    ?.let { " • ${formatViewerCount(it)}" }
                    .orEmpty()
                "LIVE$viewers"
            } else {
                "OFFLINE"
            }
            PlatformBadgeChip(
                text = liveBadge,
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
            .allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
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
    val onCycleChatPosition: () -> Unit = {},
    val onCycleChatWidthDp: () -> Unit = {},
    val onCycleChatOpacity: () -> Unit,
    val onCycleChatFontScale: () -> Unit,
    val onToggleStatsForNerds: () -> Unit,
    val onToggleAutoFrameRate: () -> Unit,
    val onToggleTunneledPlayback: () -> Unit,
    val onCycleVideoRenderSurfaceMode: () -> Unit = {},
    val onCyclePreferredVideoQuality: () -> Unit = {},
    val onCycleVideoCodecPreference: () -> Unit = {},
    val onCycleAudioBoost: () -> Unit,
    val onToggleClockOverlay: () -> Unit,
    val onToggleHideChatBots: () -> Unit,
    val onToggleHideChatCommands: () -> Unit,
    val onCycleDnsMode: () -> Unit,
    val onCycleAdBreakBehavior: () -> Unit = {},
    val onCycleCustomHlsRelayState: () -> Unit = {},
    val onTestCustomHlsRelay: () -> Unit = {},
    val onClearCustomHlsRelay: () -> Unit = {},
    val onToggleSpoilerFreeVod: () -> Unit = {},
    val onTogglePipOnHome: () -> Unit = {},
    val onCycleHudAutoHideSeconds: () -> Unit = {},
    val onToggleFloatingChatAutoFade: () -> Unit = {},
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
    relayTestStatus: String? = null,
    otaInstallFeedback: String? = null,
    oauthCallbacks: OAuthLoginCallbacks = OAuthLoginCallbacks(),
) {
    CategorizedSettingsContent(
        uiContext = SettingsUiContext(
            settings = settings,
            companion = companion,
            otaState = otaState,
            currentVersionName = currentVersionName,
            oauthState = oauthState,
            savedTwitchUsername = savedTwitchUsername,
            savedKickUsername = savedKickUsername,
            savedVkUsername = savedVkUsername,
            relayTestStatus = relayTestStatus,
            otaInstallFeedback = otaInstallFeedback,
        ),
        callbacks = callbacks,
        oauthCallbacks = oauthCallbacks,
    )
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
internal fun OtaUpdateCard(
    otaState: OtaUpdateUiState,
    currentVersionName: String,
    installFeedback: String? = null,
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
            if (!installFeedback.isNullOrBlank()) {
                Text(
                    text = installFeedback,
                    color = Color(0xFFFFB74D),
                    fontSize = 12.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        Button(onClick = ui.onAction) {
            Text(text = ui.actionLabel)
        }
    }
}

@Composable
internal fun QrCompanionCard(
    companion: CompanionServerState,
    onToggle: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = "QR-Компаньон (пульт и звук в телефон)",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Поиск с телефона, ночной звук в наушники и настройка релея по Wi-Fi",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Button(onClick = onToggle) {
                Text(
                    text = if (companion.isRunning) "Остановить" else "Запустить QR",
                    maxLines = 1,
                )
            }
        }

        companion.errorMessage?.let { error ->
            Text(
                text = "Ошибка: $error",
                color = Color(0xFFFF6B6B),
                fontSize = 13.sp,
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
    var qrFocused by remember { mutableStateOf(false) }
    val borderColor = if (qrFocused) MaterialTheme.colorScheme.primary else Color(0x22FFFFFF)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0x33000000), RoundedCornerShape(10.dp))
            .border(width = 2.dp, color = borderColor, shape = RoundedCornerShape(10.dp))
            .onFocusChanged { qrFocused = it.isFocused }
            .focusable()
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        companion.qrMatrix?.let { matrix ->
            QrCodeView(matrix = matrix, sizeDp = 144.dp)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = companion.localUrl ?: "http://0.0.0.0:${companion.port}",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "PIN: ${companion.sessionPin}",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Подключено телефонов: ${companion.connectedClients}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            companion.lastEventMessage?.let { eventMsg ->
                Text(
                    text = "Последнее: $eventMsg",
                    color = Color(0xFF7EE787),
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun SettingActionCard(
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
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
