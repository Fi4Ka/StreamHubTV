package tv.streamhub.provider.twitch

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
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
import tv.streamhub.core.network.OAuthBuiltinClients
import tv.streamhub.core.network.ensureJsonPayload
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

data class TwitchDeviceCodeSession(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresInSec: Int,
    val intervalSec: Int,
    val qrVerificationUri: String = OAuthBuiltinClients.buildTwitchActivateQrUrl(verificationUri, userCode),
)

data class TwitchValidatedUser(
    val userId: String,
    val login: String,
    val clientId: String,
    val expiresInSec: Long,
)

sealed interface DeviceTokenPollResult {
    data object Pending : DeviceTokenPollResult
    data object SlowDown : DeviceTokenPollResult
    data object Expired : DeviceTokenPollResult
    data class Authorized(
        val accessToken: String,
        val refreshToken: String,
        val expiresInSec: Long,
        val scopes: List<String>,
    ) : DeviceTokenPollResult
    data class Error(val message: String) : DeviceTokenPollResult
}

/**
 * Standard RFC 8628 OAuth 2.0 Device Authorization Grant client for Twitch TV login
 * plus Helix Followed Channels import (zero third-party backend required).
 */
class TwitchDeviceAuthClient(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val oauthBaseUrl: String = DEFAULT_OAUTH_BASE_URL,
    private val helixBaseUrl: String = DEFAULT_HELIX_BASE_URL,
    private val json: Json = NetworkClientFactory.defaultJson,
) {
    suspend fun requestDeviceCode(
        clientId: String = DEFAULT_DEVICE_CLIENT_ID,
        scopes: List<String> = DEFAULT_SCOPES,
    ): Result<TwitchDeviceCodeSession> = runCatching {
        withContext(ioDispatcher) {
            val form = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("scopes", scopes.joinToString(" "))
                .build()
            val req = Request.Builder()
                .url("${oauthBaseUrl.trimEnd('/')}/oauth2/device")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(form)
                .build()
            httpClient.newCall(req).executeAsync().use { res ->
                val body = res.body?.readBoundedUtf8().orEmpty()
                if (!res.isSuccessful) {
                    throw IOException("Twitch Device OAuth HTTP ${res.code}")
                }
                parseDeviceCodeResponse(json, ensureJsonPayload(body, "Twitch Device OAuth"))
                    ?: throw IOException("Некорректный ответ Twitch Device OAuth")
            }
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun pollDeviceToken(
        deviceCode: String,
        clientId: String = DEFAULT_DEVICE_CLIENT_ID,
    ): DeviceTokenPollResult = withContext(ioDispatcher) {
        runCatching {
            val form = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("scopes", DEFAULT_SCOPES.joinToString(" "))
                .add("device_code", deviceCode.trim())
                .add("grant_type", DEVICE_GRANT_TYPE)
                .build()
            val req = Request.Builder()
                .url("${oauthBaseUrl.trimEnd('/')}/oauth2/token")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(form)
                .build()
            httpClient.newCall(req).executeAsync().use { res ->
                val body = res.body?.readBoundedUtf8().orEmpty()
                parseDeviceTokenPollResponse(json, res.code, ensureJsonPayload(body, "Twitch OAuth"))
            }
        }.onFailure { if (it is CancellationException) throw it }
            .getOrElse { DeviceTokenPollResult.Error(it.message ?: "Ошибка сети OAuth") }
    }

    suspend fun validateToken(accessToken: String): Result<TwitchValidatedUser> = runCatching {
        withContext(ioDispatcher) {
            val raw = stripOAuthPrefix(accessToken)
            val req = Request.Builder()
                .url("${oauthBaseUrl.trimEnd('/')}/oauth2/validate")
                .header("Authorization", "OAuth $raw")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .get()
                .build()
            httpClient.newCall(req).executeAsync().use { res ->
                val body = res.body?.readBoundedUtf8().orEmpty()
                if (!res.isSuccessful) throw IOException("Токен Twitch недействителен (HTTP ${res.code})")
                parseValidateResponse(json, ensureJsonPayload(body, "Twitch OAuth"))
                    ?: throw IOException("Не удалось проверить токен Twitch")
            }
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun refreshToken(
        refreshToken: String,
        clientId: String = DEFAULT_DEVICE_CLIENT_ID,
    ): Result<PlatformAuthToken> = runCatching {
        withContext(ioDispatcher) {
            val form = FormBody.Builder()
                .add("client_id", clientId.trim())
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken.trim())
                .build()
            val req = Request.Builder()
                .url("${oauthBaseUrl.trimEnd('/')}/oauth2/token")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(form)
                .build()
            httpClient.newCall(req).executeAsync().use { res ->
                val body = res.body?.readBoundedUtf8().orEmpty()
                if (!res.isSuccessful) throw IOException("Не удалось обновить токен Twitch (HTTP ${res.code})")
                val obj = json.parseToJsonElement(ensureJsonPayload(body, "Twitch OAuth")).jsonObject
                val newAccess = obj.str("access_token")?.takeIf { it.isNotBlank() }
                    ?: throw IOException("Пустой access_token при обновлении")
                val newRefresh = obj.str("refresh_token").orEmpty().ifBlank { refreshToken }
                val expiresIn = obj.long("expires_in") ?: 14_400L
                val now = System.currentTimeMillis()
                PlatformAuthToken(
                    platform = Platform.TWITCH,
                    token = newAccess,
                    refreshToken = newRefresh,
                    expiresAtEpochMs = now + expiresIn * 1_000L,
                    updatedAtEpochMs = now,
                    clientId = clientId,
                )
            }
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun fetchFollowedChannels(
        accessToken: String,
        userId: String,
        clientId: String = DEFAULT_DEVICE_CLIENT_ID,
        limit: Int = MAX_FOLLOWS_IMPORT,
    ): Result<List<FavoriteChannel>> = runCatching {
        withContext(ioDispatcher) {
            val rawToken = stripOAuthPrefix(accessToken)
            val collected = ArrayList<FavoriteChannel>()
            var cursor: String? = null
            val now = System.currentTimeMillis()
            while (collected.size < limit) {
                val pageSize = (limit - collected.size).coerceIn(1, 100)
                val cursorParam = cursor?.let { "&after=$it" }.orEmpty()
                val url = "${helixBaseUrl.trimEnd('/')}/helix/channels/followed" +
                    "?user_id=$userId&first=$pageSize$cursorParam"
                val req = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $rawToken")
                    .header("Client-Id", clientId.trim())
                    .header("Accept", "application/json")
                    .header("User-Agent", AppVersionConstants.USER_AGENT)
                    .get()
                    .build()
                val (items, nextCursor) = httpClient.newCall(req).executeAsync().use { res ->
                    val body = res.body?.readBoundedUtf8().orEmpty()
                    if (!res.isSuccessful) throw IOException("Twitch Helix HTTP ${res.code}")
                    parseFollowedPage(json, ensureJsonPayload(body, "Twitch Helix"), now)
                }
                collected += items
                if (nextCursor.isNullOrBlank() || items.isEmpty()) break
                cursor = nextCursor
            }
            collected.distinctBy { it.compositeKey }
        }
    }.onFailure { if (it is CancellationException) throw it }

    companion object {
        const val DEFAULT_OAUTH_BASE_URL = "https://id.twitch.tv"
        const val DEFAULT_HELIX_BASE_URL = "https://api.twitch.tv"
        const val DEFAULT_DEVICE_CLIENT_ID = "kimne78kx3ncx6brgo4mv6wki5h1ko"
        const val DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        const val MAX_FOLLOWS_IMPORT = 150
        val DEFAULT_SCOPES = listOf("user:read:follows", "chat:read", "chat:edit")
    }
}

internal fun parseDeviceCodeResponse(json: Json, rawJson: String): TwitchDeviceCodeSession? {
    val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    val deviceCode = obj.str("device_code")?.takeIf { it.isNotBlank() }
    val userCode = obj.str("user_code")?.takeIf { it.isNotBlank() }
    val verifyUri = obj.str("verification_uri")?.takeIf { it.startsWith("https://") }
    if (deviceCode == null || userCode == null || verifyUri == null) return null
    return TwitchDeviceCodeSession(
        deviceCode = deviceCode,
        userCode = userCode,
        verificationUri = verifyUri,
        expiresInSec = (obj.int("expires_in") ?: 1800).coerceAtLeast(60),
        intervalSec = (obj.int("interval") ?: 5).coerceIn(2, 30),
    )
}

internal fun parseDeviceTokenPollResponse(json: Json, httpCode: Int, rawJson: String): DeviceTokenPollResult {
    val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
        ?: return DeviceTokenPollResult.Error("Некорректный ответ сервера ($httpCode)")
    if (httpCode in 200..299) {
        val access = obj.str("access_token")?.takeIf { it.isNotBlank() }
            ?: return DeviceTokenPollResult.Error("Отсутствует access_token")
        val refresh = obj.str("refresh_token").orEmpty()
        val expiresIn = obj.long("expires_in") ?: 14_400L
        val scopes = obj.arr("scope")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return DeviceTokenPollResult.Authorized(access, refresh, expiresIn, scopes)
    }
    val errMsg = (obj.str("message") ?: obj.str("error")).orEmpty().lowercase()
    return when {
        "authorization_pending" in errMsg -> DeviceTokenPollResult.Pending
        "slow_down" in errMsg -> DeviceTokenPollResult.SlowDown
        "expired" in errMsg || "invalid device code" in errMsg -> DeviceTokenPollResult.Expired
        else -> DeviceTokenPollResult.Error(obj.str("message") ?: "Ошибка авторизации (HTTP $httpCode)")
    }
}

internal fun parseValidateResponse(json: Json, rawJson: String): TwitchValidatedUser? {
    val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    val userId = obj.str("user_id")?.takeIf { it.isNotBlank() }
    val login = obj.str("login")?.takeIf { it.isNotBlank() }
    if (userId == null || login == null) return null
    return TwitchValidatedUser(
        userId = userId,
        login = login,
        clientId = obj.str("client_id").orEmpty(),
        expiresInSec = obj.long("expires_in") ?: 0L,
    )
}

internal fun parseFollowedPage(
    json: Json,
    rawJson: String,
    timestampMs: Long,
): Pair<List<FavoriteChannel>, String?> {
    val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
        ?: return emptyList<FavoriteChannel>() to null
    val data = obj.arr("data") ?: return emptyList<FavoriteChannel>() to null
    val channels = data.mapNotNull { el ->
        val item = el as? JsonObject ?: return@mapNotNull null
        val login = item.str("broadcaster_login")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return@mapNotNull null
        val name = item.str("broadcaster_name")?.trim()?.takeIf { it.isNotEmpty() } ?: login
        val id = item.str("broadcaster_id")?.trim()
        FavoriteChannel(
            platform = Platform.TWITCH,
            channelId = login,
            slug = login,
            displayName = name,
            addedAtEpochMs = timestampMs,
            externalUserId = id,
        )
    }
    val cursor = obj.obj("pagination")?.str("cursor")
    return channels to cursor
}

private fun stripOAuthPrefix(raw: String): String =
    raw.trim().removePrefix("oauth:").removePrefix("Bearer ").trim()

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
