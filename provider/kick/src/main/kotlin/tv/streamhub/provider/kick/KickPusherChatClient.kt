package tv.streamhub.provider.kick

import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel as CoroutineChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.network.AppVersionConstants
import tv.streamhub.core.network.ensureJsonPayload
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

internal class KickPusherChatClient(
    private val httpClient: OkHttpClient,
    private val webSocketFactory: WebSocket.Factory = httpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val baseUrl: String = KickProvider.DEFAULT_BASE_URL,
    private val pusherWsUrl: String = DEFAULT_PUSHER_WS_URL,
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
    private val minHealthySessionMs: Long = DEFAULT_MIN_HEALTHY_SESSION_MS,
    private val handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
) {

    fun observeChat(channel: Channel): Flow<ChatMessage> = channelFlow {
        val slug = channel.slug.ifBlank { channel.id }.trim().lowercase()
        val channelKey = channel.id.ifBlank { slug }.trim().lowercase()
        if (slug.isEmpty()) return@channelFlow

        val seenIds = BoundedIdSet(MAX_SEEN_IDS)
        var historyLoaded = false
        var failedAttempts = 0

        while (currentCoroutineContext().isActive) {
            val chatMeta = fetchChatMeta(slug)
            if (chatMeta == null) {
                val delayMs = backoffForAttempt(failedAttempts)
                failedAttempts++
                delay(delayMs)
            } else {
                if (!historyLoaded) {
                    emitInitialHistory(
                        numericChannelId = chatMeta.channelId,
                        channelKey = channelKey,
                        seenIds = seenIds,
                        onMessage = { msg -> send(msg) },
                    )
                    historyLoaded = true
                }

                val healthy = runPusherSession(
                    chatroomId = chatMeta.chatroomId,
                    channelKey = channelKey,
                    seenIds = seenIds,
                    onMessage = { msg -> send(msg) },
                )
                if (!currentCoroutineContext().isActive) break

                if (healthy) {
                    failedAttempts = 0
                    delay(reconnectDelaysMs.firstOrNull() ?: FALLBACK_DELAY_MS)
                } else {
                    val delayMs = backoffForAttempt(failedAttempts)
                    failedAttempts++
                    delay(delayMs)
                }
            }
        }
    }

    private suspend fun fetchChatMeta(slug: String): KickChannelChatMeta? {
        val encodedSlug = URLEncoder.encode(slug, UTF_8_NAME)
        val raw = executeGetSafe("$baseUrl/api/v2/channels/$encodedSlug") ?: return null
        return KickParsers.parseChannelChatMeta(raw)
    }

    private suspend fun emitInitialHistory(
        numericChannelId: Long,
        channelKey: String,
        seenIds: BoundedIdSet,
        onMessage: suspend (ChatMessage) -> Unit,
    ) {
        val raw = executeGetSafe("$baseUrl/api/v2/channels/$numericChannelId/messages") ?: return
        val messages = runCatching { KickChatParser.parseChatHistory(channelKey, raw) }
            .getOrDefault(emptyList())
        messages.forEach { msg ->
            if (seenIds.markSeen(msg.id)) {
                onMessage(msg)
            }
        }
    }

    private suspend fun runPusherSession(
        chatroomId: Long,
        channelKey: String,
        seenIds: BoundedIdSet,
        onMessage: suspend (ChatMessage) -> Unit,
    ): Boolean = coroutineScope {
        val incomingFrames = CoroutineChannel<String>(
            capacity = FRAME_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val subscribeSent = AtomicBoolean(false)
        val livedLongEnough = AtomicBoolean(minHealthySessionMs <= 0L)
        val closedSignal = CompletableDeferred<Unit>()

        val request = Request.Builder()
            .url(pusherWsUrl)
            .header("Origin", "https://kick.com")
            .header("User-Agent", AppVersionConstants.USER_AGENT)
            .build()

        val listener = createPusherListener(
            chatroomId = chatroomId,
            subscribeSent = subscribeSent,
            incomingFrames = incomingFrames,
            closedSignal = closedSignal,
        )

        val webSocket = webSocketFactory.newWebSocket(request, listener)
        val handshakeWatchdogJob = launch {
            if (handshakeTimeoutMs > 0L) {
                delay(handshakeTimeoutMs)
                if (!subscribeSent.get() && !closedSignal.isCompleted) {
                    runCatching { webSocket.cancel() }
                    incomingFrames.close()
                    closedSignal.complete(Unit)
                }
            }
        }
        val healthJob = launch {
            if (minHealthySessionMs > 0L) {
                delay(minHealthySessionMs)
            }
            if (!closedSignal.isCompleted) {
                livedLongEnough.set(true)
            }
        }

        try {
            for (rawFrame in incomingFrames) {
                val parsed = KickChatParser.parsePusherChatMessage(channelKey, rawFrame)
                if (parsed != null && seenIds.markSeen(parsed.id)) {
                    onMessage(parsed)
                }
            }
            closedSignal.await()
        } finally {
            handshakeWatchdogJob.cancel()
            healthJob.cancel()
            incomingFrames.close()
            if (!currentCoroutineContext().isActive) {
                runCatching { webSocket.cancel() }
            } else {
                runCatching { webSocket.close(NORMAL_CLOSURE_CODE, "Kick chat observer closed") }
            }
        }

        subscribeSent.get() && livedLongEnough.get()
    }

    private fun createPusherListener(
        chatroomId: Long,
        subscribeSent: AtomicBoolean,
        incomingFrames: CoroutineChannel<String>,
        closedSignal: CompletableDeferred<Unit>,
    ): WebSocketListener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            when (val eventName = KickChatParser.parsePusherEventName(text)) {
                "pusher:connection_established" -> {
                    webSocket.send(KickChatParser.buildSubscribeFrame(chatroomId))
                    subscribeSent.set(true)
                }
                "pusher_internal:subscription_succeeded" -> subscribeSent.set(true)
                "pusher:ping" -> webSocket.send(KickChatParser.PUSHER_PONG_FRAME)
                "pusher:error" -> {
                    webSocket.close(NORMAL_CLOSURE_CODE, "Pusher protocol error")
                    incomingFrames.close()
                    closedSignal.complete(Unit)
                }
                else -> {
                    if (eventName != null && eventName.endsWith("ChatMessageEvent")) {
                        incomingFrames.trySend(text)
                    }
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
            incomingFrames.close()
            closedSignal.complete(Unit)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            incomingFrames.close()
            closedSignal.complete(Unit)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            incomingFrames.close()
            closedSignal.complete(Unit)
        }
    }

    private suspend fun executeGetSafe(url: String): String? = withContext(ioDispatcher) {
        runCatching {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .get()
                .build()

            httpClient.newCall(request).executeAsync().use { response ->
                val body = response.body?.readBoundedUtf8().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("Kick HTTP ${response.code}")
                }
                ensureJsonPayload(body, "Kick Chat")
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    private fun backoffForAttempt(attempt: Int): Long {
        val safeIdx = attempt.coerceIn(0, (reconnectDelaysMs.size - 1).coerceAtLeast(0))
        return reconnectDelaysMs.getOrElse(safeIdx) { FALLBACK_DELAY_MS }
    }

    private class BoundedIdSet(private val maxEntries: Int) {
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
        const val DEFAULT_PUSHER_WS_URL =
            "wss://ws-us2.pusher.com/app/32cbd69e4b950bf97679?protocol=7&client=js&version=8.4.0-rc2&flash=false"
        val DEFAULT_RECONNECT_DELAYS_MS: List<Long> = listOf(2_000L, 5_000L, 10_000L)
        const val DEFAULT_MIN_HEALTHY_SESSION_MS: Long = 15_000L
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS: Long = 10_000L

        private const val UTF_8_NAME = "UTF-8"
        private const val MAX_SEEN_IDS = 500
        private const val FRAME_BUFFER_CAPACITY = 256
        private const val NORMAL_CLOSURE_CODE = 1000
        private const val FALLBACK_DELAY_MS = 5_000L
    }
}
