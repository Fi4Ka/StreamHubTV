package tv.streamhub.provider.vkvideo

import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.network.AppVersionConstants
import tv.streamhub.core.network.NetworkClientFactory
import tv.streamhub.core.network.ensureJsonPayload
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

data class VkIdUserInfo(
    val userId: String,
    val displayName: String,
)

/**
 * Official VK ID OAuth 2.1 PKCE client (`id.vk.com/authorize` + `/oauth2/auth` + `/oauth2/user_info`)
 * plus optional VK Video Live followed blogs import.
 */
class VkIdOAuthClient(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val vkIdBaseUrl: String = DEFAULT_VK_ID_BASE_URL,
    private val vkLiveApiBaseUrl: String = VkVideoLiveProvider.DEFAULT_BASE_URL,
    private val json: Json = NetworkClientFactory.defaultJson,
) {

    fun buildAuthorizeUrl(
        clientId: String,
        redirectUri: String,
        state: String,
        codeChallenge: String,
        scope: String = DEFAULT_SCOPE,
    ): String {
        val base = vkIdBaseUrl.trimEnd('/')
        val query = listOf(
            "response_type" to "code",
            "client_id" to clientId.trim(),
            "redirect_uri" to redirectUri.trim(),
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "scope" to scope,
        ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        return "$base/authorize?$query"
    }

    suspend fun exchangeAuthorizationCode(
        clientId: String,
        code: String,
        deviceId: String,
        redirectUri: String,
        codeVerifier: String,
        state: String,
    ): Result<PlatformAuthToken> = runCatching {
        withContext(ioDispatcher) {
            val form = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("client_id", clientId.trim())
                .add("code", code.trim())
                .add("code_verifier", codeVerifier.trim())
                .add("device_id", deviceId.trim())
                .add("redirect_uri", redirectUri.trim())
                .add("state", state.trim())
                .build()
            val req = Request.Builder()
                .url("${vkIdBaseUrl.trimEnd('/')}/oauth2/auth")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(form)
                .build()
            val body = executeForBody(req, "VK ID OAuth token exchange")
            val parsed = parseVkIdTokenResponse(json, body, clientId.trim())
                ?: throw IOException("Некорректный ответ VK ID OAuth")
            val userInfo = fetchUserInfo(parsed.token, clientId.trim()).getOrNull()
            parsed.copy(
                username = userInfo?.displayName?.ifBlank { parsed.username } ?: parsed.username,
                userId = userInfo?.userId?.ifBlank { parsed.userId } ?: parsed.userId,
                deviceId = deviceId.trim(),
            )
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun refreshToken(
        refreshToken: String,
        clientId: String,
        deviceId: String,
        state: String = "refresh_${System.currentTimeMillis()}",
    ): Result<PlatformAuthToken> = runCatching {
        withContext(ioDispatcher) {
            val form = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("client_id", clientId.trim())
                .add("refresh_token", refreshToken.trim())
                .add("device_id", deviceId.trim())
                .add("state", state.trim())
                .build()
            val req = Request.Builder()
                .url("${vkIdBaseUrl.trimEnd('/')}/oauth2/auth")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(form)
                .build()
            val body = executeForBody(req, "VK ID OAuth token refresh")
            val parsed = parseVkIdTokenResponse(json, body, clientId.trim())
                ?: throw IOException("Некорректный ответ обновления токена VK ID")
            parsed.copy(deviceId = deviceId.trim())
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun fetchUserInfo(accessToken: String, clientId: String): Result<VkIdUserInfo> = runCatching {
        withContext(ioDispatcher) {
            val clean = VkChatSendCodec.sanitizeBearerToken(accessToken)
            val form = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("access_token", clean)
                .build()
            val req = Request.Builder()
                .url("${vkIdBaseUrl.trimEnd('/')}/oauth2/user_info")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(form)
                .build()
            val body = executeForBody(req, "VK ID user_info")
            parseVkIdUserInfo(json, body)
                ?: throw IOException("Не удалось получить профиль VK ID")
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun fetchFollowedChannels(accessToken: String, limit: Int = 100): Result<List<FavoriteChannel>> =
        runCatching {
            withContext(ioDispatcher) {
                val clean = VkChatSendCodec.sanitizeBearerToken(accessToken)
                val safeLimit = limit.coerceIn(1, 100)
                val req = Request.Builder()
                    .url("${vkLiveApiBaseUrl.trimEnd('/')}/user/subscription/?limit=$safeLimit")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer $clean")
                    .header("Referer", "https://live.vkvideo.ru/")
                    .header("User-Agent", AppVersionConstants.USER_AGENT)
                    .get()
                    .build()
                val body = executeForBody(req, "VK Video Live subscriptions")
                parseVkFollowedBlogs(json, body)
            }
        }.onFailure { if (it is CancellationException) throw it }

    private suspend fun executeForBody(request: Request, label: String): String =
        httpClient.newCall(request).executeAsync().use { res ->
            val body = res.body?.readBoundedUtf8().orEmpty()
            if (!res.isSuccessful) {
                throw IOException("$label HTTP ${res.code}")
            }
            ensureJsonPayload(body, label)
        }

    companion object {
        const val DEFAULT_VK_ID_BASE_URL = "https://id.vk.com"
        const val DEFAULT_SCOPE = "vkid.personal_info"
    }
}

internal fun parseVkIdTokenResponse(
    json: Json,
    rawJson: String,
    clientId: String,
    nowMs: Long = System.currentTimeMillis(),
): PlatformAuthToken? {
    val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    val access = (obj["access_token"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val refresh = (obj["refresh_token"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val expiresIn = (obj["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3_600L
    val userId = (obj["user_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val scopeList = (obj["scope"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        .split(' ').map { it.trim() }.filter { it.isNotEmpty() }
    return PlatformAuthToken(
        platform = Platform.VK_VIDEO,
        token = access,
        username = if (userId.isNotEmpty()) "vk_$userId" else "",
        updatedAtEpochMs = nowMs,
        refreshToken = refresh,
        expiresAtEpochMs = nowMs + expiresIn * 1_000L,
        scopes = scopeList,
        userId = userId,
        clientId = clientId,
    )
}

internal fun parseVkIdUserInfo(json: Json, rawJson: String): VkIdUserInfo? {
    val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    val user = root["user"] as? JsonObject ?: root
    val userId = (user["user_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val firstName = (user["first_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val lastName = (user["last_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val fullName = listOf(firstName, lastName).filter { it.isNotEmpty() }.joinToString(" ")
    if (fullName.isEmpty() && userId.isEmpty()) return null
    return VkIdUserInfo(
        userId = userId,
        displayName = fullName.ifEmpty { "vk_$userId" },
    )
}

internal fun parseVkFollowedBlogs(
    json: Json,
    rawJson: String,
    nowMs: Long = System.currentTimeMillis(),
): List<FavoriteChannel> {
    val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
    val dataObj = root["data"] as? JsonObject ?: root
    val items = (dataObj["subscriptions"] as? JsonArray)
        ?: (dataObj["blogs"] as? JsonArray)
        ?: (dataObj["items"] as? JsonArray)
        ?: return emptyList()
    return items.mapNotNull { el ->
        val obj = el as? JsonObject ?: return@mapNotNull null
        val blog = (obj["blog"] as? JsonObject) ?: obj
        val slug = (blog["blogUrl"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        val title = (blog["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: slug
        FavoriteChannel(
            platform = Platform.VK_VIDEO,
            channelId = slug,
            slug = slug,
            displayName = title,
            addedAtEpochMs = nowMs,
        )
    }
}
