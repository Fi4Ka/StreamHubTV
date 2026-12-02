package tv.streamhub.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.feature.companion.CompanionServerState

private val QuickSearchPresets = listOf("Dota", "CS2", "Tarkov", "Танки", "GTA")

@Composable
internal fun SearchScreen(
    search: SearchUiState,
    favoriteKeys: Set<String>,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit,
    onSelectPlatform: (Platform?) -> Unit,
    onOpenChannel: (Channel) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SectionHeader(
            title = "Поиск каналов и трансляций",
            subtitle = "Введите запрос или выберите быстрый тег с пульта D-Pad",
        )

        SearchInputRow(
            query = search.query,
            isSearching = search.isSearching,
            onQueryChange = onQueryChange,
            onSubmit = { onSubmitSearch(search.query) },
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickSearchPresets.forEach { preset ->
                Button(onClick = { onSubmitSearch(preset) }) {
                    Text(text = preset)
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(onClick = { onSelectPlatform(null) }) {
                Text(text = if (search.selectedPlatform == null) "• Все" else "Все")
            }
            Platform.entries.forEach { platform ->
                Button(onClick = { onSelectPlatform(platform) }) {
                    val mark = if (search.selectedPlatform == platform) "• " else ""
                    Text(text = "$mark${platform.shortBadge}")
                }
            }
        }

        SearchResultsContent(
            search = search,
            favoriteKeys = favoriteKeys,
            onOpenChannel = onOpenChannel,
            onToggleFavorite = onToggleFavorite,
        )
    }
}

@Composable
private fun SearchInputRow(
    query: String,
    isSearching: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "Поиск по нику стримера или игре (VK Видео Live)...",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 15.sp,
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Button(onClick = onSubmit) {
            Text(text = if (isSearching) "Поиск..." else "Найти")
        }
    }
}

@Composable
private fun SearchResultsContent(
    search: SearchUiState,
    favoriteKeys: Set<String>,
    onOpenChannel: (Channel) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
) {
    when {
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
                    "чтобы увидеть живые каналы VK Видео Live.",
                badgeText = search.selectedPlatform?.shortBadge ?: "VK",
                badgeColor = Color(0xFF0077FF),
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
                items(search.results, key = { it.compositeKey }) { channel ->
                    SearchResultCard(
                        channel = channel,
                        isFavorite = channel.compositeKey in favoriteKeys,
                        onOpen = { onOpenChannel(channel) },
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
    onToggleFavorite: () -> Unit,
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
                text = channel.platform.shortBadge,
                accentColor = Color(channel.platform.accentColorHex),
            )
            PlatformBadgeChip(
                text = if (channel.isLive) "LIVE" else "OFFLINE",
                accentColor = if (channel.isLive) Color(0xFFE53935) else Color(0xFF8B949E),
            )
        }
        Text(
            text = channel.displayName,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 17.sp,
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onOpen) {
                Text(text = if (channel.isLive) "Смотреть" else "Открыть")
            }
            Button(onClick = onToggleFavorite) {
                Text(text = if (isFavorite) "★" else "☆")
            }
        }
    }
}

internal data class SettingsCallbacks(
    val onCycleEmoteMode: () -> Unit,
    val onCycleBufferProfile: () -> Unit,
    val onCycleChatDisplayMode: () -> Unit,
    val onCycleChatOpacity: () -> Unit,
    val onCycleChatFontScale: () -> Unit,
    val onToggleStatsForNerds: () -> Unit,
    val onToggleCompanionServer: () -> Unit,
)

@Composable
internal fun SettingsScreen(
    settings: AppSettings,
    companion: CompanionServerState,
    callbacks: SettingsCallbacks,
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
            QrCompanionCard(
                companion = companion,
                onToggle = callbacks.onToggleCompanionServer,
            )
        }
        item {
            SettingActionCard(
                title = "Режим смайлов 7TV / BTTV / FFZ",
                value = when (settings.emotePerformanceMode) {
                    EmotePerformanceMode.ANIMATED -> "Анимированные (до ${settings.maxEmoteFps} FPS)"
                    EmotePerformanceMode.STATIC -> "Статичные (экономия ОЗУ/CPU)"
                    EmotePerformanceMode.DISABLED -> "Отключены"
                },
                onClick = callbacks.onCycleEmoteMode,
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
                onClick = callbacks.onCycleBufferProfile,
            )
        }
        item {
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
        item {
            SettingActionCard(
                title = "Прозрачность чата",
                value = "${(settings.chatOverlayOpacity * 100).toInt()}%",
                onClick = callbacks.onCycleChatOpacity,
            )
        }
        item {
            SettingActionCard(
                title = "Размер шрифта чата",
                value = "${(settings.chatFontScale * 100).toInt()}%",
                onClick = callbacks.onCycleChatFontScale,
            )
        }
        item {
            SettingActionCard(
                title = "Статистика кадров (Stats for Nerds)",
                value = if (settings.showStatsForNerds) "Включена" else "Выключена",
                onClick = callbacks.onToggleStatsForNerds,
            )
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
