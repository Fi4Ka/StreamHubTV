package tv.streamhub.provider.kick

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

@OptIn(ExperimentalCoroutinesApi::class)
class KickOAuthClientTest {

    @Test
    fun `buildAuthorizeUrl includes PKCE S256 challenge, state, and scopes`() {
        val client = KickOAuthClient()
        val url = client.buildAuthorizeUrl(
            clientId = "kick_client_123",
            redirectUri = "http://192.168.1.50:8765/oauth/callback/kick",
            state = "state_abc",
            codeChallenge = "challenge_xyz",
        )
        assertTrue(url.startsWith("https://id.kick.com/oauth/authorize?"))
        assertTrue(url.contains("client_id=kick_client_123"))
        assertTrue(url.contains("code_challenge=challenge_xyz"))
        assertTrue(url.contains("code_challenge_method=S256"))
        assertTrue(url.contains("state=state_abc"))
        assertTrue(url.contains("chat%3Awrite"))
    }

    @Test
    fun `exchangeAuthorizationCode returns PlatformAuthToken enriched with Kick username`() = runTest {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    val bodyJson = if (url.endsWith("/oauth/token")) {
                        """{"access_token":"kick_tok_1","refresh_token":"kick_ref_1","expires_in":7200,"scope":"user:read chat:write"}"""
                    } else {
                        """{"data":[{"user_id":42,"name":"KickStreamerRU"}]}"""
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(bodyJson.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val client = KickOAuthClient(
            httpClient = okHttp,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val token = client.exchangeAuthorizationCode(
            clientId = "kick_client_123",
            code = "auth_code_999",
            redirectUri = "http://192.168.1.50:8765/oauth/callback/kick",
            codeVerifier = "verifier_abc",
        ).getOrThrow()

        assertEquals(Platform.KICK, token.platform)
        assertEquals("kick_tok_1", token.token)
        assertEquals("kick_ref_1", token.refreshToken)
        assertEquals("KickStreamerRU", token.username)
        assertEquals("42", token.userId)

        val refreshed = client.refreshToken(
            refreshToken = "kick_ref_1",
            clientId = "kick_client_123",
        ).getOrThrow()
        assertEquals("kick_tok_1", refreshed.token)
        assertEquals("kick_client_123", refreshed.clientId)
    }

    @Test
    fun `fetchFollowedChannels paginates with Bearer token and deduplicates followed slugs`() = runTest {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    assertEquals("Bearer kick_tok_1", req.header("Authorization"))
                    val url = req.url.toString()
                    val bodyJson = if (url.contains("cursor=page2")) {
                        """{"data":[{"slug":"xqc","user":{"username":"xQc"}},""" +
                            """{"slug":"shroud","broadcaster_user_id":"77","user":{"username":"shroud"}}]}"""
                    } else {
                        """{"data":[{"slug":"xQc","broadcaster_user_id":"12","user":{"username":"xQc"}}],""" +
                            """"pagination":{"next_cursor":"page2"}}"""
                    }
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(bodyJson.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val client = KickOAuthClient(
            httpClient = okHttp,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val follows = client.fetchFollowedChannels("Bearer kick_tok_1", limit = 50).getOrThrow()
        assertEquals(2, follows.size)
        assertEquals(listOf("xqc", "shroud"), follows.map { it.slug })
        assertEquals("12", follows[0].externalUserId)
        assertEquals("77", follows[1].externalUserId)
    }
}
