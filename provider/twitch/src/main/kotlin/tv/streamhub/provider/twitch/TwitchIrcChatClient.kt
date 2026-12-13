package tv.streamhub.provider.twitch

import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel as CoroutineChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.network.AppVersionConstants

internal data class ValidatedIrcSendParams(
    val login: String,
    val nick: String,
    val cleanToken: String,
    val sanitizedText: String,
)

internal object TwitchIrcSendCodec {
    const val MAX_CHAT_MESSAGE_LENGTH = 500
    const val DEFAULT_SENDER_NICK = "streamhub_user"
    private val IRC_WELCOME_001_REGEX = Regex("(^|\\s)001\\s")
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun sanitizeChatText(raw: String): String =
        raw.replace("\r", "")
            .replace("\n", "")
            .replace("\u0000", "")
            .trim()

    fun sanitizeOAuthToken(raw: String): String {
        val stripped = raw
            .replace("\r", "")
            .replace("\n", "")
            .replace("\u0000", "")
            .trim()
        val withoutPrefix = if (stripped.startsWith("oauth:", ignoreCase = true)) {
            stripped.substring("oauth:".length).trim()
        } else {
            stripped
        }
        return if (WHITESPACE_REGEX.containsMatchIn(withoutPrefix)) "" else withoutPrefix
    }

    fun sanitizeIrcNick(raw: String): String =
        raw.replace("\r", "")
            .replace("\n", "")
            .replace("\u0000", "")
            .replace(WHITESPACE_REGEX, "")
            .trim()
            .lowercase(Locale.ROOT)
            .ifBlank { DEFAULT_SENDER_NICK }

    fun sanitizeChannelLogin(raw: String): String =
        raw.replace("\r", "")
            .replace("\n", "")
            .replace("\u0000", "")
            .replace(WHITESPACE_REGEX, "")
            .trim()
            .lowercase(Locale.ROOT)
            .removePrefix("#")

    fun validateParams(
        channel: Channel,
        rawText: String,
        authToken: PlatformAuthToken,
    ): ValidatedIrcSendParams {
        val login = sanitizeChannelLogin(channel.slug.ifBlank { channel.id })
        require(login.isNotEmpty()) { "Не указан логин канала Twitch" }

        val sanitizedText = sanitizeChatText(rawText)
        require(sanitizedText.isNotEmpty()) { "Сообщение не может быть пустым" }
        require(sanitizedText.length <= MAX_CHAT_MESSAGE_LENGTH) {
            "Сообщение превышает лимит $MAX_CHAT_MESSAGE_LENGTH символов"
        }

        val cleanToken = sanitizeOAuthToken(authToken.token)
        require(cleanToken.isNotEmpty()) { "Не указан корректный OAuth-токен Twitch" }

        val nick = sanitizeIrcNick(authToken.username)
        return ValidatedIrcSendParams(
            login = login,
            nick = nick,
            cleanToken = cleanToken,
            sanitizedText = sanitizedText,
        )
    }

    fun buildPassFrame(cleanToken: String): String = "PASS oauth:$cleanToken"

    fun buildNickFrame(nick: String): String = "NICK $nick"

    fun buildPrivMsgFrame(login: String, sanitizedText: String): String =
        "PRIVMSG #$login :$sanitizedText"

    fun isIrcWelcome001(line: String): Boolean =
        IRC_WELCOME_001_REGEX.containsMatchIn(line)

    fun isAuthFailureNotice(line: String): Boolean =
        line.contains("Login authentication failed", ignoreCase = true) ||
            line.contains("Improperly formatted auth", ignoreCase = true) ||
            line.contains("Login unsuccessful", ignoreCase = true)
}

private val TWITCH_REJECTION_MESSAGES: Map<String, String> = mapOf(
    "msg_banned" to "Вы заблокированы в чате этого канала",
    "msg_timedout" to "Вам выдан тайм-аут в чате этого канала",
    "msg_slowmode" to "Включён медленный режим чата, подождите немного",
    "msg_subsonly" to "Чат доступен только для подписчиков канала",
    "msg_followersonly" to "Чат доступен только для фолловеров канала",
    "msg_followersonly_followed" to "Чат доступен только для фолловеров канала",
    "msg_followersonly_zero" to "Чат доступен только для фолловеров канала",
    "msg_emoteonly" to "В чате разрешены только смайлы",
    "msg_duplicate" to "Нельзя отправлять одинаковые сообщения подряд",
    "msg_ratelimit" to "Слишком частая отправка сообщений в чат Twitch",
    "msg_verified_email" to "Для общения в этом чате требуется подтверждённый email Twitch",
    "msg_rejected" to "Сообщение отклонено модерацией (AutoMod)",
    "msg_rejected_mandatory" to "Сообщение отклонено модерацией (AutoMod)",
)

internal fun extractTwitchChatRejectionOrNull(line: String): String? {
    if (!line.contains(" NOTICE ")) return null
    val msgId = extractIrcTagValue(line, "msg-id") ?: return null
    val known = TWITCH_REJECTION_MESSAGES[msgId]
    if (known != null) return known
    return if (msgId.startsWith("msg_")) {
        line.substringAfter(" NOTICE ", "").substringAfter(" :", "").trim()
            .ifBlank { "Twitch отклонил сообщение ($msgId)" }
    } else {
        null
    }
}

private fun extractIrcTagValue(line: String, key: String): String? {
    if (!line.startsWith('@')) return null
    val tagsPart = line.substring(1).substringBefore(' ')
    return tagsPart.split(';')
        .firstOrNull { it.startsWith("$key=") }
        ?.substringAfter('=')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

internal class TwitchIrcChatClient(
    private val webSocketFactory: WebSocket.Factory,
    private val wsUrl: String = DEFAULT_IRC_WS_URL,
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
    private val minHealthySessionMs: Long = DEFAULT_MIN_HEALTHY_SESSION_MS,
    private val handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
    private val authTimeoutMs: Long = DEFAULT_AUTH_TIMEOUT_MS,
    private val sendSettleDelayMs: Long = DEFAULT_SEND_SETTLE_DELAY_MS,
    private val nickProvider: () -> String = { "justinfan${Random.nextInt(10_000, 100_000)}" },
) {

    fun observeChat(channel: Channel): Flow<ChatMessage> = channelFlow {
        val login = TwitchIrcSendCodec.sanitizeChannelLogin(channel.slug.ifBlank { channel.id })
        val channelId = channel.id.ifBlank { login }.trim().lowercase(Locale.ROOT)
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

    suspend fun sendChatMessage(
        channel: Channel,
        text: String,
        authToken: PlatformAuthToken,
    ): Result<Unit> = runCatching {
        val params = TwitchIrcSendCodec.validateParams(channel, text, authToken)
        val authSignal = CompletableDeferred<Unit>()
        val postSendRejection = CompletableDeferred<String>()
        val request = buildIrcRequest()
        val listener = createSendWebSocketListener(params, authSignal, postSendRejection)
        val webSocket = webSocketFactory.newWebSocket(request, listener)

        try {
            try {
                withTimeout(authTimeoutMs) {
                    authSignal.await()
                }
            } catch (timeout: TimeoutCancellationException) {
                throw IOException("Превышено время ожидания авторизации Twitch IRC", timeout)
            }

            val privMsgFrame = TwitchIrcSendCodec.buildPrivMsgFrame(params.login, params.sanitizedText)
            if (!webSocket.send(privMsgFrame)) {
                throw IOException("Не удалось отправить сообщение в чат Twitch")
            }
            if (sendSettleDelayMs > 0L) {
                val rejection = withTimeoutOrNull(sendSettleDelayMs) {
                    postSendRejection.await()
                }
                if (rejection != null) {
                    throw IOException(rejection)
                }
            }
        } finally {
            if (!currentCoroutineContext().isActive) {
                runCatching { webSocket.cancel() }
            } else {
                runCatching { webSocket.close(NORMAL_CLOSURE_CODE, "Twitch chat message sent") }
            }
        }
    }.onFailure { if (it is CancellationException) throw it }

    private fun buildIrcRequest(): Request = Request.Builder()
        .url(wsUrl)
        .header("Origin", "https://www.twitch.tv")
        .header("User-Agent", AppVersionConstants.USER_AGENT)
        .build()

    private suspend fun runIrcSession(
        login: String,
        channelId: String,
        seenIds: BoundedMessageIdSet,
        onMessage: suspend (ChatMessage) -> Unit,
    ): Boolean = coroutineScope {
        val incomingPrivMsgLines = CoroutineChannel<String>(
            capacity = LINE_BUFFER_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val joinConfirmed = AtomicBoolean(false)
        val livedLongEnough = AtomicBoolean(minHealthySessionMs <= 0L)
        val closedSignal = CompletableDeferred<Unit>()

        val request = buildIrcRequest()
        val listener = createIrcWebSocketListener(
            login = login,
            nick = nickProvider(),
            joinConfirmed = joinConfirmed,
            incomingPrivMsgLines = incomingPrivMsgLines,
            closedSignal = closedSignal,
        )

        val webSocket = webSocketFactory.newWebSocket(request, listener)
        val handshakeWatchdogJob = launch {
            if (handshakeTimeoutMs > 0L) {
                delay(handshakeTimeoutMs)
                if (!joinConfirmed.get() && !closedSignal.isCompleted) {
                    runCatching { webSocket.cancel() }
                    incomingPrivMsgLines.close()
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
            for (rawLine in incomingPrivMsgLines) {
                val parsed = TwitchIrcParser.parsePrivMsg(channelId = channelId, rawLine = rawLine)
                    ?: TwitchIrcParser.parseUserNotice(channelId = channelId, rawLine = rawLine)
                if (parsed != null && seenIds.markSeen(parsed.id)) {
                    onMessage(parsed)
                }
            }
            closedSignal.await()
        } finally {
            handshakeWatchdogJob.cancel()
            healthJob.cancel()
            incomingPrivMsgLines.close()
            if (!currentCoroutineContext().isActive) {
                runCatching { webSocket.cancel() }
            } else {
                runCatching { webSocket.close(NORMAL_CLOSURE_CODE, "Twitch chat observer closed") }
            }
        }

        joinConfirmed.get() && livedLongEnough.get()
    }

    private fun createSendWebSocketListener(
        params: ValidatedIrcSendParams,
        authSignal: CompletableDeferred<Unit>,
        postSendRejection: CompletableDeferred<String>,
    ): WebSocketListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("CAP REQ :twitch.tv/commands twitch.tv/tags")
            webSocket.send(TwitchIrcSendCodec.buildPassFrame(params.cleanToken))
            webSocket.send(TwitchIrcSendCodec.buildNickFrame(params.nick))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            text.lineSequence().forEach { rawLine ->
                val line = rawLine.trimEnd('\r')
                when {
                    line.isEmpty() -> Unit
                    TwitchIrcParser.isPing(line) -> webSocket.send(TwitchIrcParser.buildPongReply(line))
                    TwitchIrcSendCodec.isAuthFailureNotice(line) -> {
                        authSignal.completeExceptionally(
                            IOException("Ошибка авторизации Twitch IRC: проверьте OAuth-токен"),
                        )
                    }
                    TwitchIrcSendCodec.isIrcWelcome001(line) -> authSignal.complete(Unit)
                    else -> {
                        extractTwitchChatRejectionOrNull(line)?.let { reason ->
                            postSendRejection.complete(reason)
                        }
                    }
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(code, reason)
            if (!authSignal.isCompleted) {
                authSignal.completeExceptionally(
                    IOException("Соединение с чатом Twitch закрыто ($code)"),
                )
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (!authSignal.isCompleted) {
                authSignal.completeExceptionally(
                    IOException("Соединение с чатом Twitch закрыто ($code)"),
                )
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!authSignal.isCompleted) {
                authSignal.completeExceptionally(
                    IOException("Ошибка подключения к чату Twitch: ${t.message ?: "WebSocket error"}", t),
                )
            }
        }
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
                    line.contains(" PRIVMSG ") || line.contains(" USERNOTICE ") -> {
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
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_AUTH_TIMEOUT_MS: Long = 8_000L
        const val DEFAULT_SEND_SETTLE_DELAY_MS: Long = 500L

        private const val MAX_SEEN_IDS = 500
        private const val LINE_BUFFER_CAPACITY = 256
        private const val NORMAL_CLOSURE_CODE = 1000
        private const val FALLBACK_DELAY_MS = 5_000L
    }
}
