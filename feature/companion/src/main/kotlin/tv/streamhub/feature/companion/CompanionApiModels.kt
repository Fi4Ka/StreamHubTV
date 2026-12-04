package tv.streamhub.feature.companion

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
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
internal data class CompanionStateResponse(
    val favorites: List<FavoriteChannel>,
    val settings: AppSettings,
    val tokens: Map<String, MaskedTokenStatusDto>,
    val activeChannel: CompanionActiveChannelDto? = null,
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
internal data class ErrorResponse(
    val error: String,
)

internal class CompanionWsHub(
    private val onClientsCountChanged: (Int) -> Unit,
) {
    private val sessions: MutableSet<WebSocketSession> =
        Collections.newSetFromMap(ConcurrentHashMap())

    fun register(session: WebSocketSession) {
        sessions.add(session)
        onClientsCountChanged(sessions.size)
    }

    fun unregister(session: WebSocketSession) {
        sessions.remove(session)
        onClientsCountChanged(sessions.size)
    }

    fun clear() {
        sessions.clear()
        onClientsCountChanged(0)
    }

    suspend fun broadcastStateUpdated() {
        val snapshot = sessions.toList()
        snapshot.forEach { session ->
            val sent = runCatching {
                session.send(Frame.Text(STATE_UPDATED_PAYLOAD))
            }.isSuccess
            if (!sent) {
                unregister(session)
            }
        }
    }

    companion object {
        private const val STATE_UPDATED_PAYLOAD = """{"type":"state_updated"}"""
    }
}
