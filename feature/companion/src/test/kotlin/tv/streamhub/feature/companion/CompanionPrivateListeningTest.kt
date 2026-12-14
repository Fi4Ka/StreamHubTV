package tv.streamhub.feature.companion

import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import java.net.ServerSocket
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

class CompanionPrivateListeningTest {

    @Test
    fun `rewrites relative and attribute HLS URIs into SSRF-safe whitelisted proxy keys`() {
        val registry = PrivateListeningProxyRegistry()
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="audio",URI="audio/index.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1280000
            720p/playlist.m3u8
            http://insecure.example.com/blocked.ts
        """.trimIndent()

        val rewritten = registry.rewriteHlsPlaylist(
            rawPlaylist = master,
            baseUrl = "https://cdn.example.com/live/channel/master.m3u8",
            headers = mapOf("Referer" to "https://twitch.tv/"),
            pin = "123456",
        )

        assertTrue(rewritten.contains("/api/private-listening/seg?k=s1&pin=123456"))
        assertTrue(rewritten.contains("/api/private-listening/seg?k=s2&pin=123456"))
        assertFalse(rewritten.contains("s3"))

        val audioTarget = registry.resolve("s1")
        assertNotNull(audioTarget)
        assertEquals("https://cdn.example.com/live/channel/audio/index.m3u8", audioTarget?.url)

        val videoTarget = registry.resolve("s2")
        assertEquals("https://cdn.example.com/live/channel/720p/playlist.m3u8", videoTarget?.url)

        assertNull(registry.resolve("unknown_key"))
        assertNull(registry.register("http://192.168.1.1/secret", emptyMap()))
        assertNull(registry.register("https://127.0.0.1:8765/api/state", emptyMap()))
        assertNull(registry.register("https://192.168.1.1/admin", emptyMap()))
        assertNull(registry.register("https://169.254.169.254/latest/meta-data", emptyMap()))
        assertNull(registry.register("https://localhost/secret", emptyMap()))

        val crossOriginKey = registry.register(
            url = "https://other-cdn.example.net/seg.ts",
            headers = mapOf("Authorization" to "Bearer secret"),
            originHost = "cdn.example.com",
        )
        assertNotNull(crossOriginKey)
        assertTrue(registry.resolve(crossOriginKey)?.headers?.isEmpty() == true)
    }

    @Test
    fun `ws audio enforces PIN or token security, tracks activeAudioClients, and streams binary SHAD packets`() =
        testApplication {
            val audioHub = PrivateAudioHub()
            application {
                configureCompanionRouting(
                    favoritesRepository = EmptyFavRepo(),
                    settingsRepository = EmptySettingsRepo(),
                    authTokenRepository = EmptyTokenRepo(),
                    sessionPinProvider = { "246810" },
                    loadWebAssetHtml = { "<html></html>" },
                    allowedLanIpProvider = { "192.168.1.55" },
                    serverPort = 8765,
                    privateAudioHub = audioHub,
                )
            }

            assertEquals(HttpStatusCode.Unauthorized, client.get("/ws/audio").status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/ws/audio?token=000000").status)
            assertEquals(
                HttpStatusCode.Forbidden,
                client.get("/ws/audio?token=246810") {
                    header(HttpHeaders.Host, "evil.attacker.example")
                }.status,
            )
            assertEquals(
                HttpStatusCode.Forbidden,
                client.get("/ws/audio?token=246810") {
                    header(HttpHeaders.Host, "192.168.1.55:8765")
                    header(HttpHeaders.Origin, "https://evil.attacker.example")
                }.status,
            )

            assertEquals(0, audioHub.activeAudioClients.value)
            val shadPacket = byteArrayOf(
                0x53, 0x48, 0x41, 0x44, // "SHAD"
                0xC0.toByte(), 0x5D, // 24000 Hz LE
                0x00, 0x01, // predictor = 256
                0x08, // stepIndex = 8
                0x01, // channels = 1
                0x02, 0x00, // encodedSampleCount = 2
                0x31, // 2 packed IMA ADPCM nibbles
            )

            val wsClient = createClient { install(WebSockets) }
            wsClient.webSocket("/ws/audio?token=246810") {
                audioHub.activeAudioClients.first { it == 1 }
                assertTrue(audioHub.publish(shadPacket))
                val frame = incoming.receive() as Frame.Binary
                assertArrayEquals(shadPacket, frame.readBytes())
            }
            audioHub.activeAudioClients.first { it == 0 }
        }

    @Test
    fun `controller publishPrivateAudioPacket streams to ws audio and active client prevents idle stop`() =
        runBlocking {
            val port = ServerSocket(0).use { it.localPort }
            val controller = CompanionServerController(
                favoritesRepository = EmptyFavRepo(),
                settingsRepository = EmptySettingsRepo(),
                authTokenRepository = EmptyTokenRepo(),
                loadWebAssetHtml = { "<html></html>" },
                resolveLocalIpAddress = { "192.168.1.55" },
                port = port,
            )
            val okHttp = okhttp3.OkHttpClient()
            try {
                controller.start()
                val pin = controller.state.value.sessionPin
                assertEquals(0, controller.activePrivateAudioClientCount.value)

                val receivedBinary = kotlinx.coroutines.CompletableDeferred<ByteArray>()
                val wsReq = okhttp3.Request.Builder()
                    .url("ws://127.0.0.1:$port/ws/audio?token=$pin")
                    .build()
                val ws = okHttp.newWebSocket(
                    wsReq,
                    object : okhttp3.WebSocketListener() {
                        override fun onMessage(webSocket: okhttp3.WebSocket, bytes: okio.ByteString) {
                            receivedBinary.complete(bytes.toByteArray())
                        }
                    },
                )

                controller.activePrivateAudioClientCount.first { it == 1 }

                // Idle stop must not stop controller while /ws/audio client is connected
                controller.stopAsync(delayMs = 50L)
                delay(120L)
                assertTrue(controller.state.value.isRunning)

                val packet = byteArrayOf(0x53, 0x48, 0x41, 0x44, 0xC0.toByte(), 0x5D, 0, 0, 0, 1, 2, 0, 0x24)
                controller.publishPrivateAudioPacket(packet)
                assertArrayEquals(packet, receivedBinary.await())

                ws.close(1000, "done")
                assertEquals(0, controller.activePrivateAudioClientCount.first { it == 0 })
            } finally {
                controller.stop()
                okHttp.dispatcher.executorService.shutdown()
            }
        }
}

private class EmptyFavRepo : FavoritesRepository {
    private val state = MutableStateFlow<List<FavoriteChannel>>(emptyList())
    override fun observeFavorites(): Flow<List<FavoriteChannel>> = state
    override suspend fun addFavorite(channel: FavoriteChannel) = Unit
    override suspend fun removeFavorite(platform: Platform, channelId: String) = Unit
    override suspend fun isFavorite(platform: Platform, channelId: String): Boolean = false
}

private class EmptySettingsRepo : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())
    override fun observeSettings(): Flow<AppSettings> = state
    override suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode) = Unit
    override suspend fun setBufferProfile(profile: PlayerBufferProfile) = Unit
    override suspend fun setChatOverlayEnabled(enabled: Boolean) = Unit
    override suspend fun setChatDisplayMode(mode: ChatDisplayMode) = Unit
    override suspend fun setChatOverlayOpacity(opacity: Float) = Unit
    override suspend fun setChatFontScale(scale: Float) = Unit
    override suspend fun setShowStatsForNerds(enabled: Boolean) = Unit
}

private class EmptyTokenRepo : AuthTokenRepository {
    private val state = MutableStateFlow<Map<Platform, PlatformAuthToken>>(emptyMap())
    override fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>> = state
    override suspend fun saveToken(token: PlatformAuthToken) = Unit
    override suspend fun clearToken(platform: Platform) = Unit
}
