package tv.streamhub.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class PlaybackContentKind {
    LIVE,
    VOD,
    CLIP,
}

@Serializable
data class VodInfo(
    val id: String,
    val platform: Platform,
    val channel: Channel,
    val title: String,
    val categoryName: String = "",
    val thumbnailUrl: String? = null,
    val durationSec: Long = 0L,
    val viewCount: Int = 0,
    val createdAtLabel: String = "",
    val playbackUrlHint: String? = null,
) {
    val compositeKey: String
        get() = "${platform.name}:vod:${id.trim()}"
}

@Serializable
data class ClipInfo(
    val id: String,
    val platform: Platform,
    val channel: Channel,
    val title: String,
    val creatorName: String = "",
    val thumbnailUrl: String? = null,
    val durationSec: Int = 0,
    val viewCount: Int = 0,
    val createdAtLabel: String = "",
    val playbackUrl: String? = null,
) {
    val compositeKey: String
        get() = "${platform.name}:clip:${id.trim()}"
}

data class VodChatMessage(
    val offsetSeconds: Long,
    val message: ChatMessage,
)

data class VodChatChunk(
    val messages: List<VodChatMessage>,
    val nextCursor: String? = null,
)

@Serializable
data class VodProgressEntry(
    val vodKey: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtEpochMs: Long,
)
