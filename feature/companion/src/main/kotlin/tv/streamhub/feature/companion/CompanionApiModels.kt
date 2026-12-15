package tv.streamhub.feature.companion

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.FavoriteChannel

@Serializable
internal data class CompanionActiveChannelDto(
    val platform: String,
    val slug: String,
    val displayName: String,
    val title: String,
)

@Serializable
internal data class CompanionEmoteDto(
    val code: String,
    val imageUrl: String,
)

@Serializable
internal data class BuiltinOAuthStatusDto(
    val twitch: Boolean = false,
    val kick: Boolean = false,
    val vk: Boolean = false,
    val relayUrl: String = "",
)

@Serializable
internal data class CompanionStateResponse(
    val favorites: List<FavoriteChannel>,
    val settings: AppSettings,
    val tokens: Map<String, MaskedTokenStatusDto>,
    val activeChannel: CompanionActiveChannelDto? = null,
    val channelEmotes: List<CompanionEmoteDto> = emptyList(),
    val privateListeningEnabled: Boolean = false,
    val builtinOAuth: BuiltinOAuthStatusDto = BuiltinOAuthStatusDto(),
)

@Serializable
internal data class MaskedTokenStatusDto(
    val configured: Boolean,
    val username: String = "",
    val updatedAtEpochMs: Long = 0L,
)

@Serializable
internal data class SavedTokenStatusResponse(
    val platform: String,
    val configured: Boolean,
    val username: String,
    val updatedAtEpochMs: Long,
)

@Serializable
internal data class AddFavoriteRequest(
    val input: String = "",
    val platform: String? = null,
    val displayName: String? = null,
)

@Serializable
internal data class SaveTokenRequest(
    val platform: String = "",
    val token: String = "",
    val username: String? = null,
)

@Serializable
internal data class RemoteSearchRequest(
    val query: String = "",
)

@Serializable
internal data class RemoteOpenRequest(
    val platform: String = "",
    val slug: String = "",
    val displayName: String? = null,
)

@Serializable
internal data class RemoteControlRequest(
    val action: String = "",
)

@Serializable
internal data class SendChatRequest(
    val text: String = "",
)

@Serializable
internal data class SendChatResponse(
    val sent: Boolean = true,
)

@Serializable
internal data class ImportBackupResponse(
    val importedFavorites: Int,
)

@Serializable
internal data class AcceptedResponse(
    val accepted: Boolean = true,
)

@Serializable
internal data class PassportRequest(
    val passport: String = "",
)

@Serializable
internal data class PassportResponse(
    val passport: String,
    val favoritesCount: Int,
)

@Serializable
internal data class CompanionChatMessageDto(
    val id: String,
    val platform: String,
    val author: String,
    val color: String,
    val text: String,
)

@Serializable
internal data class CompanionChatBatchEvent(
    val type: String = "chat_batch",
    val messages: List<CompanionChatMessageDto>,
)

@Serializable
internal data class ErrorResponse(
    val error: String,
)

internal class CompanionWsHub(
    private val maxClients: Int = MAX_WS_CLIENTS,
    private val onClientsCountChanged: (Int) -> Unit,
) {
    private val sessions: MutableSet<WebSocketSession> =
        Collections.newSetFromMap(ConcurrentHashMap())

    fun register(session: WebSocketSession): Boolean {
        if (sessions.size >= maxClients) {
            return false
        }
        sessions.add(session)
        onClientsCountChanged(sessions.size)
        return true
    }

    fun unregister(session: WebSocketSession) {
        sessions.remove(session)
        onClientsCountChanged(sessions.size)
    }

    suspend fun closeAll(reason: String) {
        val snapshot = sessions.toList()
        sessions.clear()
        onClientsCountChanged(0)
        snapshot.forEach { session ->
            withTimeoutOrNull(SEND_TIMEOUT_MS) {
                runCatching {
                    session.close(CloseReason(CloseReason.Codes.NORMAL, reason))
                }
            }
        }
    }

    fun clear() {
        sessions.clear()
        onClientsCountChanged(0)
    }

    suspend fun broadcastStateUpdated() {
        broadcastTextPayload(STATE_UPDATED_PAYLOAD)
    }

    suspend fun broadcastChatBatch(payloadJson: String) {
        if (sessions.isEmpty()) return
        broadcastTextPayload(payloadJson)
    }

    private suspend fun broadcastTextPayload(payload: String) {
        val snapshot = sessions.toList()
        snapshot.forEach { session ->
            val sent = withTimeoutOrNull(SEND_TIMEOUT_MS) {
                runCatching {
                    session.send(Frame.Text(payload))
                }.isSuccess
            } == true
            if (!sent) {
                unregister(session)
                withTimeoutOrNull(SEND_TIMEOUT_MS) {
                    runCatching {
                        session.close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Send timeout"))
                    }
                }
            }
        }
    }

    companion object {
        const val MAX_WS_CLIENTS = 8
        private const val SEND_TIMEOUT_MS = 2_000L
        private const val STATE_UPDATED_PAYLOAD = """{"type":"state_updated"}"""
    }
}
