package tv.streamhub.app.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import coil.request.ImageRequest
import coil.size.Precision
import java.util.Locale
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FavoriteChannel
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
    val categories: List<String>,
    val selectedHomeCategory: String?,
    val isRefreshing: Boolean,
    val errorMessage: String?,
)

@Composable
internal fun LiveHubScreen(
    data: LiveHubData,
    callbacks: LiveHubCallbacks,
    listState: LazyListState = rememberLazyListState(),
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
    ) {
        item(key = "section_favorites", contentType = "section_favorites") {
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
                        else -> "Добавьте стримеров в «Избранное» через «Поиск» без авторизации"
                    },
                )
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
            Spacer(modifier = Modifier.height(12.dp))
            FavoritesLiveRow(
                favorites = data.favorites,
                favoriteLiveStreams = data.favoriteLiveStreams,
                onOpenStream = callbacks.onOpenStream,
                onRefresh = callbacks.onRefresh,
            )
        }

        item(key = "section_popular", contentType = "section_popular") {
            PopularStreamsSection(data = data, callbacks = callbacks)
        }

        if (data.watchHistory.isNotEmpty()) {
            item(key = "section_history", contentType = "section_history") {
                SectionHeader(
                    title = "Недавно смотрели",
                    subtitle = "Быстрый возврат к последним каналам (Room DB)",
                )
                Spacer(modifier = Modifier.height(12.dp))
                RecentlyWatchedRow(
                    entries = data.watchHistory,
                    onOpenHistoryEntry = callbacks.onOpenHistoryEntry,
                )
            }
        }
    }
}

internal data class LiveHubCallbacks(
    val onSelectHomePlatform: (Platform?) -> Unit,
    val onSelectHomeLanguage: (StreamLanguageFilter) -> Unit,
    val onSelectHomeCategory: (String?) -> Unit,
    val onOpenStream: (StreamInfo) -> Unit,
    val onOpenHistoryEntry: (WatchHistoryEntry) -> Unit,
    val onRefresh: () -> Unit,
)

@Composable
private fun PopularStreamsSection(
    data: LiveHubData,
    callbacks: LiveHubCallbacks,
) {
    val popularSubtitle = data.errorMessage ?: when {
        data.isRefreshing && data.liveStreams.isEmpty() -> "Загрузка каталога VK / Twitch / Kick..."
        !data.selectedHomeCategory.isNullOrBlank() ->
            "Игра «${data.selectedHomeCategory}» • Найдено трансляций: ${data.liveStreams.size}"
        data.liveStreams.isNotEmpty() ->
            "Найдено: ${data.liveStreams.size} • Нажмите OK, чтобы открыть Media3 плеер"
        else -> "Загрузка каталога VK / Twitch / Kick..."
    }
    SectionHeader(
        title = "Популярные трансляции • VK / Twitch / Kick",
        subtitle = popularSubtitle,
    )
    Spacer(modifier = Modifier.height(10.dp))
    HomePlatformFilterRow(
        selectedPlatform = data.selectedHomePlatform,
        selectedLanguage = data.selectedHomeLanguage,
        onSelectPlatform = callbacks.onSelectHomePlatform,
        onSelectLanguage = callbacks.onSelectHomeLanguage,
    )
    if (data.categories.isNotEmpty()) {
        Spacer(modifier = Modifier.height(8.dp))
        HomeCategoryFilterRow(
            categories = data.categories,
            selectedCategory = data.selectedHomeCategory,
            onSelectCategory = callbacks.onSelectHomeCategory,
        )
    }
    Spacer(modifier = Modifier.height(12.dp))
    PopularStreamsRow(
        liveStreams = data.liveStreams,
        selectedPlatform = data.selectedHomePlatform,
        isRefreshing = data.isRefreshing,
        onOpenStream = callbacks.onOpenStream,
        onRefresh = callbacks.onRefresh,
    )
}

@Composable
private fun HomeCategoryFilterRow(
    categories: List<String>,
    selectedCategory: String?,
    onSelectCategory: (String?) -> Unit,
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
    }
}

@Composable
private fun RecentlyWatchedRow(
    entries: List<WatchHistoryEntry>,
    onOpenHistoryEntry: (WatchHistoryEntry) -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        items(entries, key = { "hist_${it.compositeKey}" }, contentType = { "history_card" }) { entry ->
            EmptyStateTvCard(
                title = entry.displayName,
                description = entry.categoryName.ifBlank { entry.title.ifBlank { "Открыть канал" } },
                badgeText = entry.platform.shortBadge,
                badgeColor = Color(entry.platform.accentColorHex),
                onClick = { onOpenHistoryEntry(entry) },
            )
        }
    }
}

@Composable
private fun HomePlatformFilterRow(
    selectedPlatform: Platform?,
    selectedLanguage: StreamLanguageFilter,
    onSelectPlatform: (Platform?) -> Unit,
    onSelectLanguage: (StreamLanguageFilter) -> Unit,
) {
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
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .width(2.dp)
                    .height(24.dp)
                    .background(Color(0x44FFFFFF), RoundedCornerShape(1.dp)),
            )
        }
        items(StreamLanguageFilter.entries, key = { "lang_${it.name}" }, contentType = { "filter_chip" }) { lang ->
            val mark = if (selectedLanguage == lang) "• " else ""
            Button(onClick = { onSelectLanguage(lang) }) {
                Text(text = "$mark${lang.label}")
            }
        }
    }
}

@Composable
private fun FavoritesLiveRow(
    favorites: List<FavoriteChannel>,
    favoriteLiveStreams: List<StreamInfo>,
    onOpenStream: (StreamInfo) -> Unit,
    onRefresh: () -> Unit,
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (favoriteLiveStreams.isNotEmpty()) {
            items(
                favoriteLiveStreams,
                key = { "fav_live_${it.channel.compositeKey}" },
                contentType = { "stream_card" },
            ) { stream ->
                LiveStreamTvCard(stream = stream, onClick = { onOpenStream(stream) })
            }
        } else if (favorites.isNotEmpty()) {
            items(favorites, key = { "fav_off_${it.compositeKey}" }, contentType = { "empty_card" }) { favorite ->
                EmptyStateTvCard(
                    title = favorite.displayName,
                    description = "Офлайн • Нажмите OK, чтобы перепроверить эфир",
                    badgeText = favorite.platform.shortBadge,
                    badgeColor = Color(favorite.platform.accentColorHex),
                    onClick = onRefresh,
                )
            }
        } else {
            item(key = "fav_empty", contentType = "empty_card") {
                EmptyStateTvCard(
                    title = "Нет избранных каналов",
                    description = "Найдите стримеров на вкладке «Поиск» и добавьте в избранное.",
                    badgeText = "БЕЗ ЛОГИНА",
                    badgeColor = Color(0xFF0077FF),
                    onClick = onRefresh,
                )
            }
        }
    }
}

@Composable
private fun PopularStreamsRow(
    liveStreams: List<StreamInfo>,
    selectedPlatform: Platform?,
    isRefreshing: Boolean,
    onOpenStream: (StreamInfo) -> Unit,
    onRefresh: () -> Unit,
) {
    if (liveStreams.isEmpty() && isRefreshing) {
        TvSkeletonCardRow(count = 4, cardWidth = 300.dp, thumbnailHeight = 160.dp)
        return
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (liveStreams.isEmpty()) {
            item(key = "pop_empty", contentType = "empty_card") {
                val targetPlatform = selectedPlatform
                val emptyTitle = when {
                    isRefreshing -> "Загрузка эфиров..."
                    targetPlatform != null -> "Нет эфиров по фильтру"
                    else -> "Эфиры не загружены"
                }
                EmptyStateTvCard(
                    title = emptyTitle,
                    description = "Нажмите OK, чтобы повторить запрос к каталогу трансляций.",
                    badgeText = targetPlatform?.shortBadge ?: "ALL",
                    badgeColor = Color(targetPlatform?.accentColorHex ?: Platform.VK_VIDEO.accentColorHex),
                    onClick = onRefresh,
                )
            }
        } else {
            items(liveStreams, key = { it.channel.compositeKey }, contentType = { "stream_card" }) { stream ->
                LiveStreamTvCard(stream = stream, onClick = { onOpenStream(stream) })
            }
        }
    }
}

@Composable
internal fun FavoritesScreen(
    favorites: List<FavoriteChannel>,
    liveKeys: Set<String>,
    onWatchChannel: (Channel) -> Unit,
    onOpenChannelProfile: (Channel) -> Unit = {},
    onRemoveFavorite: (Platform, String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        SectionHeader(
            title = "Избранные каналы (локально в Room)",
            subtitle = "Работает без аккаунта • Выберите канал, чтобы открыть эфир, записи или удалить",
        )
        Spacer(modifier = Modifier.height(20.dp))

        if (favorites.isEmpty()) {
            EmptyStateTvCard(
                title = "Список избранного пуст",
                description = "Откройте вкладку «Поиск» или нажмите «В избранное» прямо в плеере.",
                badgeText = "ROOM DB",
                badgeColor = Color(0xFF4C9AFF),
                onClick = {},
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(favorites, key = { it.compositeKey }, contentType = { "favorite_card" }) { favorite ->
                    val isLive = favorite.compositeKey in liveKeys
                    val channel = favorite.toChannel(isLive = isLive)
                    FavoriteManageCard(
                        favorite = favorite,
                        isLive = isLive,
                        onWatch = { onWatchChannel(channel) },
                        onOpenProfile = { onOpenChannelProfile(channel) },
                        onRemove = { onRemoveFavorite(favorite.platform, favorite.channelId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteManageCard(
    favorite: FavoriteChannel,
    isLive: Boolean,
    onWatch: () -> Unit,
    onOpenProfile: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlatformBadgeChip(
                text = favorite.platform.shortBadge,
                accentColor = Color(favorite.platform.accentColorHex),
            )
            if (isLive) {
                PlatformBadgeChip(text = "LIVE", accentColor = Color(0xFFE53935))
            }
        }
        Text(
            text = favorite.displayName,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onWatch) {
                Text(text = if (isLive) "Эфир" else "Открыть")
            }
            Button(onClick = onOpenProfile) {
                Text(text = "Канал")
            }
            Button(onClick = onRemove) {
                Text(text = "✕")
            }
        }
    }
}

@Composable
internal fun LiveStreamTvCard(
    stream: StreamInfo,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .width(320.dp)
            .height(232.dp),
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
                    .diskCacheKey(bucketKey)
                    .size(targetWidthPx, targetHeightPx)
                    .precision(Precision.INEXACT)
                    .allowHardware(true)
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
    }
}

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
