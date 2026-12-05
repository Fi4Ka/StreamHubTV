package tv.streamhub.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class Platform(
    val displayName: String,
    val shortBadge: String,
    val accentColorHex: Long,
) {
    VK_VIDEO(
        displayName = "VK Видео Live",
        shortBadge = "VK",
        accentColorHex = 0xFF0077FF,
    ),
    TWITCH(
        displayName = "Twitch",
        shortBadge = "TTV",
        accentColorHex = 0xFF9146FF,
    ),
    KICK(
        displayName = "Kick",
        shortBadge = "KICK",
        accentColorHex = 0xFF53FC18,
    ),
}

fun canonicalChannelKey(platform: Platform, slugOrId: String): String =
    "${platform.name}:${slugOrId.trim().lowercase()}"

@Serializable
data class Channel(
    val id: String,
    val platform: Platform,
    val slug: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val isLive: Boolean = false,
    val externalUserId: String? = null,
) {
    val canonicalId: String
        get() = slug.ifBlank { id }.trim().lowercase()

    val compositeKey: String
        get() = canonicalChannelKey(platform, canonicalId)
}

@Serializable
data class StreamInfo(
    val channel: Channel,
    val title: String,
    val categoryName: String = "",
    val viewerCount: Int = 0,
    val thumbnailUrl: String? = null,
    val startedAtEpochMs: Long? = null,
)

@Serializable
enum class StreamProtocol {
    HLS,
    DASH,
    MP4,
}

@Serializable
data class PlaybackSource(
    val url: String,
    val protocol: StreamProtocol,
    val qualityLabel: String,
    val bitrateKbps: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val isLowLatency: Boolean = false,
)

@Serializable
enum class EmoteProvider {
    NATIVE,
    SEVENTV,
    BTTV,
    FFZ,
}

@Serializable
data class Emote(
    val id: String,
    val code: String,
    val provider: EmoteProvider,
    val imageUrl: String,
    val isAnimated: Boolean = false,
    val isZeroWidth: Boolean = false,
    val aspectRatio: Float = 1f,
    val staticImageUrl: String? = null,
)

@Serializable
data class ChatBadge(
    val id: String,
    val title: String,
    val imageUrl: String,
)

@Serializable
data class ChatMessage(
    val id: String,
    val platform: Platform,
    val channelId: String,
    val authorName: String,
    val authorColorHex: Long = 0xFFFFFFFF,
    val badges: List<ChatBadge> = emptyList(),
    val text: String,
    val emotes: List<Emote> = emptyList(),
    val timestampEpochMs: Long,
    val isAction: Boolean = false,
    val replyParentAuthor: String? = null,
    val replyParentText: String? = null,
    val isSystemHighlight: Boolean = false,
    val raidTargetSlug: String? = null,
    val raidTargetDisplayName: String? = null,
    val raidViewerCount: Int? = null,
)

@Serializable
data class FavoriteChannel(
    val platform: Platform,
    val channelId: String,
    val slug: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val addedAtEpochMs: Long = 0L,
    val externalUserId: String? = null,
) {
    val canonicalId: String
        get() = slug.ifBlank { channelId }.trim().lowercase()

    val compositeKey: String
        get() = canonicalChannelKey(platform, canonicalId)

    fun toChannel(isLive: Boolean = false): Channel = Channel(
        id = canonicalId,
        platform = platform,
        slug = slug.ifBlank { channelId }.trim(),
        displayName = displayName,
        avatarUrl = avatarUrl,
        isLive = isLive,
        externalUserId = externalUserId,
    )
}

@Serializable
data class WatchHistoryEntry(
    val platform: Platform,
    val channelId: String,
    val slug: String,
    val displayName: String,
    val title: String = "",
    val categoryName: String = "",
    val avatarUrl: String? = null,
    val lastWatchedAtEpochMs: Long = 0L,
    val externalUserId: String? = null,
) {
    val canonicalId: String
        get() = slug.ifBlank { channelId }.trim().lowercase()

    val compositeKey: String
        get() = canonicalChannelKey(platform, canonicalId)

    fun toChannel(): Channel = Channel(
        id = canonicalId,
        platform = platform,
        slug = slug.ifBlank { channelId }.trim(),
        displayName = displayName,
        avatarUrl = avatarUrl,
        isLive = true,
        externalUserId = externalUserId,
    )
}
