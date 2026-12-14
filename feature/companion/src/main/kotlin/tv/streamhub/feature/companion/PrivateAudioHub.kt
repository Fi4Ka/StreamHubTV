package tv.streamhub.feature.companion

import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Thread-safe low-latency binary audio packet hub for Night Mode 2.0 (`/ws/audio`).
 * Drops oldest packets under slow Wi-Fi backpressure so phone playback never accumulates lag.
 */
class PrivateAudioHub(
    private val maxClients: Int = MAX_AUDIO_WS_CLIENTS,
    private val onClientsCountChanged: (Int) -> Unit = {},
) {
    private val lock = Any()
    private val sessions = LinkedHashSet<WebSocketSession>()

    private val mutablePackets = MutableSharedFlow<ByteArray>(
        replay = 0,
        extraBufferCapacity = AUDIO_PACKET_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val packets: SharedFlow<ByteArray> = mutablePackets.asSharedFlow()

    private val mutableActiveAudioClients = MutableStateFlow(0)
    val activeAudioClients: StateFlow<Int> = mutableActiveAudioClients.asStateFlow()

    fun publish(packet: ByteArray): Boolean {
        if (packet.isEmpty()) return false
        return mutablePackets.tryEmit(packet)
    }

    fun register(session: WebSocketSession): Boolean {
        val newCount: Int
        synchronized(lock) {
            if (sessions.size >= maxClients && session !in sessions) {
                return false
            }
            sessions.add(session)
            newCount = sessions.size
            mutableActiveAudioClients.value = newCount
        }
        onClientsCountChanged(newCount)
        return true
    }

    fun unregister(session: WebSocketSession) {
        val newCount: Int
        val changed: Boolean
        synchronized(lock) {
            changed = sessions.remove(session)
            newCount = sessions.size
            mutableActiveAudioClients.value = newCount
        }
        if (changed) {
            onClientsCountChanged(newCount)
        }
    }

    fun clear() {
        val hadSessions: Boolean
        synchronized(lock) {
            hadSessions = sessions.isNotEmpty()
            sessions.clear()
            mutableActiveAudioClients.value = 0
        }
        if (hadSessions) {
            onClientsCountChanged(0)
        }
    }

    suspend fun closeAll(reason: String) {
        val snapshot: List<WebSocketSession>
        synchronized(lock) {
            snapshot = sessions.toList()
            sessions.clear()
            mutableActiveAudioClients.value = 0
        }
        if (snapshot.isNotEmpty()) {
            onClientsCountChanged(0)
        }
        snapshot.forEach { session ->
            withTimeoutOrNull(CLOSE_TIMEOUT_MS) {
                runCatching {
                    session.close(CloseReason(CloseReason.Codes.NORMAL, reason))
                }
            }
        }
    }

    companion object {
        const val AUDIO_PACKET_BUFFER_CAPACITY = 32
        const val MAX_AUDIO_WS_CLIENTS = 4
        private const val CLOSE_TIMEOUT_MS = 1_500L
    }
}

internal suspend fun DefaultWebSocketServerSession.handlePrivateAudioWebSocket(hub: PrivateAudioHub) {
    val senderJob = launch(start = CoroutineStart.UNDISPATCHED) {
        hub.packets.collect { packet ->
            val sent = runCatching { send(Frame.Binary(true, packet)) }.isSuccess
            if (!sent) {
                runCatching { close(CloseReason(CloseReason.Codes.GOING_AWAY, "Audio send failed")) }
            }
        }
    }
    if (!hub.register(this)) {
        senderJob.cancel()
        close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Too many audio clients"))
        return
    }
    try {
        for (frame in incoming) {
            frame.fin
        }
    } finally {
        senderJob.cancel()
        hub.unregister(this)
    }
}
