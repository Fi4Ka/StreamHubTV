package tv.streamhub.feature.companion

import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.net.ServerSocket
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

class CompanionRoutesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `serves html on root without pin and enforces pin on api and ws`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val htmlResponse = client.get("/")
        assertEquals(HttpStatusCode.OK, htmlResponse.status)
        assertTrue(htmlResponse.bodyAsText().contains("StreamHub Companion"))

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/state").status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/state") { header("X-Companion-Pin", "0000") }.status,
        )
        assertEquals(HttpStatusCode.Unauthorized, client.get("/ws?pin=0000").status)

        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/state") { header("X-Companion-Pin", harness.pin) }.status,
        )
        assertEquals(
            HttpStatusCode.OK,
            client.get("/api/state?pin=${harness.pin}").status,
        )
    }

    @Test
    fun `adds and deletes favorites and broadcasts websocket state updates`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val wsClient = createClient { install(WebSockets) }
        wsClient.webSocket("/ws?pin=${harness.pin}") {
            harness.connectedClientsFlow.first { it == 1 }

            val addRes = client.post("/api/favorites") {
                header("X-Companion-Pin", harness.pin)
                contentType(ContentType.Application.Json)
                setBody("""{"input":"https://live.vkvideo.ru/Kuplinov","displayName":"Куплинов"}""")
            }
            assertEquals(HttpStatusCode.OK, addRes.status)
            val savedObj = json.parseToJsonElement(addRes.bodyAsText()).jsonObject
            assertEquals("VK_VIDEO", savedObj.getValue("platform").jsonPrimitive.content)
            assertEquals("kuplinov", savedObj.getValue("slug").jsonPrimitive.content)
            assertEquals("Куплинов", savedObj.getValue("displayName").jsonPrimitive.content)

            val wsFrame = incoming.receive() as Frame.Text
            assertEquals("""{"type":"state_updated"}""", wsFrame.readText())
        }
        harness.connectedClientsFlow.first { it == 0 }

        val invalidRes = client.post("/api/favorites") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"input":"https://youtube.com/watch?v=1"}""")
        }
        assertEquals(HttpStatusCode.BadRequest, invalidRes.status)

        val delRes = client.delete("/api/favorites/VK_VIDEO/kuplinov") {
            header("X-Companion-Pin", harness.pin)
        }
        assertEquals(HttpStatusCode.NoContent, delRes.status)
        assertTrue(harness.favoritesRepo.observeFavorites().first().isEmpty())
    }

    @Test
    fun `saves masks and clears auth tokens without ever exposing raw secret`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val secretToken = "super-secret-oauth-token-999"
        val saveRes = client.post("/api/tokens") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"platform":"TWITCH","token":"$secretToken","username":"tv_viewer"}""")
        }
        assertEquals(HttpStatusCode.OK, saveRes.status)
        assertFalse(saveRes.bodyAsText().contains(secretToken))

        val stateRes = client.get("/api/state") { header("X-Companion-Pin", harness.pin) }
        val stateBody = stateRes.bodyAsText()
        assertFalse("State JSON must never expose raw token", stateBody.contains(secretToken))
        val tokensObj = json.parseToJsonElement(stateBody).jsonObject.getValue("tokens").jsonObject
        val twitchStatus = tokensObj.getValue("TWITCH").jsonObject
        assertTrue(twitchStatus.getValue("configured").jsonPrimitive.boolean)
        assertEquals("tv_viewer", twitchStatus.getValue("username").jsonPrimitive.content)

        val backupRes = client.get("/api/backup?pin=${harness.pin}")
        assertEquals(HttpStatusCode.OK, backupRes.status)
        assertTrue(
            backupRes.headers[HttpHeaders.ContentDisposition].orEmpty()
                .contains("streamhub-backup.json"),
        )
        assertFalse("Backup JSON must never expose raw token", backupRes.bodyAsText().contains(secretToken))

        val clearRes = client.delete("/api/tokens/TWITCH") {
            header("X-Companion-Pin", harness.pin)
        }
        assertEquals(HttpStatusCode.NoContent, clearRes.status)
        val afterClear = client.get("/api/state") { header("X-Companion-Pin", harness.pin) }.bodyAsText()
        val clearedStatus = json.parseToJsonElement(afterClear)
            .jsonObject.getValue("tokens").jsonObject.getValue("TWITCH").jsonObject
        assertFalse(clearedStatus.getValue("configured").jsonPrimitive.boolean)
    }

    @Test
    fun `exports and imports backup settings and favorites`() = testApplication {
        val sourceHarness = TestCompanionHarness()
        sourceHarness.favoritesRepo.addFavorite(
            FavoriteChannel(
                platform = Platform.KICK,
                channelId = "xqc",
                slug = "xqc",
                displayName = "xQc",
                addedAtEpochMs = 100L,
            ),
        )
        sourceHarness.settingsRepo.setEmotePerformanceMode(EmotePerformanceMode.STATIC)
        sourceHarness.settingsRepo.setBufferProfile(PlayerBufferProfile.LOW_RAM_1_5GB)
        val exportedJson = CompanionBackupCodec.exportJson(
            favoritesRepository = sourceHarness.favoritesRepo,
            settingsRepository = sourceHarness.settingsRepo,
        )

        val targetHarness = TestCompanionHarness()
        application { targetHarness.configure(this) }

        val importRes = client.post("/api/backup") {
            header("X-Companion-Pin", targetHarness.pin)
            contentType(ContentType.Application.Json)
            setBody(exportedJson)
        }
        assertEquals(HttpStatusCode.OK, importRes.status)
        val importedCount = json.parseToJsonElement(importRes.bodyAsText())
            .jsonObject.getValue("importedFavorites").jsonPrimitive.int
        assertEquals(1, importedCount)

        val stateRes = client.get("/api/state") { header("X-Companion-Pin", targetHarness.pin) }
        val stateObj = json.parseToJsonElement(stateRes.bodyAsText()).jsonObject
        assertEquals(1, stateObj.getValue("favorites").jsonArray.size)
        val settingsObj = stateObj.getValue("settings").jsonObject
        assertEquals("STATIC", settingsObj.getValue("emotePerformanceMode").jsonPrimitive.content)
        assertEquals("LOW_RAM_1_5GB", settingsObj.getValue("bufferProfile").jsonPrimitive.content)
    }

    @Test
    fun `emits remote search and open channel commands`() = testApplication {
        val harness = TestCompanionHarness()
        application { harness.configure(this) }

        val searchRes = client.post("/api/remote/search") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"query":"  dota 2  "}""")
        }
        assertEquals(HttpStatusCode.Accepted, searchRes.status)

        val openRes = client.post("/api/remote/open") {
            header("X-Companion-Pin", harness.pin)
            contentType(ContentType.Application.Json)
            setBody("""{"platform":"VK_VIDEO","slug":"kuplinov","displayName":"Kuplinov"}""")
        }
        assertEquals(HttpStatusCode.Accepted, openRes.status)

        assertEquals(
            listOf(
                CompanionRemoteCommand.RunSearch("dota 2"),
                CompanionRemoteCommand.OpenChannel(Platform.VK_VIDEO, "kuplinov", "Kuplinov"),
            ),
            harness.emittedCommands,
        )
    }

    @Test
    fun `controller starts stops idempotently and captures port conflict error`() {
        val port = ServerSocket(0).use { it.localPort }
        val harness = TestCompanionHarness()
        val controller = CompanionServerController(
            favoritesRepository = harness.favoritesRepo,
            settingsRepository = harness.settingsRepo,
            authTokenRepository = harness.tokenRepo,
            loadWebAssetHtml = { "<html></html>" },
            resolveLocalIpAddress = { "192.168.1.55" },
            port = port,
        )
        try {
            controller.start()
            val runningState = controller.state.value
            assertTrue(runningState.isRunning)
            assertEquals("http://192.168.1.55:$port", runningState.localUrl)
            assertEquals(4, runningState.sessionPin.length)
            assertNotNull(runningState.qrMatrix)

            // Idempotent second call keeps same session PIN
            controller.start()
            assertEquals(runningState.sessionPin, controller.state.value.sessionPin)

            // Port conflict on another controller instance is caught into errorMessage
            val conflicting = CompanionServerController(
                favoritesRepository = harness.favoritesRepo,
                settingsRepository = harness.settingsRepo,
                authTokenRepository = harness.tokenRepo,
                loadWebAssetHtml = { "<html></html>" },
                resolveLocalIpAddress = { "192.168.1.55" },
                port = port,
            )
            conflicting.start()
            assertFalse(conflicting.state.value.isRunning)
            assertNotNull(conflicting.state.value.errorMessage)
        } finally {
            controller.stop()
            assertFalse(controller.state.value.isRunning)
        }
    }
}

private class TestCompanionHarness(
    val pin: String = "4321",
) {
    val favoritesRepo = FakeFavoritesRepository()
    val settingsRepo = FakeSettingsRepository()
    val tokenRepo = FakeAuthTokenRepository()
    val emittedCommands = mutableListOf<CompanionRemoteCommand>()

    val connectedClientsFlow = MutableStateFlow(0)

    fun configure(app: io.ktor.server.application.Application) {
        app.configureCompanionRouting(
            favoritesRepository = favoritesRepo,
            settingsRepository = settingsRepo,
            authTokenRepository = tokenRepo,
            sessionPinProvider = { pin },
            loadWebAssetHtml = { "<!doctype html><title>StreamHub Companion</title>" },
            onRemoteCommand = { emittedCommands.add(it) },
            onClientsCountChanged = { connectedClientsFlow.value = it },
        )
    }
}

private class FakeFavoritesRepository : FavoritesRepository {
    private val items = MutableStateFlow<List<FavoriteChannel>>(emptyList())

    override fun observeFavorites(): Flow<List<FavoriteChannel>> = items

    override suspend fun addFavorite(channel: FavoriteChannel) {
        items.update { current ->
            current.filterNot { it.compositeKey == channel.compositeKey } + channel
        }
    }

    override suspend fun removeFavorite(platform: Platform, channelId: String) {
        val key = "${platform.name}:$channelId"
        items.update { current -> current.filterNot { it.compositeKey == key } }
    }

    override suspend fun isFavorite(platform: Platform, channelId: String): Boolean {
        val key = "${platform.name}:$channelId"
        return items.value.any { it.compositeKey == key }
    }
}

private class FakeSettingsRepository : SettingsRepository {
    private val state = MutableStateFlow(AppSettings())

    override fun observeSettings(): Flow<AppSettings> = state

    override suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode) {
        state.update { it.copy(emotePerformanceMode = mode) }
    }

    override suspend fun setBufferProfile(profile: PlayerBufferProfile) {
        state.update { it.copy(bufferProfile = profile) }
    }

    override suspend fun setChatOverlayEnabled(enabled: Boolean) {
        state.update { it.copy(chatOverlayEnabled = enabled) }
    }

    override suspend fun setChatDisplayMode(mode: ChatDisplayMode) {
        state.update { it.copy(chatDisplayMode = mode, chatOverlayEnabled = mode != ChatDisplayMode.HIDDEN) }
    }

    override suspend fun setChatOverlayOpacity(opacity: Float) {
        state.update { it.copy(chatOverlayOpacity = opacity) }
    }

    override suspend fun setChatFontScale(scale: Float) {
        state.update { it.copy(chatFontScale = scale) }
    }

    override suspend fun setShowStatsForNerds(enabled: Boolean) {
        state.update { it.copy(showStatsForNerds = enabled) }
    }
}

private class FakeAuthTokenRepository : AuthTokenRepository {
    private val tokens = MutableStateFlow<Map<Platform, PlatformAuthToken>>(emptyMap())

    override fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>> = tokens

    override suspend fun saveToken(token: PlatformAuthToken) {
        tokens.update { it + (token.platform to token) }
    }

    override suspend fun clearToken(platform: Platform) {
        tokens.update { it - platform }
    }
}
