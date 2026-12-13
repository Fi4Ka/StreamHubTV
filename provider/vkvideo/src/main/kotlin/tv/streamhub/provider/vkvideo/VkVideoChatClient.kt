package tv.streamhub.provider.vkvideo

import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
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
import tv.streamhub.core.network.NetworkClientFactory
import tv.streamhub.core.network.ensureJsonPayload
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

internal class VkVideoChatClient(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val webSocketFactory: WebSocket.Factory = httpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val baseUrl: String = VkVideoLiveProvider.DEFAULT_BASE_URL,
    private val wsUrl: String = DEFAULT_WS_URL,
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val minHealthySessionMs: Long = DEFAULT_MIN_HEALTHY_SESSION_MS,
    private val handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
) {

    fun observeChat(channel: Channel): Flow<ChatMessage> = channelFlow {
        val slug = channel.slug.ifBlank { channel.id }.trim()
        val channelId = channel.id.ifBlank { slug }.trim()
        if (slug.isEmpty()) return@channelFlow

        val seenIds = BoundedIdSet(MAX_SEEN_MESSAGE_IDS)
        emitChatHistory(slug = slug, channelId = channelId, limit = INITIAL_HISTORY_LIMIT, seenIds = seenIds) { msg ->
            send(msg)
        }

        var failedConnectAttempts = 0
        while (currentCoroutineContext().isActive) {
            val wsChannel = fetchWsChatChannel(slug)
            val wsToken = if (wsChannel != null) fetchWsToken() else null

            if (wsChannel == null || wsToken == null) {
                pollFallbackLoop(
                    slug = slug,
                    channelId = channelId,
                    seenIds = seenIds,
                    maxCycles = WS_REUPGRADE_POLL_CYCLES,
                ) { msg -> send(msg) }
                failedConnectAttempts = 0
            } else {
                val sessionConnected = runWebSocketSession(
                    wsToken = wsToken,
                    wsChannel = wsChannel,
                    channelId = channelId,
                    seenIds = seenIds,
                    onChatMessage = { msg -> send(msg) },
                )

                if (sessionConnected) {
                    failedConnectAttempts = 0
                    delay(reconnectDelaysMs.firstOrNull() ?: FALLBACK_RECONNECT_MS)
                } else if (failedConnectAttempts < reconnectDelaysMs.size) {
                    val delayMs = reconnectDelaysMs[failedConnectAttempts]
                    failedConnectAttempts++
                    delay(delayMs)
                } else {
                    pollFallbackLoop(
                        slug = slug,
                        channelId = channelId,
                        seenIds = seenIds,
                        maxCycles = WS_REUPGRADE_POLL_CYCLES,
                    ) { msg -> send(msg) }
                    failedConnectAttempts = 0
                }
            }
        }
    }

    private suspend fun emitChatHistory(
        slug: String,
        channelId: String,
        limit: Int,
        seenIds: BoundedIdSet,
        emitMessage: suspend (ChatMessage) -> Unit,
    ) {
        val encodedSlug = encodeSlugPath(slug)
        val raw = executeGetSafe("$baseUrl/blog/$encodedSlug/public_video_stream/chat?limit=$limit") ?: return
        val messages = runCatching { VkVideoChatParser.parseChatHistory(channelId, raw) }.getOrDefault(emptyList())
        messages.forEach { message ->
            if (seenIds.markSeen(message.id)) {
                emitMessage(message)
            }
        }
    }

    private suspend fun pollFallbackLoop(
        slug: String,
        channelId: String,
        seenIds: BoundedIdSet,
        maxCycles: Int,
        emitMessage: suspend (ChatMessage) -> Unit,
    ) {
        var cycles = 0
        while (currentCoroutineContext().isActive && cycles < maxCycles) {
            emitChatHistory(
                slug = slug,
                channelId = channelId,
                limit = POLL_HISTORY_LIMIT,
                seenIds = seenIds,
                emitMessage = emitMessage,
            )
            cycles += 1
            delay(pollIntervalMs)
        }
    }

    private suspend fun runWebSocketSession(
        wsToken: String,
        wsChannel: String,
        channelId: String,
        seenIds: BoundedIdSet,
        onChatMessage: suspend (ChatMessage) -> Unit,
    ): Boolean = coroutineScope {
        val incomingFrames = CoroutineChannel<String>(
            capacity = WS_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val connectConfirmed = AtomicBoolean(false)
        val subscribeConfirmed = AtomicBoolean(false)
        val livedLongEnough = AtomicBoolean(minHealthySessionMs <= 0L)
        val closedSignal = CompletableDeferred<Unit>()

        val request = Request.Builder()
            .url(wsUrl)
            .header("Origin", ORIGIN_HEADER)
            .header("User-Agent", USER_AGENT)
            .build()

        val listener = createCentrifugoListener(
            wsToken = wsToken,
            wsChannel = wsChannel,
            connectConfirmed = connectConfirmed,
            subscribeConfirmed = subscribeConfirmed,
            incomingFrames = incomingFrames,
            closedSignal = closedSignal,
        )

        val webSocket = webSocketFactory.newWebSocket(request, listener)
        val handshakeWatchdogJob = launch {
            if (handshakeTimeoutMs > 0L) {
                delay(handshakeTimeoutMs)
                if ((!connectConfirmed.get() || !subscribeConfirmed.get()) && !closedSignal.isCompleted) {
                    runCatching { webSocket.cancel() }
                    incomingFrames.close()
                    closedSignal.complete(Unit)
                }
            }
        }
        val healthTimerJob = launch {
            if (minHealthySessionMs > 0L) {
                delay(minHealthySessionMs)
            }
            if (!closedSignal.isCompleted) {
                livedLongEnough.set(true)
            }
        }
        try {
            drainIncomingFrames(incomingFrames, channelId, seenIds, onChatMessage)
            closedSignal.await()
        } finally {
            handshakeWatchdogJob.cancel()
            healthTimerJob.cancel()
            incomingFrames.close()
            if (!currentCoroutineContext().isActive) {
                runCatching { webSocket.cancel() }
            } else {
                runCatching { webSocket.close(NORMAL_CLOSURE_CODE, "Chat observer closed") }
            }
        }
        connectConfirmed.get() && subscribeConfirmed.get() && livedLongEnough.get()
    }

    private suspend fun drainIncomingFrames(
        incomingFrames: CoroutineChannel<String>,
        channelId: String,
        seenIds: BoundedIdSet,
        onChatMessage: suspend (ChatMessage) -> Unit,
    ) {
        for (frameText in incomingFrames) {
            val parsed = VkVideoChatParser.parseCentrifugoFrameMessages(channelId, frameText)
            parsed.filter { seenIds.markSeen(it.id) }.forEach { msg -> onChatMessage(msg) }
        }
    }

    private fun createCentrifugoListener(
        wsToken: String,
        wsChannel: String,
        connectConfirmed: AtomicBoolean,
        subscribeConfirmed: AtomicBoolean,
        incomingFrames: CoroutineChannel<String>,
        closedSignal: CompletableDeferred<Unit>,
    ): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(CentrifugoProtocol.encodeConnectFrame(wsToken))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            var hasPotentialChatLine = false
            text.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                when {
                    line.isEmpty() -> Unit
                    VkVideoChatParser.isServerPing(line) -> webSocket.send("{}")
                    CentrifugoProtocol.isConnectAck(line) -> {
                        connectConfirmed.set(true)
                        webSocket.send(CentrifugoProtocol.encodeSubscribeFrame(wsChannel))
                    }
                    CentrifugoProtocol.isSubscribeAck(line) -> {
                        subscribeConfirmed.set(true)
                    }
                    CentrifugoProtocol.isCommandError(line) -> {
                        subscribeConfirmed.set(false)
                        webSocket.close(NORMAL_CLOSURE_CODE, "Centrifugo command error")
                        incomingFrames.close()
                        closedSignal.complete(Unit)
                    }
                    else -> hasPotentialChatLine = true
                }
            }
            if (hasPotentialChatLine) {
                incomingFrames.trySend(text)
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

    private suspend fun fetchWsChatChannel(slug: String): String? {
        val encodedSlug = encodeSlugPath(slug)
        val raw = executeGetSafe("$baseUrl/blog/$encodedSlug/public_video_stream") ?: return null
        return VkVideoChatParser.parseWsChatChannel(raw)
    }

    private fun encodeSlugPath(slug: String): String =
        URLEncoder.encode(slug, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private suspend fun fetchWsToken(): String? {
        val raw = executeGetSafe("$baseUrl/ws/connect") ?: return null
        return VkVideoChatParser.parseWsToken(raw)
    }

    private suspend fun executeGetSafe(url: String): String? = withContext(ioDispatcher) {
        try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Referer", "https://live.vkvideo.ru/")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            httpClient.newCall(request).executeAsync().use { response ->
                val body = response.body?.readBoundedUtf8().orEmpty()
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} for $url")
                }
                ensureJsonPayload(body, "VK Видео Live Chat")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private class BoundedIdSet(private val maxEntries: Int) {
        private val set = LinkedHashSet<String>(maxEntries)

        fun markSeen(id: String): Boolean {
            if (id.isEmpty() || id in set) return false
            if (set.size >= maxEntries) {
                val eldest = set.iterator().next()
                set.remove(eldest)
            }
            set.add(id)
            return true
        }
    }

    companion object {
        const val DEFAULT_WS_URL = "wss://pubsub.live.vkvideo.ru/connection/websocket"
        val DEFAULT_RECONNECT_DELAYS_MS: List<Long> = listOf(2_000L, 5_000L, 10_000L)
        const val DEFAULT_POLL_INTERVAL_MS: Long = 4_000L
        const val DEFAULT_MIN_HEALTHY_SESSION_MS: Long = 15_000L
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS: Long = 10_000L

        private const val INITIAL_HISTORY_LIMIT = 25
        private const val POLL_HISTORY_LIMIT = 15
        private const val WS_REUPGRADE_POLL_CYCLES = 20
        private const val MAX_SEEN_MESSAGE_IDS = 500
        private const val WS_BUFFER_CAPACITY = 128
        private const val NORMAL_CLOSURE_CODE = 1000
        private const val FALLBACK_RECONNECT_MS = 2_000L
        private const val ORIGIN_HEADER = "https://live.vkvideo.ru"
        private const val USER_AGENT = AppVersionConstants.USER_AGENT
    }
}
