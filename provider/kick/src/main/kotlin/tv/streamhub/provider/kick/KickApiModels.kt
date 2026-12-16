package tv.streamhub.provider.kick

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class KickLivestreamsEnvelopeDto(
    val data: List<KickLivestreamItemDto> = emptyList(),
)

@Serializable
internal data class KickLivestreamItemDto(
    val id: Long = 0L,
    @SerialName("session_title") val sessionTitle: String = "",
    @SerialName("viewer_count") val viewerCount: Int = 0,
    @SerialName("is_live") val isLive: Boolean = true,
    @SerialName("start_time") val startTime: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val slug: String = "",
    val language: String = "",
    val thumbnail: JsonElement? = null,
    val categories: List<KickCategoryDto> = emptyList(),
    val channel: KickCatalogChannelDto? = null,
)

@Serializable
internal data class KickCatalogChannelDto(
    val id: Long = 0L,
    @SerialName("user_id") val userId: Long? = null,
    val slug: String = "",
    @SerialName("playback_url") val playbackUrl: String? = null,
    val user: KickUserDto? = null,
)

@Serializable
internal data class KickCategoryDto(
    val id: Long = 0L,
    val name: String = "",
    val slug: String = "",
    val banner: JsonElement? = null,
)

@Serializable
internal data class KickUserDto(
    val username: String = "",
    @SerialName("profile_pic") val profilePic: String? = null,
)

@Serializable
internal data class KickChannelDetailDto(
    val id: Long = 0L,
    @SerialName("user_id") val userId: Long? = null,
    val slug: String = "",
    @SerialName("playback_url") val playbackUrl: String? = null,
    val chatroom: KickChatroomDto? = null,
    val user: KickUserDto? = null,
    val livestream: KickChannelLivestreamDto? = null,
)

@Serializable
internal data class KickChatroomDto(
    val id: Long = 0L,
)

@Serializable
internal data class KickChannelLivestreamDto(
    val id: Long = 0L,
    @SerialName("is_live") val isLive: Boolean = true,
    @SerialName("session_title") val sessionTitle: String = "",
    @SerialName("viewer_count") val viewerCount: Int = 0,
    @SerialName("start_time") val startTime: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val thumbnail: JsonElement? = null,
    val categories: List<KickCategoryDto> = emptyList(),
)

@Serializable
internal data class KickChatHistoryEnvelopeDto(
    val data: KickChatHistoryDataDto? = null,
)

@Serializable
internal data class KickChatHistoryDataDto(
    val messages: List<KickChatMessageDto> = emptyList(),
)

@Serializable
internal data class KickChatMessageDto(
    val id: String = "",
    val content: String = "",
    @SerialName("created_at") val createdAt: String? = null,
    val sender: KickChatSenderDto? = null,
)

@Serializable
internal data class KickChatSenderDto(
    val id: Long = 0L,
    val username: String = "",
    val slug: String = "",
    val identity: KickChatIdentityDto? = null,
)

@Serializable
internal data class KickChatIdentityDto(
    val color: String? = null,
    val badges: List<KickChatBadgeDto> = emptyList(),
)

@Serializable
internal data class KickChatBadgeDto(
    val type: String = "",
    val text: String = "",
)

@Serializable
internal data class KickPusherFrameDto(
    val event: String = "",
    val data: JsonElement? = null,
    val channel: String? = null,
)

@Serializable
internal data class KickPusherSubscribeDataDto(
    val auth: String,
    val channel: String,
)

@Serializable
internal data class KickPusherSubscribeFrameDto(
    val event: String,
    val data: KickPusherSubscribeDataDto,
)

@Serializable
internal data class KickSendChatRequestDto(
    @SerialName("broadcaster_user_id") val broadcasterUserId: Long,
    val content: String,
    val type: String,
)
