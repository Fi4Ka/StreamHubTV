package tv.streamhub.app.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamLanguageFilter

private const val CATEGORY_POSTER_WIDTH_PX = 220
private const val CATEGORY_POSTER_HEIGHT_PX = 293
private const val CATEGORY_GRID_COLUMNS = 5
private const val CATEGORY_STREAM_GRID_COLUMNS = 3

internal data class CategoriesCatalogCallbacks(
    val onSelectPlatform: (Platform?) -> Unit,
    val onSelectLanguage: (StreamLanguageFilter) -> Unit,
    val onOpenCategory: (CategoryInfo) -> Unit,
    val onCloseCategory: () -> Unit,
    val onLoadMoreCategories: () -> Unit,
    val onLoadMoreStreams: () -> Unit,
    val onOpenStream: (StreamInfo) -> Unit,
    val onRefresh: () -> Unit,
)

@Composable
internal fun CategoriesCatalogScreen(
    state: CategoriesCatalogUiState,
    callbacks: CategoriesCatalogCallbacks,
    categoriesGridState: LazyGridState = rememberLazyGridState(),
) {
    val selectedCategory = state.selectedCategory
    if (selectedCategory != null) {
        BackHandler(onBack = callbacks.onCloseCategory)
        CategoryStreamsView(
            category = selectedCategory,
            state = state,
            callbacks = callbacks,
        )
        return
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeader(
                title = "Игры и категории • VK / Twitch / Kick",
                subtitle = when {
                    state.isLoading && state.categories.isEmpty() -> "Загрузка популярных игр..."
                    state.categories.isNotEmpty() ->
                        "Доступно игр: ${state.categories.size} • Выберите игру с пульта без клавиатуры"
                    else -> state.errorMessage ?: "Нет категорий по выбранному фильтру"
                },
            )
            Button(onClick = callbacks.onRefresh) {
                Text(text = if (state.isLoading) "Обновление..." else "Обновить")
            }
        }

        CategoriesFilterRow(
            selectedPlatform = state.selectedPlatform,
            selectedLanguage = state.selectedLanguage,
            onSelectPlatform = callbacks.onSelectPlatform,
            onSelectLanguage = callbacks.onSelectLanguage,
        )

        CategoriesPosterGrid(
            state = state,
            gridState = categoriesGridState,
            callbacks = callbacks,
        )
    }
}

@Composable
private fun CategoriesFilterRow(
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
        item(key = "cat_plat_all", contentType = "filter_chip") {
            Button(onClick = { onSelectPlatform(null) }) {
                Text(text = if (selectedPlatform == null) "• Все" else "Все")
            }
        }
        items(Platform.entries, key = { "cat_${it.name}" }, contentType = { "filter_chip" }) { platform ->
            val mark = if (selectedPlatform == platform) "• " else ""
            Button(onClick = { onSelectPlatform(platform) }) {
                Text(text = "$mark${platform.shortBadge}")
            }
        }
        item(key = "cat_lang_sep", contentType = "filter_divider") {
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .width(2.dp)
                    .height(24.dp)
                    .background(Color(0x44FFFFFF), RoundedCornerShape(1.dp)),
            )
        }
        items(StreamLanguageFilter.entries, key = { "cat_lang_${it.name}" }, contentType = { "filter_chip" }) { lang ->
            val mark = if (selectedLanguage == lang) "• " else ""
            Button(onClick = { onSelectLanguage(lang) }) {
                Text(text = "$mark${lang.label}")
            }
        }
    }
}

@Composable
private fun CategoriesPosterGrid(
    state: CategoriesCatalogUiState,
    gridState: LazyGridState,
    callbacks: CategoriesCatalogCallbacks,
) {
    if (state.isLoading && state.categories.isEmpty()) {
        TvSkeletonCardRow(count = 5, cardWidth = 200.dp, thumbnailHeight = 220.dp)
        return
    }
    if (state.categories.isEmpty()) {
        EmptyStateTvCard(
            title = "По фильтру ничего не найдено (0)",
            description = "Нажмите OK, чтобы обновить список игр.",
            badgeText = state.selectedPlatform?.shortBadge ?: "ИГРЫ",
            badgeColor = Color(state.selectedPlatform?.accentColorHex ?: Platform.TWITCH.accentColorHex),
            onClick = callbacks.onRefresh,
        )
        return
    }
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(CATEGORY_GRID_COLUMNS),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(state.categories, key = { it.id }, contentType = { "category_poster" }) { category ->
            CategoryPosterTvCard(
                category = category,
                onClick = { callbacks.onOpenCategory(category) },
            )
        }
        if (state.hasMoreCategories) {
            item(
                key = "load_more_categories",
                span = { GridItemSpan(CATEGORY_GRID_COLUMNS) },
                contentType = "load_more_btn",
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Button(onClick = callbacks.onLoadMoreCategories) {
                        Text(text = if (state.isLoadingMore) "Загрузка игр..." else "⬇ Загрузить ещё игры")
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryPosterTvCard(
    category: CategoryInfo,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
                    .background(Color(0xFF1F2733)),
            ) {
                if (!category.coverUrl.isNullOrBlank()) {
                    val context = LocalContext.current
                    val req = remember(category.coverUrl) {
                        ImageRequest.Builder(context)
                            .data(category.coverUrl)
                            .size(CATEGORY_POSTER_WIDTH_PX, CATEGORY_POSTER_HEIGHT_PX)
                            .precision(Precision.INEXACT)
                            .allowRgb565(true)
                            .allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                            .build()
                    }
                    AsyncImage(
                        model = req,
                        contentDescription = category.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (category.platforms.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        category.platforms.take(3).forEach { platform ->
                            PlatformBadgeChip(
                                text = platform.shortBadge,
                                accentColor = Color(platform.accentColorHex),
                            )
                        }
                    }
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = category.displayName,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (category.viewerCount > 0) {
                    Text(
                        text = "${formatViewerCount(category.viewerCount)} зр.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryStreamsView(
    category: CategoryInfo,
    state: CategoriesCatalogUiState,
    callbacks: CategoriesCatalogCallbacks,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeader(
                title = category.displayName,
                subtitle = when {
                    state.isLoadingStreams -> "Загрузка трансляций категории..."
                    state.categoryStreams.isNotEmpty() ->
                        "Трансляций: ${state.categoryStreams.size} • Назад — вернуться к списку игр"
                    else -> "По фильтру ничего не найдено (0)"
                },
            )
            Button(onClick = callbacks.onCloseCategory) {
                Text(text = "← К играм")
            }
        }

        CategoriesFilterRow(
            selectedPlatform = state.selectedPlatform,
            selectedLanguage = state.selectedLanguage,
            onSelectPlatform = callbacks.onSelectPlatform,
            onSelectLanguage = callbacks.onSelectLanguage,
        )

        if (state.isLoadingStreams && state.categoryStreams.isEmpty()) {
            TvSkeletonCardRow(count = 3, cardWidth = 300.dp, thumbnailHeight = 156.dp)
        } else if (state.categoryStreams.isEmpty()) {
            EmptyStateTvCard(
                title = "По фильтру ничего не найдено (0)",
                description = "Попробуйте выбрать «Все» площадки или «Все языки».",
                badgeText = category.displayName.take(10).uppercase(),
                badgeColor = Color(0xFF4C9AFF),
                onClick = callbacks.onCloseCategory,
            )
        } else {
            CategoryStreamsGrid(state = state, callbacks = callbacks)
        }
    }
}

@Composable
private fun CategoryStreamsGrid(
    state: CategoriesCatalogUiState,
    callbacks: CategoriesCatalogCallbacks,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(CATEGORY_STREAM_GRID_COLUMNS),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(
            state.categoryStreams,
            key = { it.channel.compositeKey },
            contentType = { "stream_card" },
        ) { stream ->
            LiveStreamTvCard(
                stream = stream,
                onClick = { callbacks.onOpenStream(stream) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(232.dp),
            )
        }
        if (state.hasMoreCategoryStreams) {
            item(
                key = "load_more_cat_streams",
                span = { GridItemSpan(CATEGORY_STREAM_GRID_COLUMNS) },
                contentType = "load_more_btn",
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Button(onClick = callbacks.onLoadMoreStreams) {
                        Text(
                            text = if (state.isLoadingMoreStreams) {
                                "Загрузка..."
                            } else {
                                "⬇ Загрузить ещё (+30)"
                            },
                        )
                    }
                }
            }
        }
    }
}
