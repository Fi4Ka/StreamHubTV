package tv.streamhub.provider.vkvideo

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
class VkIdOAuthClientTest {

    @Test
    fun `buildAuthorizeUrl targets id vk com with S256 PKCE parameters`() {
        val client = VkIdOAuthClient()
        val url = client.buildAuthorizeUrl(
            clientId = "51999999",
            redirectUri = "http://192.168.1.50:8765/oauth/callback/vk_video",
            state = "vk_state_1",
            codeChallenge = "vk_challenge_1",
        )
        assertTrue(url.startsWith("https://id.vk.com/authorize?"))
        assertTrue(url.contains("client_id=51999999"))
        assertTrue(url.contains("code_challenge=vk_challenge_1"))
        assertTrue(url.contains("code_challenge_method=S256"))
    }

    @Test
    fun `exchangeAuthorizationCode and fetchFollowedChannels parse VK ID token, user_info, and subscriptions`() =
        runTest {
            val okHttp = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val url = chain.request().url.toString()
                        val bodyJson = when {
                            url.endsWith("/oauth2/auth") ->
                                """{"access_token":"vk_tok_1","refresh_token":"vk_ref_1","expires_in":3600,"user_id":777}"""
                            url.endsWith("/oauth2/user_info") ->
                                """{"user":{"user_id":"777","first_name":"Иван","last_name":"Стример"}}"""
                            else ->
                                """{"data":{"subscriptions":[{"blog":{"blogUrl":"dotasamka","title":"dotasamka"}}]}}"""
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

            val client = VkIdOAuthClient(
                httpClient = okHttp,
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            )
            val token = client.exchangeAuthorizationCode(
                clientId = "51999999",
                code = "vk_code_1",
                deviceId = "dev_123",
                redirectUri = "http://192.168.1.50:8765/oauth/callback/vk_video",
                codeVerifier = "verifier_1",
                state = "vk_state_1",
            ).getOrThrow()

            assertEquals(Platform.VK_VIDEO, token.platform)
            assertEquals("vk_tok_1", token.token)
            assertEquals("Иван Стример", token.username)
            assertEquals("777", token.userId)
            assertEquals("dev_123", token.deviceId)

            val refreshed = client.refreshToken(
                refreshToken = "vk_ref_1",
                clientId = "51999999",
                deviceId = "dev_123",
            ).getOrThrow()
            assertEquals("vk_tok_1", refreshed.token)
            assertEquals("dev_123", refreshed.deviceId)

            val subs = client.fetchFollowedChannels("vk_tok_1").getOrThrow()
            assertEquals(1, subs.size)
            assertEquals("dotasamka", subs[0].slug)
            assertEquals(Platform.VK_VIDEO, subs[0].platform)
        }
}
