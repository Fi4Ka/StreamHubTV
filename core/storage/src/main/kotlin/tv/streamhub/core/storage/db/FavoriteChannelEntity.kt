package tv.streamhub.core.storage.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform

@Entity(
    tableName = "favorite_channels",
    indices = [Index(value = ["addedAtEpochMs"])],
)
data class FavoriteChannelEntity(
    @PrimaryKey val compositeKey: String,
    val platform: String,
    val channelId: String,
    val slug: String,
    val displayName: String,
    val avatarUrl: String?,
    val addedAtEpochMs: Long,
    val externalUserId: String? = null,
)

fun FavoriteChannelEntity.toDomain(): FavoriteChannel = FavoriteChannel(
    platform = runCatching { Platform.valueOf(platform) }.getOrDefault(Platform.VK_VIDEO),
    channelId = channelId,
    slug = slug,
    displayName = displayName,
    avatarUrl = avatarUrl,
    addedAtEpochMs = addedAtEpochMs,
    externalUserId = externalUserId,
)

fun FavoriteChannel.toEntity(): FavoriteChannelEntity = FavoriteChannelEntity(
    compositeKey = compositeKey,
    platform = platform.name,
    channelId = canonicalId,
    slug = slug.ifBlank { channelId }.trim(),
    displayName = displayName,
    avatarUrl = avatarUrl,
    addedAtEpochMs = addedAtEpochMs,
    externalUserId = externalUserId,
)
