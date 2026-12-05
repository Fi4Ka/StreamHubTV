package tv.streamhub.provider.twitch

import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class TwitchDeviceAuthClientTest {

    @Test
    fun `executes RFC 8628 device flow, validates token, paginates followed channels, and refreshes token`() = runTest {
        var pollAttempt = 0
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val (code, body) = when {
                    url.endsWith("/oauth2/device") -> 200 to """
                        {
                          "device_code": "dev_abc",
                          "user_code": "WXYZ-1234",
                          "verification_uri": "https://www.twitch.tv/activate?device-code=WXYZ-1234",
                          "expires_in": 1800,
                          "interval": 5
                        }
                    """.trimIndent()
                    url.endsWith("/oauth2/token") && pollAttempt == 0 -> {
                        pollAttempt++
                        400 to """{"status":400,"message":"authorization_pending"}"""
                    }
                    url.endsWith("/oauth2/token") && pollAttempt == 1 -> {
                        pollAttempt++
                        400 to """{"status":400,"message":"slow_down"}"""
                    }
                    url.endsWith("/oauth2/token") -> {
                        pollAttempt++
                        200 to """
                            {
                              "access_token": "tok_live_999",
                              "refresh_token": "ref_live_888",
                              "expires_in": 14400,
                              "scope": ["user:read:follows", "chat:read", "chat:edit"]
                            }
                        """.trimIndent()
                    }
                    url.endsWith("/oauth2/validate") -> 200 to """
                        {"client_id":"cid_test","login":"proplayer","user_id":"777123","expires_in":14390}
                    """.trimIndent()
                    url.contains("/helix/channels/followed") && !url.contains("after=p2") -> 200 to """
                        {
                          "data": [
                            {"broadcaster_id":"1","broadcaster_login":"shroud","broadcaster_name":"shroud"}
                          ],
                          "pagination": {"cursor": "p2"}
                        }
                    """.trimIndent()
                    url.contains("/helix/channels/followed") -> 200 to """
                        {
                          "data": [
                            {"broadcaster_id":"2","broadcaster_login":"tarik","broadcaster_name":"tarik"}
                          ],
                          "pagination": {}
                        }
                    """.trimIndent()
                    else -> 404 to "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = TwitchDeviceAuthClient(httpClient = mockClient)

        val session = client.requestDeviceCode().getOrThrow()
        assertEquals("WXYZ-1234", session.userCode)
        assertEquals("dev_abc", session.deviceCode)

        assertEquals(DeviceTokenPollResult.Pending, client.pollDeviceToken(session.deviceCode))
        assertEquals(DeviceTokenPollResult.SlowDown, client.pollDeviceToken(session.deviceCode))
        val auth = client.pollDeviceToken(session.deviceCode)
        assertTrue(auth is DeviceTokenPollResult.Authorized)
        val authorized = auth as DeviceTokenPollResult.Authorized
        assertEquals("tok_live_999", authorized.accessToken)
        assertEquals("ref_live_888", authorized.refreshToken)

        val validated = client.validateToken(authorized.accessToken).getOrThrow()
        assertEquals("proplayer", validated.login)
        assertEquals("777123", validated.userId)

        val follows = client.fetchFollowedChannels(
            accessToken = authorized.accessToken,
            userId = validated.userId,
            clientId = validated.clientId,
        ).getOrThrow()
        assertEquals(listOf("shroud", "tarik"), follows.map { it.slug })
        assertTrue(follows.all { it.platform == Platform.TWITCH })

        val refreshed = client.refreshToken(authorized.refreshToken, validated.clientId).getOrThrow()
        assertEquals("tok_live_999", refreshed.token)
    }
}
