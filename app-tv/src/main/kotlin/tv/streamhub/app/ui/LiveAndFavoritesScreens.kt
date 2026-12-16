package tv.streamhub.app.ui

import android.os.Build
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import java.util.Locale
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.HomeSortMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamLanguageFilter
import tv.streamhub.core.domain.model.WatchHistoryEntry

internal data class LiveHubData(
    val favorites: List<FavoriteChannel>,
    val favoriteLiveStreams: List<StreamInfo>,
    val liveStreams: List<StreamInfo>,
    val watchHistory: List<WatchHistoryEntry>,
    val selectedHomePlatform: Platform?,
    val selectedHomeLanguage: StreamLanguageFilter,
    val homeSortMode: HomeSortMode = HomeSortMode.MIX,
    val categories: List<String>,
    val selectedHomeCategory: String?,
    val isRefreshing: Boolean,
    val canLoadMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val errorMessage: String?,
)

internal data class LiveHubCallbacks(
    val onSelectHomePlatform: (Platform?) -> Unit,
    val onSelectHomeLanguage: (StreamLanguageFilter) -> Unit,
    val onSelectHomeCategory: (String?) -> Unit,
    val onCycleSortMode: () -> Unit = {},
    val onResetFilters: () -> Unit = {},
    val onOpenMosaicQuad: () -> Unit = {},
    val onOpenCategoriesTab: () -> Unit = {},
    val onLoadMore: () -> Unit = {},
    val onOpenStream: (StreamInfo) -> Unit,
    val onOpenHistoryEntry: (WatchHistoryEntry) -> Unit,
    val onRefresh: () -> Unit,
)

@Composable
internal fun LiveHubScreen(
    data: LiveHubData,
    callbacks: LiveHubCallbacks,
    listState: LazyListState = rememberLazyListState(),
) {
    val liveKeySet = remember(data.favoriteLiveStreams, data.liveStreams) {
        buildSet {
            data.favoriteLiveStreams.forEach { add(it.channel.compositeKey) }
            data.liveStreams.forEach { add(it.channel.compositeKey) }
        }
    }
    val streamRows = remember(data.liveStreams) { data.liveStreams.chunked(HOME_GRID_COLUMNS) }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
    ) {
        item(key = "section_favorites", contentType = "section_favorites") {
            FavoritesLiveSection(data = data, callbacks = callbacks)
        }

        if (data.watchHistory.isNotEmpty()) {
            item(key = "section_history", contentType = "section_history") {
                SectionHeader(
                    title = "Недавно смотрели",
                    subtitle = "Быстрый возврат к последним каналам",
                )
                Spacer(modifier = Modifier.height(10.dp))
                RecentlyWatchedRow(
                    entries = data.watchHistory,
                    liveKeys = liveKeySet,
                    onOpenHistoryEntry = callbacks.onOpenHistoryEntry,
                )
            }
        }

        item(key = "section_popular_header", contentType = "section_popular_header") {
            PopularStreamsHeaderAndFilters(data = data, callbacks = callbacks)
        }

        popularStreamsGridItems(
            streamRows = streamRows,
            data = data,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun FavoritesLiveSection(
    data: LiveHubData,
    callbacks: LiveHubCallbacks,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionHeader(
            title = "Мои каналы в эфире",
            subtitle = when {
                data.favoriteLiveStreams.isNotEmpty() -> "Сейчас онлайн: ${data.favoriteLiveStreams.size}"
                data.favorites.isNotEmpty() -> "Избранных каналов: ${data.favorites.size} (сейчас офлайн)"
                else -> "Добавьте стримеров в «Избранное» через «Поиск» или в плеере"
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = callbacks.onOpenMosaicQuad) {
                Text(text = "🎛 Квадратор 2×2")
            }
            Button(onClick = callbacks.onRefresh) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (data.isRefreshing) {
                        TvLoadingSpinner(size = 15.dp, strokeWidth = 2.dp)
                    }
                    Text(text = if (data.isRefreshing) "Обновление..." else "Обновить")
                }
            }
        }
    }
    if (data.favoriteLiveStreams.isNotEmpty()) {
        Spacer(modifier = Modifier.height(12.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
        ) {
            items(
                data.favoriteLiveStreams,
                key = { "fav_live_${it.channel.compositeKey}" },
                contentType = { "stream_card" },
            ) { stream ->
                LiveStreamTvCard(stream = stream, onClick = { callbacks.onOpenStream(stream) })
            }
        }
    }
}

@Composable
private fun PopularStreamsHeaderAndFilters(
    data: LiveHubData,
    callbacks: LiveHubCallbacks,
) {
    val hasActiveFilter = data.selectedHomePlatform != null ||
        data.selectedHomeLanguage != StreamLanguageFilter.ALL ||
        !data.selectedHomeCategory.isNullOrBlank()
    val popularSubtitle = data.errorMessage ?: when {
        data.isRefreshing && data.liveStreams.isEmpty() -> "Загрузка каталога VK / Twitch / Kick..."
        data.liveStreams.isEmpty() && hasActiveFilter -> "По фильтру ничего не найдено (0)"
        !data.selectedHomeCategory.isNullOrBlank() ->
            "Игра «${data.selectedHomeCategory}» • Трансляций: ${data.liveStreams.size}"
        data.liveStreams.isNotEmpty() ->
            "Трансляций: ${data.liveStreams.size} • Нажмите OK, чтобы открыть эфир"
        else -> "Нет доступных трансляций"
    }
    SectionHeader(
        title = "Популярные трансляции • VK / Twitch / Kick",
        subtitle = popularSubtitle,
    )
    Spacer(modifier = Modifier.height(10.dp))
    HomePlatformFilterRow(
        selectedPlatform = data.selectedHomePlatform,
        selectedLanguage = data.selectedHomeLanguage,
        sortMode = data.homeSortMode,
        onSelectPlatform = callbacks.onSelectHomePlatform,
        onSelectLanguage = callbacks.onSelectHomeLanguage,
        onCycleSortMode = callbacks.onCycleSortMode,
    )
    Spacer(modifier = Modifier.height(8.dp))
    HomeCategoryFilterRow(
        categories = data.categories,
        selectedCategory = data.selectedHomeCategory,
        onSelectCategory = callbacks.onSelectHomeCategory,
        onOpenAllCategories = callbacks.onOpenCategoriesTab,
    )
}

private fun LazyListScope.popularStreamsGridItems(
    streamRows: List<List<StreamInfo>>,
    data: LiveHubData,
    callbacks: LiveHubCallbacks,
) {
    if (data.liveStreams.isEmpty() && data.isRefreshing) {
        item(key = "pop_skeleton", contentType = "skeleton_row") {
            TvSkeletonCardRow(count = 3, cardWidth = 300.dp, thumbnailHeight = 156.dp)
        }
        return
    }
    if (data.liveStreams.isEmpty()) {
        item(key = "pop_empty", contentType = "empty_card") {
            PopularStreamsEmptyItem(data = data, callbacks = callbacks)
        }
        return
    }
    items(
        items = streamRows,
        key = { row -> row.joinToString("|") { it.channel.compositeKey } },
        contentType = { "stream_grid_row" },
    ) { rowStreams ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            rowStreams.forEach { stream ->
                LiveStreamTvCard(
                    stream = stream,
                    onClick = { callbacks.onOpenStream(stream) },
                    modifier = Modifier
                        .weight(1f)
                        .height(232.dp),
                )
            }
            repeat(HOME_GRID_COLUMNS - rowStreams.size) {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
    if (data.canLoadMore) {
        item(key = "pop_load_more", contentType = "load_more_btn") {
            PopularLoadMoreButton(
                isLoadingMore = data.isLoadingMore,
                onLoadMore = callbacks.onLoadMore,
            )
        }
    }
}

@Composable
private fun PopularStreamsEmptyItem(
    data: LiveHubData,
    callbacks: LiveHubCallbacks,
) {
    val hasFilter = data.selectedHomePlatform != null ||
        data.selectedHomeLanguage != StreamLanguageFilter.ALL ||
        !data.selectedHomeCategory.isNullOrBlank()
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EmptyStateTvCard(
            title = if (hasFilter) "По фильтру ничего не найдено (0)" else "Эфиры не загружены",
            description = if (hasFilter) {
                "Нажмите «Сбросить фильтры» или выберите другую площадку / язык."
            } else {
                "Нажмите OK, чтобы повторить запрос к каталогу."
            },
            badgeText = data.selectedHomePlatform?.shortBadge ?: "ALL",
            badgeColor = Color(data.selectedHomePlatform?.accentColorHex ?: Platform.VK_VIDEO.accentColorHex),
            onClick = if (hasFilter) callbacks.onResetFilters else callbacks.onRefresh,
        )
        if (hasFilter) {
            Button(onClick = callbacks.onResetFilters) {
                Text(text = "Сбросить фильтры")
            }
        }
    }
}

@Composable
private fun PopularLoadMoreButton(
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Button(onClick = onLoadMore) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isLoadingMore) {
                    TvLoadingSpinner(size = 15.dp, strokeWidth = 2.dp)
                }
                Text(text = if (isLoadingMore) "Загрузка..." else "⬇ Загрузить ещё (+30)")
            }
        }
    }
}

@Composable
private fun HomeCategoryFilterRow(
    categories: List<String>,
    selectedCategory: String?,
    onSelectCategory: (String?) -> Unit,
    onOpenAllCategories: () -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        item(key = "cat_all", contentType = "filter_chip") {
            Button(onClick = { onSelectCategory(null) }) {
                Text(text = if (selectedCategory == null) "• Все игры" else "Все игры")
            }
        }
        items(categories, key = { it }, contentType = { "filter_chip" }) { category ->
            val selected = selectedCategory.equals(category, ignoreCase = true)
            Button(onClick = { onSelectCategory(category) }) {
                Text(text = if (selected) "• $category" else category)
            }
        }
        item(key = "cat_browse_all", contentType = "filter_chip") {
            Button(onClick = onOpenAllCategories) {
                Text(text = "Все игры →")
            }
        }
    }
}

@Composable
private fun RecentlyWatchedRow(
    entries: List<WatchHistoryEntry>,
    liveKeys: Set<String>,
    onOpenHistoryEntry: (WatchHistoryEntry) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
    ) {
        items(entries, key = { "hist_${it.compositeKey}" }, contentType = { "history_card" }) { entry ->
            val isLiveNow = entry.compositeKey in liveKeys
            RecentlyWatchedCard(
                entry = entry,
                isLive = isLiveNow,
                onClick = { onOpenHistoryEntry(entry) },
            )
        }
    }
}

@Composable
private fun RecentlyWatchedCard(
    entry: WatchHistoryEntry,
    isLive: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .width(270.dp)
            .height(92.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SmallAvatarCircle(url = entry.avatarUrl, name = entry.displayName)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlatformBadgeChip(
                        text = entry.platform.shortBadge,
                        accentColor = Color(entry.platform.accentColorHex),
                    )
                    if (isLive) {
                        PlatformBadgeChip(
                            text = "LIVE",
                            accentColor = Color(0xFFE53935),
                            textColor = Color.White,
                        )
                    }
                }
                Text(
                    text = entry.displayName,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = entry.categoryName.ifBlank { entry.title.ifBlank { "Открыть канал" } },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SmallAvatarCircle(
    url: String?,
    name: String,
    modifier: Modifier = Modifier,
) {
    val cleanUrl = url?.takeIf { it.isNotBlank() }
    if (cleanUrl != null) {
        val context = LocalContext.current
        val req = remember(cleanUrl) {
            ImageRequest.Builder(context)
                .data(cleanUrl)
                .size(AVATAR_DECODE_PX, AVATAR_DECODE_PX)
                .precision(Precision.INEXACT)
                .allowRgb565(true)
                .allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                .build()
        }
        AsyncImage(
            model = req,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color(0xFF1F2733)),
        )
    } else {
        Box(
            modifier = modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color(0xFF222B3A)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name.trim().take(1).uppercase(Locale.ROOT).ifEmpty { "?" },
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun HomePlatformFilterRow(
    selectedPlatform: Platform?,
    selectedLanguage: StreamLanguageFilter,
    sortMode: HomeSortMode,
    onSelectPlatform: (Platform?) -> Unit,
    onSelectLanguage: (StreamLanguageFilter) -> Unit,
    onCycleSortMode: () -> Unit,
) {
    val sortLabel = when (sortMode) {
        HomeSortMode.MIX -> "Сорт: Микс"
        HomeSortMode.VIEWERS_DESC -> "Сорт: Зрители ↓"
        HomeSortMode.FRESHEST -> "Сорт: Свежие"
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item(key = "plat_all", contentType = "filter_chip") {
            Button(onClick = { onSelectPlatform(null) }) {
                Text(text = if (selectedPlatform == null) "• Все" else "Все")
            }
        }
        items(Platform.entries, key = { it.name }, contentType = { "filter_chip" }) { platform ->
            val mark = if (selectedPlatform == platform) "• " else ""
            Button(onClick = { onSelectPlatform(platform) }) {
                Text(text = "$mark${platform.shortBadge}")
            }
        }
        item(key = "lang_divider", contentType = "filter_divider") {
            FilterBarDivider()
        }
        items(StreamLanguageFilter.entries, key = { "lang_${it.name}" }, contentType = { "filter_chip" }) { lang ->
            val mark = if (selectedLanguage == lang) "• " else ""
            Button(onClick = { onSelectLanguage(lang) }) {
                Text(text = "$mark${lang.label}")
            }
        }
        item(key = "sort_divider", contentType = "filter_divider") {
            FilterBarDivider()
        }
        item(key = "sort_mode", contentType = "filter_chip") {
            Button(onClick = onCycleSortMode) {
                Text(text = sortLabel)
            }
        }
    }
}

@Composable
private fun FilterBarDivider() {
    Box(
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .width(2.dp)
            .height(24.dp)
            .background(Color(0x44FFFFFF), RoundedCornerShape(1.dp)),
    )
}

@Composable
internal fun FavoritesScreen(
    favorites: List<FavoriteChannel>,
    favoriteLiveStreams: List<StreamInfo> = emptyList(),
    liveKeys: Set<String>,
    pinnedKeys: Set<String> = emptySet(),
    onWatchChannel: (Channel) -> Unit,
    onOpenChannelProfile: (Channel) -> Unit = {},
) {
    val openContextMenu = LocalOpenChannelContextMenu.current
    var onlineOnly by remember { mutableStateOf(false) }
    val liveByKey = remember(favoriteLiveStreams) {
        favoriteLiveStreams.associateBy { it.channel.compositeKey }
    }
    val displayedFavorites = remember(favorites, liveKeys, onlineOnly) {
        if (onlineOnly) favorites.filter { it.compositeKey in liveKeys } else favorites
    }
    val cardFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    var pendingRestoreIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(displayedFavorites.size, pendingRestoreIndex) {
        if (pendingRestoreIndex >= 0 && displayedFavorites.isNotEmpty()) {
            val targetIdx = pendingRestoreIndex.coerceAtMost(displayedFavorites.lastIndex)
            pendingRestoreIndex = -1
            runCatching { cardFocusRequesters[targetIdx]?.requestFocus() }
        } else if (displayedFavorites.isEmpty()) {
            pendingRestoreIndex = -1
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        FavoritesFilterHeader(
            totalCount = favorites.size,
            liveCount = favorites.count { it.compositeKey in liveKeys },
            onlineOnly = onlineOnly,
            onOnlineOnlyChange = { onlineOnly = it },
        )
        Spacer(modifier = Modifier.height(14.dp))

        if (displayedFavorites.isEmpty()) {
            EmptyStateTvCard(
                title = if (onlineOnly) "Никто из избранных не в эфире" else "Список избранного пуст",
                description = if (onlineOnly) {
                    "Нажмите OK, чтобы показать все избранные каналы."
                } else {
                    "Откройте вкладку «Поиск» или нажмите «В избранное» прямо в плеере."
                },
                badgeText = "ИЗБРАННОЕ",
                badgeColor = Color(0xFF4C9AFF),
                onClick = { if (onlineOnly) onlineOnly = false },
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(
                    displayedFavorites,
                    key = { _, item -> item.compositeKey },
                    contentType = { _, _ -> "favorite_card" },
                ) { index, favorite ->
                    val isLive = favorite.compositeKey in liveKeys
                    val isPinned = favorite.compositeKey in pinnedKeys
                    val liveStream = liveByKey[favorite.compositeKey]
                    val channel = favorite.toChannel(isLive = isLive)
                    val watchFocus = cardFocusRequesters.getOrPut(index) { FocusRequester() }
                    FavoriteManageCard(
                        favorite = favorite,
                        liveStream = liveStream,
                        isLive = isLive,
                        isPinned = isPinned,
                        cardFocus = watchFocus,
                        onPrimaryClick = {
                            if (isLive) onWatchChannel(channel) else onOpenChannelProfile(channel)
                        },
                        onOpenMenu = {
                            pendingRestoreIndex = index
                            openContextMenu(ChannelContextMenuTarget(channel = channel, stream = liveStream))
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoritesFilterHeader(
    totalCount: Int,
    liveCount: Int,
    onlineOnly: Boolean,
    onOnlineOnlyChange: (Boolean) -> Unit,
) {
    SectionHeader(
        title = "Избранные каналы",
        subtitle = "OK — эфир / профиль канала • Удержание OK или Menu — закрепить, 2-е окно, удалить",
    )
    Spacer(modifier = Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = { onOnlineOnlyChange(false) }) {
            val mark = if (!onlineOnly) "• " else ""
            Text(text = "${mark}Все ($totalCount)")
        }
        Button(onClick = { onOnlineOnlyChange(true) }) {
            val mark = if (onlineOnly) "• " else ""
            Text(text = "${mark}В эфире ($liveCount)")
        }
    }
}

@Composable
private fun FavoriteManageCard(
    favorite: FavoriteChannel,
    liveStream: StreamInfo?,
    isLive: Boolean,
    isPinned: Boolean,
    cardFocus: FocusRequester,
    onPrimaryClick: () -> Unit,
    onOpenMenu: () -> Unit,
) {
    Card(
        onClick = onPrimaryClick,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(cardFocus)
            .tvContextMenuTrigger(onOpenMenu),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallAvatarCircle(
                    url = favorite.avatarUrl ?: liveStream?.channel?.avatarUrl,
                    name = favorite.displayName,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isPinned) {
                            PlatformBadgeChip(
                                text = "📌",
                                accentColor = Color(0xFFFFB300),
                                textColor = Color.Black,
                            )
                        }
                        PlatformBadgeChip(
                            text = favorite.platform.shortBadge,
                            accentColor = Color(favorite.platform.accentColorHex),
                        )
                        if (isLive) {
                            val badgeLabel = liveStream?.viewerCount?.takeIf { it > 0 }?.let {
                                "LIVE • ${formatViewerCount(it)}"
                            } ?: "LIVE"
                            PlatformBadgeChip(
                                text = badgeLabel,
                                accentColor = Color(0xFFE53935),
                                textColor = Color.White,
                            )
                        }
                    }
                    Text(
                        text = favorite.displayName,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val baseSubtitle = liveStream?.categoryName?.takeIf { it.isNotBlank() }
                ?: liveStream?.title?.takeIf { it.isNotBlank() }
                ?: if (isLive) "В эфире • OK смотреть" else "Офлайн • OK записи и клипы"
            val uptimeBadge = if (isLive) formatLiveUptimeCompact(liveStream?.startedAtEpochMs) else null
            val subtitle = if (uptimeBadge != null) "$baseSubtitle • ⏱ $uptimeBadge" else baseSubtitle
            Text(
                text = subtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun LiveStreamTvCard(
    stream: StreamInfo,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
        .width(320.dp)
        .height(232.dp),
) {
    val openContextMenu = LocalOpenChannelContextMenu.current
    Card(
        onClick = onClick,
        modifier = modifier.tvContextMenuTrigger { openContextMenu(stream.toContextMenuTarget()) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            StreamCardThumbnail(stream = stream)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stream.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stream.channel.displayName,
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (stream.categoryName.isNotBlank()) {
                    Text(
                        text = stream.categoryName,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamCardThumbnail(stream: StreamInfo) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(136.dp)
            .background(Color(0xFF1F2733)),
    ) {
        if (!stream.thumbnailUrl.isNullOrBlank()) {
            val context = LocalContext.current
            val density = LocalDensity.current
            val targetWidthPx = remember(density) {
                with(density) { 320.dp.roundToPx() }.coerceIn(240, THUMBNAIL_DECODE_WIDTH_PX)
            }
            val targetHeightPx = remember(density) {
                with(density) { 136.dp.roundToPx() }.coerceIn(135, THUMBNAIL_DECODE_HEIGHT_PX)
            }
            val thumbRequest = remember(stream.thumbnailUrl, targetWidthPx, targetHeightPx) {
                val cacheBucket = System.currentTimeMillis() / THUMBNAIL_REFRESH_BUCKET_MS
                val bucketKey = "${stream.thumbnailUrl}#$cacheBucket"
                ImageRequest.Builder(context)
                    .data(stream.thumbnailUrl)
                    .memoryCacheKey(bucketKey)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .size(targetWidthPx, targetHeightPx)
                    .precision(Precision.INEXACT)
                    .allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    .build()
            }
            AsyncImage(
                model = thumbRequest,
                contentDescription = stream.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PlatformBadgeChip(
                text = stream.channel.platform.shortBadge,
                accentColor = Color(stream.channel.platform.accentColorHex),
            )
            PlatformBadgeChip(
                text = "LIVE • ${formatViewerCount(stream.viewerCount)}",
                accentColor = Color(0xFFE53935),
                textColor = Color.White,
            )
        }
        val langTag = stream.language.trim().uppercase(Locale.ROOT)
        if (langTag.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
            ) {
                PlatformBadgeChip(
                    text = langTag,
                    accentColor = Color(0xFF58657A),
                    textColor = Color.White,
                )
            }
        }
        val uptimeLabel = formatLiveUptimeCompact(stream.startedAtEpochMs)
        if (uptimeLabel != null) {
            StreamUptimeOverlayBadge(
                label = uptimeLabel,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp),
            )
        }
    }
}

@Composable
private fun StreamUptimeOverlayBadge(
    label: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(Color(0xCC0D1117), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = "⏱ $label",
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

private const val HOME_GRID_COLUMNS = 3
private const val AVATAR_DECODE_PX = 64
private const val THUMBNAIL_DECODE_WIDTH_PX = 640
private const val THUMBNAIL_DECODE_HEIGHT_PX = 360
private const val THUMBNAIL_REFRESH_BUCKET_MS = 180_000L
private const val ONE_MILLION = 1_000_000
private const val ONE_THOUSAND = 1_000

internal fun formatViewerCount(count: Int): String = when {
    count >= ONE_MILLION -> String.format(Locale.US, "%.1fM", count / 1_000_000f)
    count >= ONE_THOUSAND -> String.format(Locale.US, "%.1fK", count / 1_000f)
    else -> count.coerceAtLeast(0).toString()
}
