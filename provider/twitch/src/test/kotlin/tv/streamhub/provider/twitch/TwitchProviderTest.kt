package tv.streamhub.provider.twitch

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class TwitchProviderTest {

    @Test
    fun `parseTopStreams maps broadcaster numeric externalUserId and lowercase login`() {
        val raw = loadFixture("twitch_top_streams.json")
        val streams = TwitchParsers.parseTopStreams(raw)

        assertEquals(2, streams.size)
        val first = streams[0]
        assertEquals(Platform.TWITCH, first.channel.platform)
        assertEquals("paragon_dota", first.channel.id)
        assertEquals("paragon_dota", first.channel.slug)
        assertEquals("89123456", first.channel.externalUserId)
        assertEquals("Paragon_Dota", first.channel.displayName)
        assertEquals("Dota 2", first.categoryName)
        assertEquals(42_150, first.viewerCount)
        assertTrue(first.channel.isLive)

        val second = streams[1]
        assertEquals("bratishkinoff", second.channel.slug)
        assertEquals("132456789", second.channel.externalUserId)
    }

    @Test
    fun `parseSearchChannels maps live and offline channels with externalUserId`() {
        val raw = loadFixture("twitch_search.json")
        val channels = TwitchParsers.parseSearchChannels(raw, limit = 20)

        assertEquals(2, channels.size)
        assertEquals("bratishkinoff", channels[0].id)
        assertEquals("132456789", channels[0].externalUserId)
        assertTrue(channels[0].isLive)
        assertEquals("Вечерний стрим", channels[0].liveTitle)
        assertEquals("Just Chatting", channels[0].liveCategoryName)
        assertEquals(15800, channels[0].liveViewerCount)

        assertEquals("offline_streamer", channels[1].id)
        assertEquals("offline_streamer", channels[1].slug)
        assertEquals("99887766", channels[1].externalUserId)
        assertEquals("OfflineStreamer", channels[1].displayName)
        assertFalse(channels[1].isLive)
        assertNull(channels[1].liveTitle)
        assertNull(channels[1].liveCategoryName)
        assertNull(channels[1].liveViewerCount)
    }

    @Test
    fun `resolvePlaybackSources builds Usher HLS master playlist URL with encoded token and sig`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    assertEquals(TwitchProvider.PUBLIC_WEB_CLIENT_ID, chain.request().header("Client-ID"))
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(loadFixture("twitch_playback_token.json").toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val provider = TwitchProvider(httpClient = httpClient, ioDispatcher = dispatcher)
        val channel = Channel(
            id = "bratishkinoff",
            platform = Platform.TWITCH,
            slug = "bratishkinoff",
            displayName = "bratishkinoff",
            externalUserId = "132456789",
        )

        val sources = provider.resolvePlaybackSources(channel).getOrThrow()
        assertEquals(1, sources.size)
        val source = sources.single()
        assertEquals(StreamProtocol.HLS, source.protocol)
        assertTrue(source.url.startsWith("https://usher.ttvnw.net/api/channel/hls/bratishkinoff.m3u8?"))
        assertTrue(source.url.contains("allow_source=true"))
        assertTrue(source.url.contains("allow_audio_only=true"))
        assertTrue(source.url.contains("supported_codecs=h265,h264"))
        assertTrue(source.url.contains("fast_bread=true"))
        assertTrue(source.url.contains("sig=abcdef1234567890signature"))
        assertTrue(source.url.contains("token=%7B%22adblock%22%3Afalse"))
    }

    @Test
    fun `resolvePlaybackSources passes custom supportedCodecs and populates authStatusNote for Turbo and custom ClientId`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var hideAdsFlag = true
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val hasOAuth = chain.request().header("Authorization")?.startsWith("OAuth ") == true
                        val tokenVal = """{\"hide_ads\":${hasOAuth && hideAdsFlag},\"subscriber\":$hasOAuth}"""
                        val body =
                            """{"data":{"streamPlaybackAccessToken":{"value":"$tokenVal","signature":"sig999"}}}"""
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
            val channel = Channel(
                id = "shroud",
                platform = Platform.TWITCH,
                slug = "shroud",
                displayName = "shroud",
            )

            // 1. Authenticated with hide_ads == true + AV1 codec list
            val turboProvider = TwitchProvider(
                httpClient = client,
                ioDispatcher = dispatcher,
                authTokenProvider = {
                    PlatformAuthToken(
                        platform = Platform.TWITCH,
                        token = "oauth:turbo_tok",
                        clientId = TwitchProvider.PUBLIC_WEB_CLIENT_ID,
                    )
                },
                supportedCodecsProvider = { "av1,h265,h264" },
            )
            val turboSrc = turboProvider.resolvePlaybackSources(channel).getOrThrow().single()
            assertTrue(turboSrc.url.contains("supported_codecs=av1,h265,h264"))
            assertEquals("Поток авторизован • Turbo/Подписка (без рекламы)", turboSrc.authStatusNote)

            // 2. Authenticated with hide_ads == false
            hideAdsFlag = false
            val adsSrc = turboProvider.resolvePlaybackSources(channel).getOrThrow().single()
            assertEquals("Поток авторизован • реклама Twitch активна", adsSrc.authStatusNote)

            // 3. Incompatible custom Client-ID falls back to anonymous GQL with honest note
            val customClientProvider = TwitchProvider(
                httpClient = client,
                ioDispatcher = dispatcher,
                authTokenProvider = {
                    PlatformAuthToken(
                        platform = Platform.TWITCH,
                        token = "oauth:custom_tok",
                        clientId = "mycustomclientid12345",
                    )
                },
            )
            val customSrc = customClientProvider.resolvePlaybackSources(channel).getOrThrow().single()
            assertEquals(
                "Кастомный Client-ID: чат и подписки работают, видео в анонимном режиме",
                customSrc.authStatusNote,
            )
        }

    @Test
    fun `observeChat 10s handshake watchdog cancels stalled socket when JOIN is never confirmed`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val wsFactory = FakeWebSocketFactory { ws, listener, request ->
            val openResponse = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(ws, openResponse)
            // Server accepts WS upgrade but never sends JOIN confirmation or PRIVMSG
        }
        val client = TwitchIrcChatClient(
            webSocketFactory = wsFactory,
            reconnectDelaysMs = listOf(2_000L),
            handshakeTimeoutMs = 10_000L,
        )
        val channel = Channel(id = "stalled", platform = Platform.TWITCH, slug = "stalled", displayName = "stalled")
        val job = launch(dispatcher) {
            client.observeChat(channel).collect {}
        }
        runCurrent()
        assertEquals(1, wsFactory.createdSockets.size)
        assertFalse(wsFactory.createdSockets[0].closed)

        advanceTimeBy(10_001L)
        runCurrent()
        assertTrue(wsFactory.createdSockets[0].closed)

        job.cancel()
        runCurrent()
    }

    @Test
    fun `getLiveStreamsForChannels batches Twitch GQL requests and returns live channels`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val totalHttpCalls = AtomicInteger(0)

        val provider = TwitchProvider(
            httpClient = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        totalHttpCalls.incrementAndGet()
                        val bodyText = okio.Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
                        assertTrue("Expected JSON array GQL batch", bodyText.trimStart().startsWith("["))
                        val items = (1..8).map { idx ->
                            """{"data":{"user":{"id":"55$idx","login":"live_$idx","displayName":"Live$idx",""" +
                                """"stream":{"id":"$idx","title":"Live!","viewersCount":77,"game":{"name":"CS2"}}}}}"""
                        } + listOf(
                            """{"data":{"user":{"id":"999","login":"offline_1","displayName":"Off1","stream":null}}}""",
                            """{"data":{"user":{"id":"998","login":"offline_2","displayName":"Off2","stream":null}}}""",
                        )
                        val responseJson = items.joinToString(prefix = "[", postfix = "]")
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(responseJson.toResponseBody("application/json".toMediaType()))
                            .build()
                    },
                )
                .build(),
            ioDispatcher = dispatcher,
        )

        val logins = (1..8).map { "live_$it" } + listOf("offline_1", "offline_2")
        val deferred = backgroundScope.let {
            var result: List<tv.streamhub.core.domain.model.StreamInfo> = emptyList()
            val job = launch(dispatcher) {
                result = provider.getLiveStreamsForChannels(logins).getOrThrow()
            }
            runCurrent()
            job.join()
            result
        }

        assertEquals(1, totalHttpCalls.get())
        assertEquals(8, deferred.size)
        assertEquals("551", deferred.first().channel.externalUserId)
    }

    @Test
    fun `TwitchIrcParser unescapes IRCv3 tags without double unescaping and extracts native emotes with astral emoji`() {
        assertEquals("Cool Mod;RU\\Pro", TwitchIrcParser.unescapeTagValue("Cool\\sMod\\:RU\\\\Pro"))
        assertEquals("\\s", TwitchIrcParser.unescapeTagValue("\\\\s"))

        val lines = loadFixture("twitch_irc_frames.txt").lines().filter { it.isNotBlank() }
        val first = requireNotNull(TwitchIrcParser.parsePrivMsg("bratishkinoff", lines[0]))
        assertEquals("msg-uuid-101", first.id)
        assertEquals("Cool Mod;RU\\Pro", first.authorName)
        assertEquals(0xFF1E90FFL, first.authorColorHex)
        assertEquals("Kappa 🔥 PogChamp Kappa", first.text)
        assertEquals(1_796_220_500_000L, first.timestampEpochMs)

        assertEquals(2, first.emotes.size)
        assertEquals("25", first.emotes[0].id)
        assertEquals("Kappa", first.emotes[0].code)
        assertEquals(EmoteProvider.NATIVE, first.emotes[0].provider)
        assertEquals("https://static-cdn.jtvnw.net/emoticons/v2/25/default/dark/2.0", first.emotes[0].imageUrl)

        assertEquals("305954156", first.emotes[1].id)
        assertEquals("PogChamp", first.emotes[1].code)
        assertEquals(
            "https://static-cdn.jtvnw.net/emoticons/v2/305954156/default/dark/2.0",
            first.emotes[1].imageUrl,
        )

        val second = requireNotNull(TwitchIrcParser.parsePrivMsg("bratishkinoff", lines[1]))
        assertEquals("anonviewer", second.authorName)
        assertEquals("Всем привет в чате!", second.text)
    }

    @Test
    fun `TwitchIrcParser parses role badges, reply context and ACTION messages`() {
        val line = "@badges=broadcaster/1,moderator/1,subscriber/12;display-name=StreamerOne;" +
            "reply-parent-display-name=ViewerX;reply-parent-msg-body=Привет\\sвсем;id=m-99;tmi-sent-ts=1700000000 " +
            ":streamerone!streamerone@streamerone.tmi.twitch.tv PRIVMSG #test :\u0001ACTION танцует!\u0001"
        val parsed = requireNotNull(TwitchIrcParser.parsePrivMsg("test", line))
        assertTrue(parsed.isAction)
        assertEquals("танцует!", parsed.text)
        assertEquals("ViewerX", parsed.replyParentAuthor)
        assertEquals("Привет всем", parsed.replyParentText)
        assertEquals(listOf("STR", "MOD", "SUB"), parsed.badges.map { it.title })
    }

    @Test
    fun `observeChat performs anonymous justinfan handshake, replies PONG, reconnects with backoff, and closes WS`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var attempt = 0
            val wsFactory = FakeWebSocketFactory { ws, listener, request ->
                attempt++
                if (attempt == 1) {
                    listener.onFailure(ws, IOException("Transient error"), null)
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

            val client = TwitchIrcChatClient(
                webSocketFactory = wsFactory,
                reconnectDelaysMs = listOf(2_000L, 5_000L, 10_000L),
                nickProvider = { "justinfan42424" },
            )
            val channel = Channel(
                id = "bratishkinoff",
                platform = Platform.TWITCH,
                slug = "bratishkinoff",
                displayName = "bratishkinoff",
            )

            val received = mutableListOf<ChatMessage>()
            val job = launch(dispatcher) {
                client.observeChat(channel).collect { received += it }
            }
            runCurrent()
            assertEquals(1, wsFactory.createdSockets.size)

            // Backoff 2_000ms after first failure -> connects on attempt 2
            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(2, wsFactory.createdSockets.size)

            val activeSocket = wsFactory.createdSockets[1]
            assertEquals("CAP REQ :twitch.tv/tags twitch.tv/commands", activeSocket.sentFrames[0])
            assertEquals("PASS SCHMOOPIIE", activeSocket.sentFrames[1])
            assertEquals("NICK justinfan42424", activeSocket.sentFrames[2])
            assertEquals("JOIN #bratishkinoff", activeSocket.sentFrames[3])

            activeSocket.deliverText("PING :tmi.twitch.tv\r\n")
            assertEquals("PONG :tmi.twitch.tv", activeSocket.sentFrames[4])

            activeSocket.deliverText(loadFixture("twitch_irc_frames.txt"))
            // Duplicate delivery must be ignored
            activeSocket.deliverText(loadFixture("twitch_irc_frames.txt"))
            runCurrent()
            assertEquals(listOf("msg-uuid-101", "msg-uuid-102"), received.map { it.id })

            job.cancel()
            runCurrent()
            delay(1)
            assertTrue(activeSocket.closed)
        }

    @Test
    fun `TwitchIrcSendCodec strips CRLF injection, normalizes oauth prefix, and enforces limits`() {
        val channel = Channel(
            id = "bratishkinoff",
            platform = Platform.TWITCH,
            slug = "#Bratishkinoff\r\nJOIN #evil",
            displayName = "Bratishkinoff",
        )
        val params = TwitchIrcSendCodec.validateParams(
            channel = channel,
            rawText = "  Привет чат!\r\nPRIVMSG #evil :pwned\u0000  ",
            authToken = PlatformAuthToken(
                platform = Platform.TWITCH,
                token = "  oauth:abc123token\r\n  ",
                username = "  My_Nick\r\n  ",
            ),
        )

        assertEquals("bratishkinoffjoin#evil", params.login)
        assertEquals("my_nick", params.nick)
        assertEquals("abc123token", params.cleanToken)
        assertEquals("Привет чат!PRIVMSG #evil :pwned", params.sanitizedText)
        assertFalse(params.sanitizedText.contains('\r'))
        assertFalse(params.sanitizedText.contains('\n'))

        assertEquals("PASS oauth:abc123token", TwitchIrcSendCodec.buildPassFrame(params.cleanToken))
        assertEquals("NICK my_nick", TwitchIrcSendCodec.buildNickFrame(params.nick))
        assertEquals(
            "PRIVMSG #bratishkinoff :Привет чат!PRIVMSG #evil :pwned",
            TwitchIrcSendCodec.buildPrivMsgFrame("bratishkinoff", params.sanitizedText),
        )

        // Blank username falls back to streamhub_user
        assertEquals("streamhub_user", TwitchIrcSendCodec.sanitizeIrcNick("   "))

        // Reject blank, >500 chars, and blank/injected tokens
        val validToken = PlatformAuthToken(platform = Platform.TWITCH, token = "tok123")
        val cleanChannel = channel.copy(slug = "bratishkinoff")
        assertTrue(runCatching { TwitchIrcSendCodec.validateParams(cleanChannel, " \r\n ", validToken) }.isFailure)
        assertTrue(
            runCatching {
                TwitchIrcSendCodec.validateParams(cleanChannel, "a".repeat(501), validToken)
            }.isFailure,
        )
        assertTrue(
            runCatching {
                TwitchIrcSendCodec.validateParams(
                    cleanChannel,
                    "hi",
                    PlatformAuthToken(Platform.TWITCH, "oauth:   "),
                )
            }.isFailure,
        )
        assertTrue(
            runCatching {
                TwitchIrcSendCodec.validateParams(
                    cleanChannel,
                    "hi",
                    PlatformAuthToken(Platform.TWITCH, "tok with space"),
                )
            }.isFailure,
        )
    }

    @Test
    fun `sendChatMessage reuses persistent WS, closes after 90s idle timeout, and auto-reconnects on drop`() =
        runTest {
            val idleDispatcher = StandardTestDispatcher(testScheduler)
            val wsFactory = FakeWebSocketFactory { ws, listener, request ->
                val openResponse = Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(101)
                    .message("Switching Protocols")
                    .build()
                listener.onOpen(ws, openResponse)
                listener.onMessage(ws, "PING :tmi.twitch.tv\r\n")
                listener.onMessage(ws, ":tmi.twitch.tv 001 streamhub_user :Welcome, GLHF!\r\n")
            }
            val client = TwitchIrcChatClient(
                webSocketFactory = wsFactory,
                sendSettleDelayMs = 10L,
                sendIdleTimeoutMs = 90_000L,
                idleDispatcher = idleDispatcher,
            )
            val channel = Channel(
                id = "bratishkinoff",
                platform = Platform.TWITCH,
                slug = "bratishkinoff",
                displayName = "bratishkinoff",
            )
            val token = PlatformAuthToken(
                platform = Platform.TWITCH,
                token = "oauth:secret_token_777",
                username = "",
            )

            assertTrue(client.sendChatMessage(channel, "Kappa\r\nJOIN #hack", token).isSuccess)
            assertEquals(1, wsFactory.createdSockets.size)
            val firstSocket = wsFactory.createdSockets[0]
            assertFalse(firstSocket.closed)

            // Second message within 90s reuses the SAME open WS without re-doing TLS/PASS/NICK
            assertTrue(client.sendChatMessage(channel, "PogChamp второй", token).isSuccess)
            assertEquals(1, wsFactory.createdSockets.size)
            assertEquals("CAP REQ :twitch.tv/commands twitch.tv/tags", firstSocket.sentFrames[0])
            assertEquals("PASS oauth:secret_token_777", firstSocket.sentFrames[1])
            assertEquals("NICK streamhub_user", firstSocket.sentFrames[2])
            assertEquals("PONG :tmi.twitch.tv", firstSocket.sentFrames[3])
            assertEquals("PRIVMSG #bratishkinoff :KappaJOIN #hack", firstSocket.sentFrames[4])
            assertEquals("PRIVMSG #bratishkinoff :PogChamp второй", firstSocket.sentFrames[5])

            // If socket drops unexpectedly, next sendChatMessage auto-reconnects
            firstSocket.close(1006, "network drop")
            assertTrue(client.sendChatMessage(channel, "После обрыва", token).isSuccess)
            assertEquals(2, wsFactory.createdSockets.size)
            val secondSocket = wsFactory.createdSockets[1]
            assertFalse(secondSocket.closed)
            assertEquals("PRIVMSG #bratishkinoff :После обрыва", secondSocket.sentFrames.last())

            // Idle timeout (~90s) closes the persistent send WS cleanly
            advanceTimeBy(90_001L)
            runCurrent()
            assertTrue(secondSocket.closed)
        }

    @Test
    fun `TwitchIrcParser parses USERNOTICE raid and announcement events for Raid Radar and Event Pill`() {
        val raidLine =
            "@id=raid-1;msg-id=raid;msg-param-login=shroud;msg-param-displayName=shroud;" +
                "msg-param-viewerCount=4200;tmi-sent-ts=1796220500000 " +
                ":tmi.twitch.tv USERNOTICE #bratishkinoff"
        val raidMsg = TwitchIrcParser.parseUserNotice("bratishkinoff", raidLine)
        assertNotNull(raidMsg)
        assertEquals("shroud", raidMsg?.raidTargetSlug)
        assertEquals("shroud", raidMsg?.raidTargetDisplayName)
        assertEquals(4200, raidMsg?.raidViewerCount)
        assertTrue(raidMsg?.isSystemHighlight == true)

        val announceLine =
            "@id=ann-1;msg-id=announcement;display-name=Moderator;color=#00FF7F;tmi-sent-ts=1796220501000 " +
                ":tmi.twitch.tv USERNOTICE #bratishkinoff :Счёт карты 1:1, скоро Mirage!"
        val annMsg = TwitchIrcParser.parseUserNotice("bratishkinoff", announceLine)
        assertNotNull(annMsg)
        assertEquals("Moderator", annMsg?.authorName)
        assertEquals("Счёт карты 1:1, скоро Mirage!", annMsg?.text)
        assertTrue(annMsg?.isSystemHighlight == true)
    }

    @Test
    fun `sendChatMessage surfaces post-send Twitch NOTICE rejections such as slowmode or subsonly`() = runTest {
        val wsFactory = FakeWebSocketFactory { ws, listener, request ->
            val openResponse = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(ws, openResponse)
            listener.onMessage(ws, ":tmi.twitch.tv 001 streamhub_user :Welcome, GLHF!\r\n")
            listener.onMessage(
                ws,
                "@msg-id=msg_subsonly :tmi.twitch.tv NOTICE #bratishkinoff :This room is in subscribers-only mode.\r\n",
            )
        }
        val client = TwitchIrcChatClient(webSocketFactory = wsFactory, sendSettleDelayMs = 200L)
        val channel = Channel(
            id = "bratishkinoff",
            platform = Platform.TWITCH,
            slug = "bratishkinoff",
            displayName = "bratishkinoff",
        )
        val token = PlatformAuthToken(platform = Platform.TWITCH, token = "valid_tok", username = "viewer")

        val result = client.sendChatMessage(channel, "Привет", token)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("подписчиков"))
        assertFalse(wsFactory.createdSockets.single().closed)
        client.closeSendSession()
        assertTrue(wsFactory.createdSockets.single().closed)
    }

    @Test
    fun `sendChatMessage fails cleanly on auth failure NOTICE and on 8s timeout while closing WS`() = runTest {
        val channel = Channel(
            id = "bratishkinoff",
            platform = Platform.TWITCH,
            slug = "bratishkinoff",
            displayName = "bratishkinoff",
        )
        val badToken = PlatformAuthToken(platform = Platform.TWITCH, token = "bad_oauth", username = "viewer")

        // Case 1: Login authentication failed NOTICE
        val authFailFactory = FakeWebSocketFactory { ws, listener, request ->
            val openResponse = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(ws, openResponse)
            listener.onMessage(ws, ":tmi.twitch.tv NOTICE * :Login authentication failed\r\n")
        }
        val authFailClient = TwitchIrcChatClient(webSocketFactory = authFailFactory, sendSettleDelayMs = 0L)
        val authFailRes = authFailClient.sendChatMessage(channel, "Привет", badToken)
        assertTrue(authFailRes.isFailure)
        assertTrue(authFailRes.exceptionOrNull()?.message.orEmpty().contains("авторизации"))
        assertTrue(authFailFactory.createdSockets.single().closed)

        // Case 2: Server never sends 001 -> times out after 8_000ms and closes WS
        val hangingFactory = FakeWebSocketFactory { ws, listener, request ->
            val openResponse = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(101)
                .message("Switching Protocols")
                .build()
            listener.onOpen(ws, openResponse)
        }
        val provider = TwitchProvider(webSocketFactory = hangingFactory)
        var timeoutResult: Result<Unit>? = null
        val job = launch {
            timeoutResult = provider.sendChatMessage(channel, "Привет", badToken)
        }
        advanceTimeBy(8_001L)
        runCurrent()
        job.join()

        val resolvedTimeout = requireNotNull(timeoutResult)
        assertTrue(resolvedTimeout.isFailure)
        assertTrue(resolvedTimeout.exceptionOrNull()?.message.orEmpty().contains("время ожидания"))
        assertTrue(hangingFactory.createdSockets.single().closed)
    }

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
