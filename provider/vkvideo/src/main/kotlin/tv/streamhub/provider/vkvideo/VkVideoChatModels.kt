package tv.streamhub.provider.vkvideo

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import tv.streamhub.core.network.NetworkClientFactory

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
internal data class CentrifugoConnectCommandDto(
    val connect: CentrifugoConnectParamsDto,
    val id: Int,
)

@Serializable
internal data class CentrifugoConnectParamsDto(
    val token: String,
    val name: String,
)

@Serializable
internal data class CentrifugoSubscribeCommandDto(
    val subscribe: CentrifugoSubscribeParamsDto,
    val id: Int,
)

@Serializable
internal data class CentrifugoSubscribeParamsDto(
    val channel: String,
)

@Serializable
internal data class CentrifugoErrorDto(
    val code: Int = 0,
    val message: String = "",
)

@Serializable
internal data class CentrifugoEnvelopeDto(
    val id: Int = 0,
    val connect: JsonElement? = null,
    val subscribe: JsonElement? = null,
    val error: CentrifugoErrorDto? = null,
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

internal object CentrifugoProtocol {
    private const val CONNECT_CMD_ID = 1
    private const val SUBSCRIBE_CMD_ID = 2
    private val json: Json = NetworkClientFactory.defaultJson

    fun encodeConnectFrame(wsToken: String): String =
        json.encodeToString(
            CentrifugoConnectCommandDto(
                connect = CentrifugoConnectParamsDto(token = wsToken, name = "js"),
                id = CONNECT_CMD_ID,
            ),
        )

    fun encodeSubscribeFrame(wsChannel: String): String =
        json.encodeToString(
            CentrifugoSubscribeCommandDto(
                subscribe = CentrifugoSubscribeParamsDto(channel = wsChannel),
                id = SUBSCRIBE_CMD_ID,
            ),
        )

    fun isConnectAck(line: String): Boolean = runCatching {
        val envelope = json.decodeFromString<CentrifugoEnvelopeDto>(line)
        envelope.id == CONNECT_CMD_ID &&
            envelope.error == null &&
            (envelope.connect != null || envelope.result != null)
    }.getOrDefault(false)

    fun isSubscribeAck(line: String): Boolean = runCatching {
        val envelope = json.decodeFromString<CentrifugoEnvelopeDto>(line)
        envelope.id == SUBSCRIBE_CMD_ID && envelope.error == null
    }.getOrDefault(false)

    fun isCommandError(line: String): Boolean = runCatching {
        val envelope = json.decodeFromString<CentrifugoEnvelopeDto>(line)
        envelope.error != null && (envelope.id == CONNECT_CMD_ID || envelope.id == SUBSCRIBE_CMD_ID)
    }.getOrDefault(false)
}
