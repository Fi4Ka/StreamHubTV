package tv.streamhub.provider.vkvideo

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class VkWsConnectResponse(
    val token: String = "",
    val data: VkWsTokenDataDto? = null,
)

@Serializable
internal data class VkWsTokenDataDto(
    val token: String = "",
)

@Serializable
internal data class VkStreamChatMetaDto(
    val wsChatChannel: String = "",
    val isOnline: Boolean = false,
    val error: String? = null,
)

@Serializable
internal data class VkChatHistoryResponse(
    val data: List<VkChatMessageDto> = emptyList(),
)

@Serializable
internal data class VkChatMessageDto(
    val id: Long = 0L,
    val createdAt: Long = 0L,
    val isDeleted: Boolean = false,
    val author: VkChatAuthorDto? = null,
    val data: List<VkChatBlockDto> = emptyList(),
)

@Serializable
internal data class VkChatAuthorDto(
    val id: Long = 0L,
    val displayName: String = "",
    val nick: String = "",
    val name: String = "",
    val nickColor: Int = 0,
    val roles: List<VkChatBadgeItemDto> = emptyList(),
    val badges: List<VkChatBadgeItemDto> = emptyList(),
)

@Serializable
internal data class VkChatBadgeItemDto(
    val id: String = "",
    val name: String = "",
    val title: String = "",
    val smallUrl: String = "",
    val mediumUrl: String = "",
    val largeUrl: String = "",
)

@Serializable
internal data class VkChatBlockDto(
    val type: String = "",
    val content: String = "",
    val modificator: String = "",
    val id: String = "",
    val name: String = "",
    val smallUrl: String = "",
    val mediumUrl: String = "",
    val largeUrl: String = "",
    val isAnimated: Boolean = false,
    val displayName: String = "",
    val nick: String = "",
    val url: String = "",
)

@Serializable
internal data class CentrifugoEnvelopeDto(
    val id: Int = 0,
    val connect: JsonElement? = null,
    val push: CentrifugoPushDto? = null,
    val result: CentrifugoResultDto? = null,
)

@Serializable
internal data class CentrifugoPushDto(
    val channel: String = "",
    val pub: CentrifugoPubDto? = null,
    val data: JsonElement? = null,
)

@Serializable
internal data class CentrifugoPubDto(
    val data: JsonElement? = null,
)

@Serializable
internal data class CentrifugoResultDto(
    val channel: String = "",
    val data: JsonElement? = null,
)

@Serializable
internal data class CentrifugoEventPayloadDto(
    val type: String = "",
    val data: VkChatMessageDto? = null,
)
