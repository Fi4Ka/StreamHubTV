package tv.streamhub.feature.companion

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

class CompanionOAuthRoutesTest {

    @Test
    fun `PKCE OAuth bridge saves client IDs, starts Kick PKCE, and enforces single-use CSRF state`() = testApplication {
        val settingsRepo = FakeSettingsRepo()
        val bridge = CompanionPkceBridge(
            buildAuthorizeUrl = { platform, clientId, redirectUri, state, challenge ->
                "https://id.kick.com/oauth/authorize?client_id=$clientId&state=$state&code_challenge=$challenge&redirect_uri=$redirectUri&p=${platform.name}"
            },
            completeAuthorization = { _, _, code, _, _, verifier, _ ->
                if (code == "good_code" && verifier.length >= 43) {
                    Result.success(CompanionPkceCompletionResult(username = "KickHero", importedCount = 3))
                } else {
                    Result.failure(IllegalArgumentException("bad code"))
                }
            },
        )
        application {
            configureCompanionRouting(
                favoritesRepository = FakeFavoritesRepo(),
                settingsRepository = settingsRepo,
                authTokenRepository = FakeTokenRepo(),
                sessionPinProvider = { "654321" },
                loadWebAssetHtml = { "<html>ok</html>" },
                pkceBridge = bridge,
            )
        }

        val saveRes = client.post("/api/settings/oauth-clients") {
            header("X-Companion-Pin", "654321")
            contentType(ContentType.Application.Json)
            setBody("""{"kickClientId":"kick_pub_12345","vkClientId":"51999999"}""")
        }
        assertEquals(HttpStatusCode.OK, saveRes.status)
        assertEquals("kick_pub_12345", settingsRepo.state.value.kickOAuthClientId)
        assertEquals("51999999", settingsRepo.state.value.vkIdOAuthClientId)

        val startRes = client.post("/api/oauth/kick/start") {
            header("X-Companion-Pin", "654321")
            contentType(ContentType.Application.Json)
            setBody("""{}""")
        }
        assertEquals(HttpStatusCode.OK, startRes.status)
        val startJson = startRes.bodyAsText()
        val stateVal = Regex(""""state":"([^"]+)"""").find(startJson)!!.groupValues[1]
        assertTrue(startJson.contains("id.kick.com/oauth/authorize"))

        // Browser callback succeeds once with valid CSRF state
        val cbRes = client.get("/oauth/callback/kick?code=good_code&state=$stateVal")
        assertEquals(HttpStatusCode.OK, cbRes.status)
        assertTrue(cbRes.bodyAsText().contains("KickHero"))

        // Replay of the exact same CSRF state MUST fail
        val replayRes = client.get("/oauth/callback/kick?code=good_code&state=$stateVal")
        assertEquals(HttpStatusCode.BadRequest, replayRes.status)
    }

    @Test
    fun `controller idle stop keeps server alive while PKCE OAuth session is pending and stops after expiry`() =
        runBlocking {
            val port = ServerSocket(0).use { it.localPort }
            var nowMs = 1_000_000L
            val settingsRepo = FakeSettingsRepo()
            settingsRepo.updateSettings { it.copy(kickOAuthClientId = "kick_client_pkce_guard") }
            val controller = CompanionServerController(
                favoritesRepository = FakeFavoritesRepo(),
                settingsRepository = settingsRepo,
                authTokenRepository = FakeTokenRepo(),
                loadWebAssetHtml = { "<html>ok</html>" },
                resolveLocalIpAddress = { "192.168.1.55" },
                port = port,
                clockMs = { nowMs },
            )
            controller.setPkceBridge(
                CompanionPkceBridge(
                    buildAuthorizeUrl = { _, clientId, redirectUri, state, challenge ->
                        "https://id.kick.com/oauth/authorize?client_id=$clientId&redirect_uri=$redirectUri" +
                            "&state=$state&code_challenge=$challenge"
                    },
                ),
            )
            try {
                controller.start()
                assertTrue(controller.state.value.isRunning)
                val pin = controller.state.value.sessionPin

                val startUrl = URL("http://127.0.0.1:$port/api/oauth/kick/start")
                val startConn = (startUrl.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("X-Companion-Pin", pin)
                    setRequestProperty("Content-Type", "application/json")
                }
                startConn.outputStream.use { it.write("{}".toByteArray(Charsets.UTF_8)) }
                assertEquals(200, startConn.responseCode)
                startConn.disconnect()

                // Idle stop must NOT kill the server while user is completing OAuth PKCE in phone browser
                controller.stopAsync(delayMs = 60L)
                delay(150L)
                assertTrue(controller.state.value.isRunning)

                // Once PKCE session expires (10 min TTL), idle stop shuts down the server cleanly
                nowMs += PkceSessionStore.SESSION_TTL_MS + 1_000L
                controller.stopAsync(delayMs = 60L)
                delay(150L)
                assertFalse(controller.state.value.isRunning)
            } finally {
                controller.stop()
            }
        }

    @Test
    fun `resolvePkceRedirectAndState uses GitHub Pages relay with encoded LAN IP when preferRelay is true`() {
        val (redirectUri, state) = resolvePkceRedirectAndState(
            platform = Platform.VK_VIDEO,
            baseState = "abcdefghijklmnop1234567890",
            lanIp = "192.168.10.25",
            serverPort = 8765,
            preferRelay = true,
        )
        assertEquals(tv.streamhub.core.network.OAuthBuiltinClients.DEFAULT_OAUTH_RELAY_URL, redirectUri)
        val decoded = tv.streamhub.core.network.OAuthBuiltinClients.decodeLanRelayState(state)
        assertEquals(
            tv.streamhub.core.network.OAuthBuiltinClients.DecodedLanRelayTarget(
                platform = Platform.VK_VIDEO,
                host = "192.168.10.25",
                port = 8765,
            ),
            decoded,
        )
    }

    @Test
    fun `startDirectPkceQrLogin starts server, generates QR matrix, and accepts browser callback`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        var completedCode = ""
        val controller = CompanionServerController(
            favoritesRepository = FakeFavoritesRepo(),
            settingsRepository = FakeSettingsRepo(),
            authTokenRepository = FakeTokenRepo(),
            loadWebAssetHtml = { "<html>ok</html>" },
            resolveLocalIpAddress = { "127.0.0.1" },
            port = port,
        )
        controller.setPkceBridge(
            CompanionPkceBridge(
                buildAuthorizeUrl = { _, clientId, redirectUri, state, challenge ->
                    "https://id.vk.com/authorize?client_id=$clientId&redirect_uri=$redirectUri" +
                        "&state=$state&code_challenge=$challenge"
                },
                completeAuthorization = { _, _, code, _, _, _, _ ->
                    completedCode = code
                    Result.success(CompanionPkceCompletionResult(username = "VkHero", importedCount = 5))
                },
            ),
        )
        try {
            val session = controller.startDirectPkceQrLogin(
                platform = Platform.VK_VIDEO,
                customClientId = "vk_app_12345",
            ).getOrThrow()
            assertTrue(controller.state.value.isRunning)
            assertTrue(session.qrMatrix.size > 0)
            val stateParam = parseQueryParamsFromUrl(session.authorizeUrl)["state"].orEmpty()
            assertTrue(stateParam.isNotEmpty())

            val cbConn = (
                URL("http://127.0.0.1:$port/oauth/callback/vk_video?code=vk_code_42&state=$stateParam&device_id=dev1")
                    .openConnection() as HttpURLConnection
                )
            assertEquals(200, cbConn.responseCode)
            cbConn.disconnect()
            assertEquals("vk_code_42", completedCode)
        } finally {
            controller.stop()
        }
    }

    private class FakeFavoritesRepo : FavoritesRepository {
        private val flow = MutableStateFlow<List<FavoriteChannel>>(emptyList())
        override fun observeFavorites(): Flow<List<FavoriteChannel>> = flow
        override suspend fun addFavorite(channel: FavoriteChannel) = Unit
        override suspend fun removeFavorite(platform: Platform, channelId: String) = Unit
        override suspend fun isFavorite(platform: Platform, channelId: String): Boolean = false
    }

    private class FakeSettingsRepo : SettingsRepository {
        val state = MutableStateFlow(AppSettings())
        override fun observeSettings(): Flow<AppSettings> = state
        override suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode) = Unit
        override suspend fun setBufferProfile(profile: PlayerBufferProfile) = Unit
        override suspend fun setChatOverlayEnabled(enabled: Boolean) = Unit
        override suspend fun setChatDisplayMode(mode: ChatDisplayMode) = Unit
        override suspend fun setChatOverlayOpacity(opacity: Float) = Unit
        override suspend fun setChatFontScale(scale: Float) = Unit
        override suspend fun setShowStatsForNerds(enabled: Boolean) = Unit
        override suspend fun setAutoFrameRateEnabled(enabled: Boolean) = Unit
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            state.value = transform(state.value)
        }
    }

    private class FakeTokenRepo : AuthTokenRepository {
        private val flow = MutableStateFlow<Map<Platform, PlatformAuthToken>>(emptyMap())
        override fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>> = flow
        override suspend fun saveToken(token: PlatformAuthToken) = Unit
        override suspend fun clearToken(platform: Platform) = Unit
    }
}
