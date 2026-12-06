package tv.streamhub.core.storage.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.WatchHistoryEntry

@Entity(
    tableName = "watch_history",
    indices = [Index(value = ["lastWatchedAtEpochMs"])],
)
data class WatchHistoryEntity(
    @PrimaryKey val compositeKey: String,
    val platform: String,
    val channelId: String,
    val slug: String,
    val displayName: String,
    val title: String,
    val categoryName: String,
    val avatarUrl: String?,
    val lastWatchedAtEpochMs: Long,
    val externalUserId: String?,
)

fun WatchHistoryEntity.toDomain(): WatchHistoryEntry = WatchHistoryEntry(
    platform = runCatching { Platform.valueOf(platform) }.getOrDefault(Platform.VK_VIDEO),
    channelId = channelId,
    slug = slug,
    displayName = displayName,
    title = title,
    categoryName = categoryName,
    avatarUrl = avatarUrl,
    lastWatchedAtEpochMs = lastWatchedAtEpochMs,
    externalUserId = externalUserId,
)

fun WatchHistoryEntry.toEntity(): WatchHistoryEntity = WatchHistoryEntity(
    compositeKey = compositeKey,
    platform = platform.name,
    channelId = canonicalId,
    slug = slug.ifBlank { channelId }.trim(),
    displayName = displayName,
    title = title,
    categoryName = categoryName,
    avatarUrl = avatarUrl,
    lastWatchedAtEpochMs = lastWatchedAtEpochMs,
    externalUserId = externalUserId,
)
