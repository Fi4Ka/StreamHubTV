package tv.streamhub.provider.twitch

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel as CoroutineChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

internal class TwitchIrcChatClient(
    private val webSocketFactory: WebSocket.Factory,
    private val wsUrl: String = DEFAULT_IRC_WS_URL,
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
    private val minHealthySessionMs: Long = DEFAULT_MIN_HEALTHY_SESSION_MS,
    private val nickProvider: () -> String = { "justinfan${Random.nextInt(10_000, 100_000)}" },
) {

    fun observeChat(channel: Channel): Flow<ChatMessage> = channelFlow {
        val login = channel.slug.ifBlank { channel.id }.trim().lowercase().removePrefix("#")
        val channelId = channel.id.ifBlank { login }.trim().lowercase()
        if (login.isEmpty()) return@channelFlow

        val seenIds = BoundedMessageIdSet(MAX_SEEN_IDS)
        var failedAttempts = 0

        while (currentCoroutineContext().isActive) {
            val healthy = runIrcSession(
                login = login,
                channelId = channelId,
                seenIds = seenIds,
                onMessage = { msg -> send(msg) },
            )
            if (!currentCoroutineContext().isActive) break

            if (healthy) {
                failedAttempts = 0
                delay(reconnectDelaysMs.firstOrNull() ?: FALLBACK_DELAY_MS)
            } else {
                val delayIdx = failedAttempts.coerceAtMost((reconnectDelaysMs.size - 1).coerceAtLeast(0))
                val backoffMs = reconnectDelaysMs.getOrElse(delayIdx) { FALLBACK_DELAY_MS }
                failedAttempts++
                delay(backoffMs)
            }
        }
    }

    private suspend fun runIrcSession(
        login: String,
        channelId: String,
        seenIds: BoundedMessageIdSet,
        onMessage: suspend (ChatMessage) -> Unit,
    ): Boolean = coroutineScope {
        val incomingPrivMsgLines = CoroutineChannel<String>(capacity = LINE_BUFFER_CAPACITY)
        val joinConfirmed = AtomicBoolean(false)
        val livedLongEnough = AtomicBoolean(minHealthySessionMs <= 0L)
        val closedSignal = CompletableDeferred<Unit>()

        val request = Request.Builder()
            .url(wsUrl)
            .header("Origin", "https://www.twitch.tv")
            .header("User-Agent", TwitchProvider.USER_AGENT)
            .build()

        val listener = createIrcWebSocketListener(
            login = login,
            nick = nickProvider(),
            joinConfirmed = joinConfirmed,
            incomingPrivMsgLines = incomingPrivMsgLines,
            closedSignal = closedSignal,
        )

        val webSocket = webSocketFactory.newWebSocket(request, listener)
        val healthJob = launch {
            if (minHealthySessionMs > 0L) {
                delay(minHealthySessionMs)
            }
            if (!closedSignal.isCompleted) {
                livedLongEnough.set(true)
            }
        }

        try {
            for (rawLine in incomingPrivMsgLines) {
                val parsed = TwitchIrcParser.parsePrivMsg(channelId = channelId, rawLine = rawLine)
                if (parsed != null && seenIds.markSeen(parsed.id)) {
                    onMessage(parsed)
                }
            }
            closedSignal.await()
        } finally {
            healthJob.cancel()
            incomingPrivMsgLines.close()
            runCatching { webSocket.close(NORMAL_CLOSURE_CODE, "Twitch chat observer closed") }
        }

        joinConfirmed.get() && livedLongEnough.get()
    }

    private fun createIrcWebSocketListener(
        login: String,
        nick: String,
        joinConfirmed: AtomicBoolean,
        incomingPrivMsgLines: CoroutineChannel<String>,
        closedSignal: CompletableDeferred<Unit>,
    ): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("CAP REQ :twitch.tv/tags twitch.tv/commands")
            webSocket.send("PASS SCHMOOPIIE")
            webSocket.send("NICK $nick")
            webSocket.send("JOIN #$login")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            text.lineSequence().forEach { rawLine ->
                val line = rawLine.trimEnd('\r')
                when {
                    line.isEmpty() -> Unit
                    TwitchIrcParser.isPing(line) -> webSocket.send(TwitchIrcParser.buildPongReply(line))
                    line.contains(" JOIN #$login") -> joinConfirmed.set(true)
                    line.contains(" PRIVMSG ") -> {
                        joinConfirmed.set(true)
                        incomingPrivMsgLines.trySend(line)
                    }
                    line.endsWith(" RECONNECT") || line == "RECONNECT" -> {
                        webSocket.close(NORMAL_CLOSURE_CODE, "Server requested reconnect")
                        incomingPrivMsgLines.close()
                        closedSignal.complete(Unit)
                    }
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
            incomingPrivMsgLines.close()
            closedSignal.complete(Unit)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            incomingPrivMsgLines.close()
            closedSignal.complete(Unit)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            incomingPrivMsgLines.close()
            closedSignal.complete(Unit)
        }
    }

    private class BoundedMessageIdSet(private val maxEntries: Int) {
        private val set = LinkedHashSet<String>(maxEntries)

        fun markSeen(id: String): Boolean {
            if (id.isEmpty() || id in set) return false
            if (set.size >= maxEntries) {
                val iterator = set.iterator()
                if (iterator.hasNext()) {
                    iterator.next()
                    iterator.remove()
                }
            }
            set.add(id)
            return true
        }
    }

    companion object {
        const val DEFAULT_IRC_WS_URL = "wss://irc-ws.chat.twitch.tv:443"
        val DEFAULT_RECONNECT_DELAYS_MS: List<Long> = listOf(2_000L, 5_000L, 10_000L)
        const val DEFAULT_MIN_HEALTHY_SESSION_MS: Long = 15_000L

        private const val MAX_SEEN_IDS = 500
        private const val LINE_BUFFER_CAPACITY = 256
        private const val NORMAL_CLOSURE_CODE = 1000
        private const val FALLBACK_DELAY_MS = 5_000L
    }
}
