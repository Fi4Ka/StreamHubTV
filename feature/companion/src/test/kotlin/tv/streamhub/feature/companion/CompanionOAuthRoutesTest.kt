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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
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
