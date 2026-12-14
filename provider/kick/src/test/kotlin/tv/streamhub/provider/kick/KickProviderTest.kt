package tv.streamhub.provider.kick

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Dispatcher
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.StreamProtocol
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class KickProviderTest {

    @Test
    fun `getTopStreams merges RU featured and EN top, deduplicates by slug, and maps user_id to externalUserId`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val httpClient = buildMockKickHttpClient()
            val provider = KickProvider(httpClient = httpClient, ioDispatcher = dispatcher)

            assertEquals(Platform.KICK, provider.platform)
            val streams = provider.getTopStreams(limit = 24).getOrThrow()

            assertEquals(3, streams.size)
            assertEquals(listOf("ru_aimer", "preme", "xqc_watch"), streams.map { it.channel.slug })
            assertEquals("676", streams[0].channel.externalUserId)
            assertEquals("RuAimer", streams[0].channel.displayName)
            assertEquals("Counter-Strike 2", streams[0].categoryName)
            assertEquals("889", streams[2].channel.externalUserId)
            assertEquals("https://images.kick.com/video_thumbnails/watchparty/720.webp", streams[2].thumbnailUrl)
        }

    @Test
    fun `getStreamsPage supports page cursor and getTopCategories parses subcategories with catalog fallback`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val capturedUrls = mutableListOf<String>()
            var subcatEnabled = true
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val url = chain.request().url.toString()
                        capturedUrls += url
                        val (code, body) = when {
                            url.contains("/api/v1/subcategories") && subcatEnabled -> 200 to """
                                {
                                  "current_page": 1,
                                  "next_page_url": "https://kick.com/api/v1/subcategories?page=2",
                                  "data": [
                                    {
                                      "id": 15,
                                      "name": "Counter-Strike 2",
                                      "viewers": 31200,
                                      "banner": { "url": "https://files.kick.com/subcategories/15.webp" }
                                    }
                                  ]
                                }
                            """.trimIndent()
                            url.contains("/api/v1/subcategories") -> 503 to "{}"
                            url.contains("/stream/featured-livestreams/ru") ||
                                url.contains("/stream/livestreams/ru") -> 200 to loadFixture("kick_featured_ru.json")
                            url.contains("/stream/livestreams/en") -> 200 to loadFixture("kick_top_en.json")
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
            val provider = KickProvider(httpClient = client, ioDispatcher = dispatcher)

            val directCats = provider.getTopCategories(limit = 10, cursor = null).getOrThrow()
            assertEquals(1, directCats.categories.size)
            assertEquals("2", directCats.nextCursor)
            assertEquals("Counter-Strike 2", directCats.categories.single().displayName)
            assertEquals("https://files.kick.com/subcategories/15.webp", directCats.categories.single().coverUrl)

            subcatEnabled = false
            val fallbackCats = provider.getTopCategories(limit = 10, cursor = null).getOrThrow()
            assertTrue(fallbackCats.categories.isNotEmpty())

            val page2 = provider.getStreamsPage(limit = 2, language = "en", category = null, cursor = "2").getOrThrow()
            assertEquals(2, page2.streams.size)
            assertEquals("3", page2.nextCursor)
            assertTrue(capturedUrls.any { it.contains("/stream/livestreams/en?limit=2&sort=desc&page=2") })
        }

    @Test
    fun `searchChannels gracefully handles 403 and 404 on direct slug lookup and matches live catalog`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    val (code, body) = when {
                        url.contains("/api/v2/channels/dota") -> 403 to """{"message":"Forbidden"}"""
                        url.contains("/stream/featured-livestreams/ru") -> 404 to """{}"""
                        url.contains("/stream/livestreams/en") -> 200 to loadFixture("kick_top_en.json")
                        else -> 404 to "{}"
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val provider = KickProvider(httpClient = httpClient, ioDispatcher = dispatcher)
        val results = provider.searchChannels("dota", limit = 10).getOrThrow()

        assertEquals(1, results.size)
        val ch = results.single()
        assertEquals("xqc_watch", ch.slug)
        assertEquals("889", ch.externalUserId)
        assertTrue(ch.isLive)
        assertTrue(!ch.liveTitle.isNullOrBlank())
        assertTrue(!ch.liveCategoryName.isNullOrBlank())
        assertTrue((ch.liveViewerCount ?: 0) > 0)
    }

    @Test
    fun `searchChannels queries Kick search API with live fields and getFollowedChannels imports with Bearer token`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var capturedFollowAuth = ""
            val httpClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val req = chain.request()
                        val url = req.url.toString()
                        val (code, body) = when {
                            url.contains("/api/search?searched_word=train") -> 200 to """
                                {
                                  "channels": [
                                    {
                                      "slug": "trainwreckstv",
                                      "user_id": 1010,
                                      "user": { "username": "Trainwreckstv", "profile_pic": "https://kick.com/t.png" },
                                      "livestream": {
                                        "is_live": true,
                                        "session_title": "Late Night Podcast",
                                        "viewer_count": 18400,
                                        "categories": [{ "name": "Just Chatting" }]
                                      }
                                    },
                                    {
                                      "slug": "train_offline",
                                      "user": { "username": "TrainOffline" },
                                      "is_live": false
                                    }
                                  ]
                                }
                            """.trimIndent()
                            url.contains("/public/v1/channels/followed") -> 404 to "{}"
                            url.contains("/api/v2/channels/followed") -> {
                                capturedFollowAuth = req.header("Authorization").orEmpty()
                                200 to """
                                    {
                                      "channels": [
                                        {
                                          "channel_slug": "Trainwreckstv",
                                          "user_username": "Trainwreckstv",
                                          "broadcaster_user_id": "1010"
                                        }
                                      ],
                                      "nextCursor": null
                                    }
                                """.trimIndent()
                            }
                            else -> 403 to """{"message":"Cloudflare"}"""
                        }
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message("Mock")
                            .body(body.toResponseBody("application/json".toMediaType()))
                            .build()
                    },
                )
                .build()

            val provider = KickProvider(
                httpClient = httpClient,
                ioDispatcher = dispatcher,
                authTokenProvider = { PlatformAuthToken(Platform.KICK, "kick_bearer_xyz") },
            )
            val results = provider.searchChannels("train", limit = 10).getOrThrow()
            assertEquals(2, results.size)
            assertEquals("trainwreckstv", results[0].slug)
            assertTrue(results[0].isLive)
            assertEquals("Late Night Podcast", results[0].liveTitle)
            assertEquals("Just Chatting", results[0].liveCategoryName)
            assertEquals(18400, results[0].liveViewerCount)

            assertEquals("train_offline", results[1].slug)
            assertFalse(results[1].isLive)
            assertNull(results[1].liveTitle)
            assertNull(results[1].liveCategoryName)
            assertNull(results[1].liveViewerCount)

            val follows = provider.getFollowedChannels().getOrThrow()
            assertEquals("Bearer kick_bearer_xyz", capturedFollowAuth)
            assertEquals(1, follows.size)
            assertEquals("trainwreckstv", follows.single().slug)
            assertEquals("1010", follows.single().externalUserId)
        }

    @Test
    fun `resolvePlaybackSources extracts HLS playback_url and attaches Kick Referer and Origin headers`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val provider = KickProvider(httpClient = buildMockKickHttpClient(), ioDispatcher = dispatcher)
        val channel = Channel(
            id = "ru_aimer",
            platform = Platform.KICK,
            slug = "ru_aimer",
            displayName = "RuAimer",
        )

        val sources = provider.resolvePlaybackSources(channel).getOrThrow()
        assertEquals(1, sources.size)
        val source = sources.single()
        assertEquals(StreamProtocol.HLS, source.protocol)
        assertTrue(source.url.endsWith("ru_aimer.m3u8?token=abc123"))
        assertEquals("https://kick.com/", source.headers["Referer"])
        assertEquals("https://kick.com", source.headers["Origin"])
    }

    @Test
    fun `KickChatParser extracts adjacent and spaced native Kick emotes`() {
        val (text, emotes) = KickChatParser.extractTextAndKickEmotes(
            "GG[emote:37226:KEKW][emote:39286:PogU] nice!",
        )
        assertEquals("GG KEKW PogU nice!", text)
        assertEquals(2, emotes.size)
        assertEquals("37226", emotes[0].id)
        assertEquals("KEKW", emotes[0].code)
        assertEquals(EmoteProvider.NATIVE, emotes[0].provider)
        assertEquals("https://files.kick.com/emotes/37226/fullsize", emotes[0].imageUrl)
        assertEquals("https://files.kick.com/emotes/39286/fullsize", emotes[1].imageUrl)
    }

    @Test
    fun `observeChat emits sorted history, subscribes to Pusher chatrooms v2, answers ping, reconnects, and closes`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var attempt = 0
            val wsFactory = FakeWebSocketFactory { ws, listener, request ->
                attempt++
                if (attempt == 1) {
                    listener.onFailure(ws, IOException("Transient WS failure"), null)
                } else {
                    val openResponse = Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(101)
                        .message("Switching Protocols")
                        .build()
                    listener.onOpen(ws, openResponse)
                }
            }

            val provider = KickProvider(
                httpClient = buildMockKickHttpClient(),
                ioDispatcher = dispatcher,
                webSocketFactory = wsFactory,
            )
            val channel = Channel(
                id = "ru_aimer",
                platform = Platform.KICK,
                slug = "ru_aimer",
                displayName = "RuAimer",
            )

            val received = mutableListOf<ChatMessage>()
            val job = launch(dispatcher) {
                provider.observeChat(channel).collect { received += it }
            }
            runCurrent()

            // Initial history emitted oldest -> newest (001 before 002) even when WS attempt 1 fails
            assertEquals(listOf("kick-msg-001", "kick-msg-002"), received.map { it.id })
            assertEquals("Второй в истории KEKW", received[1].text)
            assertEquals("https://files.kick.com/emotes/37226/fullsize", received[1].emotes.single().imageUrl)

            // Advance 2_000ms reconnect backoff -> Pusher WS session 2 opens
            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(2, wsFactory.createdSockets.size)
            val socket = wsFactory.createdSockets[1]

            socket.deliverText(
                """{"event":"pusher:connection_established","data":"{\"socket_id\":\"1.2\",\"activity_timeout\":120}"}""",
            )
            assertEquals(
                """{"event":"pusher:subscribe","data":{"auth":"","channel":"chatrooms.987654.v2"}}""",
                socket.sentFrames[0],
            )

            socket.deliverText("""{"event":"pusher:ping","data":{}}""")
            assertEquals("""{"event":"pusher:pong","data":{}}""", socket.sentFrames[1])

            val liveEventFrame = """{"event":"App\\Events\\ChatMessageEvent","channel":"chatrooms.987654.v2",""" +
                """"data":"{\"id\":\"kick-msg-003\",\"content\":\"Live [emote:555:EZ] win\",""" +
                """\"created_at\":\"2026-12-03T06:20:30Z\",\"sender\":{\"username\":\"LiveFan\",""" +
                """\"identity\":{\"color\":\"#53FC18\",\"badges\":[]}}}"}"""
            socket.deliverText(liveEventFrame)
            // Duplicate history message over WS must be deduplicated
            val dupEventFrame = liveEventFrame.replace("kick-msg-003", "kick-msg-002")
            socket.deliverText(dupEventFrame)
            runCurrent()

            assertEquals(listOf("kick-msg-001", "kick-msg-002", "kick-msg-003"), received.map { it.id })
            assertEquals("Live EZ win", received[2].text)
            assertEquals("https://files.kick.com/emotes/555/fullsize", received[2].emotes.single().imageUrl)

            job.cancel()
            runCurrent()
            delay(1)
            assertTrue(socket.closed)
        }

    @Test
    fun `observeChat 10s handshake watchdog cancels stalled Pusher socket without connection_established`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val wsFactory = FakeWebSocketFactory { ws, listener, request ->
            val openResponse = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(ws, openResponse)
        }
        val client = KickPusherChatClient(
            httpClient = buildMockKickHttpClient(),
            webSocketFactory = wsFactory,
            ioDispatcher = dispatcher,
            reconnectDelaysMs = listOf(2_000L),
            handshakeTimeoutMs = 10_000L,
        )
        val channel = Channel(
            id = "ru_aimer",
            platform = Platform.KICK,
            slug = "ru_aimer",
            displayName = "RuAimer",
        )
        val job = launch(dispatcher) {
            client.observeChat(channel).collect {}
        }
        runCurrent()
        assertEquals(1, wsFactory.createdSockets.size)
        org.junit.Assert.assertFalse(wsFactory.createdSockets[0].closed)

        advanceTimeBy(10_001L)
        runCurrent()
        assertTrue(wsFactory.createdSockets[0].closed)

        job.cancel()
        runCurrent()
    }

    @Test
    fun `sendChatMessage posts to official Kick API using externalUserId or channel lookup and maps 401 403 429`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var chatPostCode = 200
            var detailLookups = 0
            var capturedChatUrl = ""
            var capturedAuth = ""
            var capturedBody = ""

            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val req = chain.request()
                        val url = req.url.toString()
                        when {
                            url == "https://api.kick.com/public/v1/chat" -> {
                                capturedChatUrl = url
                                capturedAuth = req.header("Authorization").orEmpty()
                                capturedBody = okio.Buffer().also { req.body?.writeTo(it) }.readUtf8()
                                Response.Builder()
                                    .request(req)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(chatPostCode)
                                    .message("Mock")
                                    .body("""{"data":{"is_sent":true}}""".toResponseBody("application/json".toMediaType()))
                                    .build()
                            }
                            url.endsWith("/api/v2/channels/ru_aimer") -> {
                                detailLookups++
                                Response.Builder()
                                    .request(req)
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(200)
                                    .message("OK")
                                    .body(loadFixture("kick_channel_detail.json").toResponseBody("application/json".toMediaType()))
                                    .build()
                            }
                            else -> Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(404)
                                .message("Not Found")
                                .body("{}".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    },
                )
                .build()

            val provider = KickProvider(httpClient = client, ioDispatcher = dispatcher)
            val token = PlatformAuthToken(platform = Platform.KICK, token = "kick_oauth_token_123")
            val channelWithDirectId = Channel(
                id = "ru_aimer",
                platform = Platform.KICK,
                slug = "ru_aimer",
                displayName = "RuAimer",
                externalUserId = "676",
            )

            // Validation failures
            assertTrue(provider.sendChatMessage(channelWithDirectId, "  ", token).isFailure)
            assertTrue(provider.sendChatMessage(channelWithDirectId, "k".repeat(501), token).isFailure)
            assertTrue(
                provider.sendChatMessage(
                    channelWithDirectId,
                    "GG",
                    PlatformAuthToken(Platform.KICK, " "),
                ).isFailure,
            )

            // Direct externalUserId path (0 channel detail lookups)
            assertTrue(provider.sendChatMessage(channelWithDirectId, "  Привет Kick!  ", token).isSuccess)
            assertEquals(0, detailLookups)
            assertEquals("https://api.kick.com/public/v1/chat", capturedChatUrl)
            assertEquals("Bearer kick_oauth_token_123", capturedAuth)
            assertEquals("""{"broadcaster_user_id":676,"content":"Привет Kick!","type":"user"}""", capturedBody)

            // Fallback lookup when externalUserId is null
            val channelWithoutId = channelWithDirectId.copy(externalUserId = null)
            assertTrue(provider.sendChatMessage(channelWithoutId, "KEKW", token).isSuccess)
            assertEquals(1, detailLookups)
            assertEquals("""{"broadcaster_user_id":676,"content":"KEKW","type":"user"}""", capturedBody)

            // Error status mapping (401, 403, 429)
            chatPostCode = 401
            assertTrue(
                provider.sendChatMessage(channelWithDirectId, "Hi", token)
                    .exceptionOrNull()?.message.orEmpty().contains("401"),
            )
            chatPostCode = 403
            assertTrue(
                provider.sendChatMessage(channelWithDirectId, "Hi", token)
                    .exceptionOrNull()?.message.orEmpty().contains("403"),
            )
            chatPostCode = 429
            assertTrue(
                provider.sendChatMessage(channelWithDirectId, "Hi", token)
                    .exceptionOrNull()?.message.orEmpty().contains("429"),
            )
        }

    private fun buildMockKickHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher(
                object : AbstractExecutorService() {
                    override fun shutdown() = Unit
                    override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
                    override fun isShutdown(): Boolean = false
                    override fun isTerminated(): Boolean = false
                    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
                    override fun execute(command: Runnable) = command.run()
                },
            ),
        )
        .addInterceptor(
            Interceptor { chain ->
                val url = chain.request().url.toString()
                val (code, body) = when {
                    url.contains("/stream/featured-livestreams/ru") -> 200 to loadFixture("kick_featured_ru.json")
                    url.contains("/stream/livestreams/en") -> 200 to loadFixture("kick_top_en.json")
                    url.endsWith("/api/v2/channels/ru_aimer") -> 200 to loadFixture("kick_channel_detail.json")
                    url.endsWith("/api/v2/channels/668/messages") -> 200 to loadFixture("kick_chat_history.json")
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
            if (!closed) listener.onMessage(this, text)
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
