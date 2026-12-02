package tv.streamhub.provider.vkvideo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.domain.model.Platform
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class VkVideoChatTest {

    @Test
    fun `parseChatHistory orders oldest first, skips deleted, unwraps tuples, smiles, mentions, badges`() {
        val raw = loadFixture("vk_chat_history.json")
        val messages = VkVideoChatParser.parseChatHistory("rasty_airsoft", raw)

        assertEquals(2, messages.size)

        // Oldest first (id 734260380 createdAt 1796220410)
        val first = messages[0]
        assertEquals("734260380", first.id)
        assertEquals("FirstViewer", first.authorName)
        assertEquals("@rasty_airsoft удачного рейда! https://live.vkvideo.ru/rasty_airsoft", first.text)
        assertEquals(1_796_220_410_000L, first.timestampEpochMs)

        // Second (id 734260382 createdAt 1796220420)
        val second = messages[1]
        assertEquals("734260382", second.id)
        assertEquals("TarkovLegend", second.authorName)
        assertEquals("Всем привет в чате! :vkFire:", second.text)
        assertEquals(2, second.badges.size)
        assertEquals("moderator", second.badges[0].id)
        assertEquals("sub_6m", second.badges[1].id)

        val nativeEmote = second.emotes.single()
        assertEquals(EmoteProvider.NATIVE, nativeEmote.provider)
        assertEquals(":vkFire:", nativeEmote.code)
        assertTrue(nativeEmote.isAnimated)
        assertEquals("https://images.live.vkvideo.ru/smiles/fire_2x.webp", nativeEmote.imageUrl)
    }

    @Test
    fun `parseCentrifugoFrameMessages parses multiline NDJSON with push pub data and result data data`() {
        val rawFrames = loadFixture("vk_centrifugo_frames.ndjson")
        val messages = VkVideoChatParser.parseCentrifugoFrameMessages("rasty_airsoft", rawFrames)

        assertEquals(2, messages.size)
        assertEquals("734260385", messages[0].id)
        assertEquals("RealTimeChatter", messages[0].authorName)
        assertEquals("Живой WS чат работает :vkCool:", messages[0].text)
        assertEquals(":vkCool:", messages[0].emotes.single().code)
        assertFalse(messages[0].emotes.single().isAnimated)

        assertEquals("734260386", messages[1].id)
        assertEquals("LegacyEnvelopeUser", messages[1].authorName)
        assertEquals("Обычный текст без JSON массива", messages[1].text)
    }

    @Test
    fun `observeChat emits history, performs Centrifugo handshake, answers pings, deduplicates, and closes cleanly`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val httpClient = buildChatHttpClient(wsChannel = "channel-chat:29567182", wsToken = "jwt_anon_123")
            val fakeWsFactory = FakeWebSocketFactory { ws, listener, request ->
                assertEquals("https://live.vkvideo.ru", request.header("Origin"))
                val openResponse = Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(101)
                    .message("Switching Protocols")
                    .build()
                listener.onOpen(ws, openResponse)
            }

            val provider = VkVideoLiveProvider(
                httpClient = httpClient,
                ioDispatcher = dispatcher,
                webSocketFactory = fakeWsFactory,
            )
            val channel = Channel(
                id = "rasty_airsoft",
                platform = Platform.VK_VIDEO,
                slug = "rasty_airsoft",
                displayName = "rasty_airsoft",
                isLive = true,
            )

            val received = mutableListOf<ChatMessage>()
            val job = launch(dispatcher) {
                provider.observeChat(channel).collect { received += it }
            }
            runCurrent()

            // History emitted first (2 non-deleted messages) + connect frame sent on WS open
            assertEquals(listOf("734260380", "734260382"), received.map { it.id })
            val socket = fakeWsFactory.createdSockets.single()
            assertEquals("""{"connect":{"token":"jwt_anon_123","name":"js"},"id":1}""", socket.sentFrames[0])

            // Server sends connect ack -> client sends subscribe frame
            socket.deliverText("""{"id":1,"connect":{"client":"uuid-1","version":"4.0.0"}}""")
            assertEquals(
                """{"subscribe":{"channel":"channel-chat:29567182"},"id":2}""",
                socket.sentFrames[1],
            )

            // Server sends ping `{}` -> client immediately replies `{}`
            socket.deliverText("{}")
            assertEquals("{}", socket.sentFrames[2])

            // Server sends duplicate history id + 2 new NDJSON messages -> only 2 new emitted
            val duplicateFrame = """{"push":{"pub":{"data":{"type":"message","data":{"id":734260382,""" +
                """"createdAt":1796220420,"author":{"displayName":"Dup"},"data":[{"type":"text","content":"dup"}]}}}}}"""
            socket.deliverText(duplicateFrame + "\n" + loadFixture("vk_centrifugo_frames.ndjson"))
            runCurrent()

            assertEquals(
                listOf("734260380", "734260382", "734260385", "734260386"),
                received.map { it.id },
            )

            // Cancel Flow -> WebSocket cleanly closed
            job.cancel()
            runCurrent()
            assertTrue(socket.closed)
        }

    @Test
    fun `observeChat falls back to 4s HTTP polling when WebSocket cannot connect`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var pollRound = 0
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    val (code, body) = when {
                        url.endsWith("/public_video_stream") ->
                            200 to """{"isOnline":true,"wsChatChannel":"channel-chat:777"}"""
                        url.endsWith("/ws/connect") ->
                            200 to """{"token":"jwt_777"}"""
                        url.contains("/chat?limit=25") ->
                            200 to loadFixture("vk_chat_history.json")
                        url.contains("/chat?limit=15") -> {
                            pollRound++
                            val polledId = 800_000L + pollRound
                            200 to """{"data":[{"id":$polledId,"createdAt":1796220500,"isDeleted":false,""" +
                                """"author":{"displayName":"PolledUser"},"data":[{"type":"text",""" +
                                """"content":"[\"Polled #$pollRound\",\"unstyled\",[]]"}]}]}"""
                        }
                        else -> 404 to "{}"
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val failingWsFactory = FakeWebSocketFactory { ws, listener, _ ->
            listener.onFailure(ws, IOException("WS blocked"), null)
        }

        val client = VkVideoChatClient(
            httpClient = httpClient,
            webSocketFactory = failingWsFactory,
            ioDispatcher = dispatcher,
            reconnectDelaysMs = listOf(2_000L, 5_000L, 10_000L),
            pollIntervalMs = 4_000L,
        )
        val channel = Channel(
            id = "rasty_airsoft",
            platform = Platform.VK_VIDEO,
            slug = "rasty_airsoft",
            displayName = "rasty_airsoft",
            isLive = true,
        )

        val collected = mutableListOf<ChatMessage>()
        val job = launch(dispatcher) {
            client.observeChat(channel).take(4).toList(collected)
        }

        // Advance through 2s + 5s + 10s WS backoff + two 4s polling intervals
        advanceTimeBy(25_000L)
        runCurrent()
        job.join()

        assertEquals(4, failingWsFactory.createdSockets.size)
        assertEquals(
            listOf("734260380", "734260382", "800001", "800002"),
            collected.map { it.id },
        )
    }

    private fun buildChatHttpClient(wsChannel: String, wsToken: String): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    val body = when {
                        url.endsWith("/public_video_stream") ->
                            """{"isOnline":true,"wsChatChannel":"$wsChannel"}"""
                        url.endsWith("/ws/connect") ->
                            """{"token":"$wsToken"}"""
                        url.contains("/chat?limit=") ->
                            loadFixture("vk_chat_history.json")
                        else -> "{}"
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

    private fun loadFixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "Missing test fixture: $name"
        }.bufferedReader().use { it.readText() }

    private class FakeWebSocketFactory(
        private val onNewSocket: (FakeWebSocket, WebSocketListener, Request) -> Unit,
    ) : WebSocket.Factory {
        val createdSockets = CopyOnWriteArrayList<FakeWebSocket>()

        override fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket {
            val socket = FakeWebSocket(request, listener)
            createdSockets += socket
            onNewSocket(socket, listener, request)
            return socket
        }
    }

    private class FakeWebSocket(
        private val initialRequest: Request,
        private val listener: WebSocketListener,
    ) : WebSocket {
        val sentFrames = CopyOnWriteArrayList<String>()

        @Volatile
        var closed: Boolean = false

        fun deliverText(text: String) {
            if (!closed) {
                listener.onMessage(this, text)
            }
        }

        override fun request(): Request = initialRequest
        override fun queueSize(): Long = 0L

        override fun send(text: String): Boolean {
            if (closed) return false
            sentFrames += text
            return true
        }

        override fun send(bytes: ByteString): Boolean = !closed

        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }

        override fun cancel() {
            closed = true
        }
    }
}
