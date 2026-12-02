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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.Text
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo

@Composable
fun StreamHubTvApp(
    viewModel: StreamHubViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val firstTabFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        firstTabFocus.requestFocus()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 40.dp, vertical = 28.dp),
    ) {
        TvTopNavigationBar(
            selected = state.selectedDestination,
            firstTabFocus = firstTabFocus,
            onSelect = viewModel::selectDestination,
        )

        Spacer(modifier = Modifier.height(24.dp))

        when (state.selectedDestination) {
            TvDestination.LIVE -> LiveHubScreen(
                favorites = state.favorites,
                liveStreams = state.liveStreams,
                onRefresh = viewModel::refreshCatalog,
            )

            TvDestination.FAVORITES -> FavoritesScreen(
                favorites = state.favorites,
                onAddDemoChannel = {
                    val index = state.favorites.size + 1
                    viewModel.addFavorite(
                        FavoriteChannel(
                            platform = Platform.VK_VIDEO,
                            channelId = "demo_channel_$index",
                            slug = "demo_channel_$index",
                            displayName = "Тестовый канал #$index",
                        ),
                    )
                },
                onRemoveFavorite = viewModel::removeFavorite,
            )

            TvDestination.SEARCH -> SearchScreen(
                selectedPlatform = state.selectedSearchPlatform,
                onSelectPlatform = viewModel::selectSearchPlatform,
            )

            TvDestination.SETTINGS -> SettingsScreen(
                settings = state.settings,
                onCycleEmoteMode = viewModel::cycleEmotePerformanceMode,
                onCycleBufferProfile = viewModel::cycleBufferProfile,
                onToggleChatOverlay = viewModel::toggleChatOverlay,
                onToggleStatsForNerds = viewModel::toggleStatsForNerds,
            )
        }
    }
}

@Composable
private fun TvTopNavigationBar(
    selected: TvDestination,
    firstTabFocus: FocusRequester,
    onSelect: (TvDestination) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "StreamHub TV",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.width(12.dp))
            PlatformBadgeChip(text = "GMS-FREE", accentColor = Color(0xFF2EA043))
        }

        TabRow(selectedTabIndex = selected.ordinal) {
            TvDestination.entries.forEachIndexed { index, destination ->
                val tabModifier = if (index == 0) {
                    Modifier.focusRequester(firstTabFocus)
                } else {
                    Modifier
                }
                Tab(
                    selected = selected == destination,
                    onFocus = { onSelect(destination) },
                    onClick = { onSelect(destination) },
                    modifier = tabModifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = destination.title,
                        fontSize = 16.sp,
                        fontWeight = if (selected == destination) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveHubScreen(
    favorites: List<FavoriteChannel>,
    liveStreams: List<StreamInfo>,
    onRefresh: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        item {
            SectionHeader(
                title = "Мои каналы в эфире",
                subtitle = if (favorites.isEmpty()) {
                    "Добавьте каналы в «Избранное» без входа в аккаунт"
                } else {
                    "Отслеживается каналов: ${favorites.size}"
                },
            )
            Spacer(modifier = Modifier.height(12.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                if (favorites.isEmpty()) {
                    item {
                        EmptyStateTvCard(
                            title = "Нет избранных каналов",
                            description = "Перейдите на вкладку «Избранное» с пульта D-Pad, чтобы добавить каналы.",
                            badgeText = "ФАЗА 0",
                            badgeColor = Color(0xFF0077FF),
                            onClick = onRefresh,
                        )
                    }
                } else {
                    items(favorites, key = { it.compositeKey }) { favorite ->
                        EmptyStateTvCard(
                            title = favorite.displayName,
                            description = "Офлайн • Проверка статуса VK / Twitch / Kick подключается в Фазах 1 и 4",
                            badgeText = favorite.platform.shortBadge,
                            badgeColor = Color(favorite.platform.accentColorHex),
                            onClick = onRefresh,
                        )
                    }
                }
            }
        }

        item {
            SectionHeader(
                title = "Популярные трансляции",
                subtitle = "VK Видео Live (Фаза 1) • Twitch и Kick (Фаза 4)",
            )
            Spacer(modifier = Modifier.height(12.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                if (liveStreams.isEmpty()) {
                    items(Platform.entries, key = { it.name }) { platform ->
                        EmptyStateTvCard(
                            title = platform.displayName,
                            description = "Модуль провайдера подключен. Нажмите OK, чтобы обновить ленту.",
                            badgeText = platform.shortBadge,
                            badgeColor = Color(platform.accentColorHex),
                            onClick = onRefresh,
                        )
                    }
                } else {
                    items(liveStreams, key = { it.channel.compositeKey }) { stream ->
                        EmptyStateTvCard(
                            title = stream.channel.displayName,
                            description = "${stream.title} • ${stream.viewerCount} зрителей",
                            badgeText = stream.channel.platform.shortBadge,
                            badgeColor = Color(stream.channel.platform.accentColorHex),
                            onClick = onRefresh,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoritesScreen(
    favorites: List<FavoriteChannel>,
    onAddDemoChannel: () -> Unit,
    onRemoveFavorite: (Platform, String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionHeader(
                title = "Избранные каналы (локально в Room)",
                subtitle = "Работает без авторизации • Нажмите на карточку, чтобы удалить канал",
            )
            Button(onClick = onAddDemoChannel) {
                Text(text = "+ Добавить тестовый канал")
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        if (favorites.isEmpty()) {
            EmptyStateTvCard(
                title = "Список избранного пуст",
                description = "Нажмите «+ Добавить тестовый канал» или подключите QR-компаньон в Фазе 3.",
                badgeText = "ROOM DB",
                badgeColor = Color(0xFF4C9AFF),
                onClick = onAddDemoChannel,
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(favorites, key = { it.compositeKey }) { favorite ->
                    EmptyStateTvCard(
                        title = favorite.displayName,
                        description = "${favorite.platform.displayName} • Нажмите OK для удаления",
                        badgeText = favorite.platform.shortBadge,
                        badgeColor = Color(favorite.platform.accentColorHex),
                        onClick = { onRemoveFavorite(favorite.platform, favorite.channelId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    selectedPlatform: Platform?,
    onSelectPlatform: (Platform?) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        SectionHeader(
            title = "Сквозной поиск по площадкам",
            subtitle = "Выберите фильтр площадки с пульта D-Pad (поисковый API подключается в Фазах 1 и 4)",
        )

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { onSelectPlatform(null) }) {
                Text(text = if (selectedPlatform == null) "• Все площадки" else "Все площадки")
            }
            Platform.entries.forEach { platform ->
                Button(onClick = { onSelectPlatform(platform) }) {
                    val prefix = if (selectedPlatform == platform) "• " else ""
                    Text(text = "$prefix${platform.displayName}")
                }
            }
        }

        EmptyStateTvCard(
            title = "Активный фильтр: ${selectedPlatform?.displayName ?: "Все площадки"}",
            description = "В Фазе 1 заработает живой поиск VK Видео Live, в Фазе 3 — быстрый ввод с телефона по QR.",
            badgeText = selectedPlatform?.shortBadge ?: "ALL",
            badgeColor = selectedPlatform?.let { Color(it.accentColorHex) } ?: Color(0xFF4C9AFF),
            onClick = {},
        )
    }
}

@Composable
private fun SettingsScreen(
    settings: AppSettings,
    onCycleEmoteMode: () -> Unit,
    onCycleBufferProfile: () -> Unit,
    onToggleChatOverlay: () -> Unit,
    onToggleStatsForNerds: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            SectionHeader(
                title = "Настройки ТВ-хаба (DataStore)",
                subtitle = "Изменения сохраняются локально и оптимизированы под ТВ-приставки (1.5–2 ГБ ОЗУ)",
            )
            Spacer(modifier = Modifier.height(8.dp))
        }
        item {
            SettingActionCard(
                title = "Режим смайлов 7TV / BTTV / FFZ",
                value = when (settings.emotePerformanceMode) {
                    EmotePerformanceMode.ANIMATED -> "Анимированные (до ${settings.maxEmoteFps} FPS)"
                    EmotePerformanceMode.STATIC -> "Статичные (экономия ОЗУ/CPU)"
                    EmotePerformanceMode.DISABLED -> "Отключены"
                },
                onClick = onCycleEmoteMode,
            )
        }
        item {
            SettingActionCard(
                title = "Профиль буфера ExoPlayer (Media3)",
                value = when (settings.bufferProfile) {
                    PlayerBufferProfile.LOW_RAM_1_5GB -> "Слабая приставка (1.5–2 ГБ ОЗУ)"
                    PlayerBufferProfile.BALANCED -> "Сбалансированный"
                    PlayerBufferProfile.LOW_LATENCY -> "Минимальная задержка"
                },
                onClick = onCycleBufferProfile,
            )
        }
        item {
            SettingActionCard(
                title = "Оверлей чата поверх видео",
                value = if (settings.chatOverlayEnabled) "Включен" else "Скрыт",
                onClick = onToggleChatOverlay,
            )
        }
        item {
            SettingActionCard(
                title = "Статистика кадров (Stats for Nerds)",
                value = if (settings.showStatsForNerds) "Включена" else "Выключена",
                onClick = onToggleStatsForNerds,
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = subtitle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
        )
    }
}

@Composable
private fun EmptyStateTvCard(
    title: String,
    description: String,
    badgeText: String,
    badgeColor: Color,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .width(300.dp)
            .height(156.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            PlatformBadgeChip(text = badgeText, accentColor = badgeColor)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Text(
                    text = description,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    maxLines = 3,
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

@Composable
private fun PlatformBadgeChip(
    text: String,
    accentColor: Color,
) {
    Box(
        modifier = Modifier
            .background(
                color = accentColor.copy(alpha = 0.22f),
                shape = RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            color = accentColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
