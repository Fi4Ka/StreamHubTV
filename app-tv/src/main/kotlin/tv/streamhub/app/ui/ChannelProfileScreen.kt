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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import java.util.Locale
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.domain.model.VodProgressEntry

data class ChannelProfileUiState(
    val channel: Channel,
    val isLoading: Boolean = true,
    val vods: List<VodInfo> = emptyList(),
    val clips: List<ClipInfo> = emptyList(),
    val vodProgressByKey: Map<String, VodProgressEntry> = emptyMap(),
    val errorMessage: String? = null,
)

internal data class ChannelProfileCallbacks(
    val onWatchLive: (Channel) -> Unit,
    val onToggleFavorite: (Channel) -> Unit,
    val onToggleSpoilerFreeVod: () -> Unit = {},
    val onOpenVod: (VodInfo) -> Unit,
    val onOpenClip: (ClipInfo) -> Unit,
    val onClose: () -> Unit,
)

@Composable
internal fun ChannelProfileScreen(
    profile: ChannelProfileUiState,
    isFavorite: Boolean,
    spoilerFreeVodMode: Boolean = false,
    callbacks: ChannelProfileCallbacks,
    modifier: Modifier = Modifier,
) {
    val primaryFocus = remember { FocusRequester() }
    LaunchedEffect(profile.channel.compositeKey) {
        runCatching { primaryFocus.requestFocus() }
    }
    BackHandler(onBack = callbacks.onClose)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 40.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
    ) {
        item(key = "profile_header", contentType = "profile_header") {
            ChannelProfileHeader(
                channel = profile.channel,
                isFavorite = isFavorite,
                spoilerFreeVodMode = spoilerFreeVodMode,
                primaryFocus = primaryFocus,
                callbacks = callbacks,
            )
        }
        item(key = "profile_vods", contentType = "profile_vods") {
            SectionHeader(
                title = "Записи стримов (VOD) + чат в записи",
                subtitle = when {
                    profile.isLoading -> "Загрузка записей..."
                    spoilerFreeVodMode -> "🤫 Анти-спойлер ВКЛ • превью, счёт и длительность скрыты"
                    profile.vods.isNotEmpty() -> "Доступно записей: ${profile.vods.size} • Нажмите OK для просмотра"
                    else -> profile.errorMessage ?: "Записи на этой площадке не найдены"
                },
            )
            Spacer(modifier = Modifier.height(12.dp))
            VodCardsRow(
                vods = profile.vods,
                vodProgressByKey = profile.vodProgressByKey,
                isLoading = profile.isLoading,
                spoilerFree = spoilerFreeVodMode,
                onOpenVod = callbacks.onOpenVod,
            )
        }
        item(key = "profile_clips", contentType = "profile_clips") {
            SectionHeader(
                title = "Популярные клипы (30 дней)",
                subtitle = when {
                    profile.isLoading -> "Загрузка клипов..."
                    profile.clips.isNotEmpty() -> "Доступно клипов: ${profile.clips.size}"
                    else -> "Клипы за последние 30 дней не найдены"
                },
            )
            Spacer(modifier = Modifier.height(12.dp))
            ClipCardsRow(clips = profile.clips, isLoading = profile.isLoading, onOpenClip = callbacks.onOpenClip)
        }
    }
}

@Composable
private fun ChannelProfileHeader(
    channel: Channel,
    isFavorite: Boolean,
    spoilerFreeVodMode: Boolean,
    primaryFocus: FocusRequester,
    callbacks: ChannelProfileCallbacks,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlatformBadgeChip(
                text = channel.platform.shortBadge,
                accentColor = Color(channel.platform.accentColorHex),
            )
            Column {
                Text(
                    text = channel.displayName,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "@${channel.slug}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = { callbacks.onWatchLive(channel) },
                modifier = Modifier.focusRequester(primaryFocus),
            ) { Text(text = "▶ Смотреть эфир") }
            Button(onClick = { callbacks.onToggleFavorite(channel) }) {
                Text(text = if (isFavorite) "★ В избранном" else "☆ В избранное")
            }
            Button(onClick = callbacks.onToggleSpoilerFreeVod) {
                Text(text = if (spoilerFreeVodMode) "🤫 Анти-спойлер: ВКЛ" else "🤫 Анти-спойлер")
            }
            Button(onClick = callbacks.onClose) { Text(text = "Назад") }
        }
    }
}

@Composable
private fun VodCardsRow(
    vods: List<VodInfo>,
    vodProgressByKey: Map<String, VodProgressEntry>,
    isLoading: Boolean,
    spoilerFree: Boolean,
    onOpenVod: (VodInfo) -> Unit,
) {
    if (vods.isEmpty() && isLoading) {
        TvSkeletonCardRow(count = 4, cardWidth = 290.dp, thumbnailHeight = 152.dp)
        return
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (vods.isEmpty()) {
            item(key = "vod_empty", contentType = "empty_card") {
                EmptyStateTvCard(
                    title = if (isLoading) "Загрузка записей..." else "Нет записей",
                    description = "Попробуйте другой канал или проверьте позже.",
                    badgeText = "VOD",
                    badgeColor = Color(0xFF4C9AFF),
                    onClick = {},
                )
            }
        } else {
            items(vods, key = { it.compositeKey }, contentType = { "vod_card" }) { vod ->
                val progressEntry = vodProgressByKey[vod.compositeKey]
                val progressFraction = if (!spoilerFree && progressEntry != null && progressEntry.durationMs > 0L) {
                    (progressEntry.positionMs.toFloat() / progressEntry.durationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                MediaArchiveTvCard(
                    title = SpoilerSanitizer.sanitizeTitle(vod.title, spoilerFree),
                    subtitle = vod.categoryName.ifBlank { vod.createdAtLabel },
                    thumbnailUrl = if (spoilerFree) null else vod.thumbnailUrl,
                    leftBadge = SpoilerSanitizer.formatDurationLabel(vod.durationSec, spoilerFree),
                    rightBadge = if (spoilerFree) {
                        "🤫 СКРЫТО"
                    } else if (vod.viewCount > 0) {
                        "${formatViewerCount(vod.viewCount)} пр."
                    } else {
                        "VOD"
                    },
                    badgeColor = Color(vod.platform.accentColorHex),
                    progressFraction = progressFraction,
                    onClick = { onOpenVod(vod) },
                )
            }
        }
    }
}

@Composable
private fun ClipCardsRow(
    clips: List<ClipInfo>,
    isLoading: Boolean,
    onOpenClip: (ClipInfo) -> Unit,
) {
    if (clips.isEmpty() && isLoading) {
        TvSkeletonCardRow(count = 4, cardWidth = 290.dp, thumbnailHeight = 152.dp)
        return
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (clips.isEmpty()) {
            item(key = "clip_empty", contentType = "empty_card") {
                EmptyStateTvCard(
                    title = if (isLoading) "Загрузка клипов..." else "Нет клипов",
                    description = "Популярные клипы этого канала появятся здесь.",
                    badgeText = "CLIP",
                    badgeColor = Color(0xFF9146FF),
                    onClick = {},
                )
            }
        } else {
            items(clips, key = { it.compositeKey }, contentType = { "clip_card" }) { clip ->
                MediaArchiveTvCard(
                    title = clip.title,
                    subtitle = clip.creatorName.takeIf { it.isNotBlank() }?.let { "Клип от $it" }
                        ?: clip.createdAtLabel,
                    thumbnailUrl = clip.thumbnailUrl,
                    leftBadge = formatDurationClock(clip.durationSec.toLong()),
                    rightBadge = if (clip.viewCount > 0) "${formatViewerCount(clip.viewCount)} пр." else "CLIP",
                    badgeColor = Color(clip.platform.accentColorHex),
                    onClick = { onOpenClip(clip) },
                )
            }
        }
    }
}

@Composable
private fun MediaArchiveTvCard(
    title: String,
    subtitle: String,
    thumbnailUrl: String?,
    leftBadge: String,
    rightBadge: String,
    badgeColor: Color,
    progressFraction: Float = 0f,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .width(320.dp)
            .height(220.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface),
        ) {
            MediaArchiveThumbnail(
                title = title,
                thumbnailUrl = thumbnailUrl,
                leftBadge = leftBadge,
                rightBadge = rightBadge,
                badgeColor = badgeColor,
                progressFraction = progressFraction,
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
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
    }
}

@Composable
private fun MediaArchiveThumbnail(
    title: String,
    thumbnailUrl: String?,
    leftBadge: String,
    rightBadge: String,
    badgeColor: Color,
    progressFraction: Float,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(136.dp)
            .background(Color(0xFF1F2733)),
    ) {
        if (!thumbnailUrl.isNullOrBlank()) {
            val context = LocalContext.current
            val req = remember(thumbnailUrl) {
                ImageRequest.Builder(context)
                    .data(thumbnailUrl)
                    .size(480, 270)
                    .precision(Precision.INEXACT)
                    .allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 8.dp, end = 8.dp, bottom = if (progressFraction > 0.01f) 10.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            PlatformBadgeChip(text = leftBadge, accentColor = badgeColor)
            PlatformBadgeChip(text = rightBadge, accentColor = Color(0xFFB4C0CE))
        }
        if (progressFraction > 0.01f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color(0x66000000)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction.coerceIn(0.02f, 1f))
                        .fillMaxHeight()
                        .background(Color(0xFF4C9AFF)),
                )
            }
        }
    }
}

internal fun formatDurationClock(totalSeconds: Long): String {
    val clamped = totalSeconds.coerceAtLeast(0L)
    val hours = clamped / 3_600L
    val mins = (clamped % 3_600L) / 60L
    val secs = clamped % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
