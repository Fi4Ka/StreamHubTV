package tv.streamhub.provider.kick

import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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

data class KickAuthUserInfo(
    val userId: String,
    val username: String,
)

/**
 * Official Kick OAuth 2.1 PKCE client (`id.kick.com/oauth/authorize`, `/oauth/token`,
 * and `api.kick.com/public/v1/users`). Zero third-party backend required.
 */
class KickOAuthClient(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val oauthBaseUrl: String = DEFAULT_OAUTH_BASE_URL,
    private val apiBaseUrl: String = KickProvider.DEFAULT_OFFICIAL_API_BASE_URL,
    private val webBaseUrl: String = KickProvider.DEFAULT_BASE_URL,
    private val json: Json = NetworkClientFactory.defaultJson,
) {

    fun buildAuthorizeUrl(
        clientId: String,
        redirectUri: String,
        state: String,
        codeChallenge: String,
        scopes: List<String> = DEFAULT_SCOPES,
    ): String {
        val base = oauthBaseUrl.trimEnd('/')
        val query = listOf(
            "response_type" to "code",
            "client_id" to clientId.trim(),
            "redirect_uri" to redirectUri.trim(),
            "scope" to scopes.joinToString(" "),
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "state" to state,
        ).joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        return "$base/oauth/authorize?$query"
    }

    suspend fun exchangeAuthorizationCode(
        clientId: String,
        code: String,
        redirectUri: String,
        codeVerifier: String,
        clientSecret: String? = null,
    ): Result<PlatformAuthToken> = runCatching {
        withContext(ioDispatcher) {
            val formBuilder = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("client_id", clientId.trim())
                .add("code", code.trim())
                .add("redirect_uri", redirectUri.trim())
                .add("code_verifier", codeVerifier.trim())
            clientSecret?.trim()?.takeIf { it.isNotEmpty() }?.let {
                formBuilder.add("client_secret", it)
            }
            val req = Request.Builder()
                .url("${oauthBaseUrl.trimEnd('/')}/oauth/token")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(formBuilder.build())
                .build()
            val body = executeForBody(req, "Kick OAuth token exchange")
            val parsed = parseKickTokenResponse(json, body, clientId.trim())
                ?: throw IOException("Некорректный ответ Kick OAuth")
            val userInfo = fetchCurrentUser(parsed.token).getOrNull()
            parsed.copy(
                username = userInfo?.username.orEmpty(),
                userId = userInfo?.userId.orEmpty(),
            )
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun refreshToken(
        refreshToken: String,
        clientId: String,
        clientSecret: String? = null,
    ): Result<PlatformAuthToken> = runCatching {
        withContext(ioDispatcher) {
            val formBuilder = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("client_id", clientId.trim())
                .add("refresh_token", refreshToken.trim())
            clientSecret?.trim()?.takeIf { it.isNotEmpty() }?.let {
                formBuilder.add("client_secret", it)
            }
            val req = Request.Builder()
                .url("${oauthBaseUrl.trimEnd('/')}/oauth/token")
                .header("Accept", "application/json")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .post(formBuilder.build())
                .build()
            val body = executeForBody(req, "Kick OAuth token refresh")
            parseKickTokenResponse(json, body, clientId.trim())
                ?: throw IOException("Некорректный ответ обновления токена Kick")
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun fetchCurrentUser(accessToken: String): Result<KickAuthUserInfo> = runCatching {
        withContext(ioDispatcher) {
            val clean = KickChatSendCodec.sanitizeBearerToken(accessToken)
            val req = Request.Builder()
                .url("${apiBaseUrl.trimEnd('/')}/public/v1/users")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $clean")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .get()
                .build()
            val body = executeForBody(req, "Kick user profile")
            parseKickUserResponse(json, body)
                ?: throw IOException("Не удалось определить профиль Kick")
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun fetchFollowedChannels(
        accessToken: String,
        limit: Int = MAX_FOLLOWS_IMPORT,
    ): Result<List<FavoriteChannel>> = runCatching {
        withContext(ioDispatcher) {
            val clean = KickChatSendCodec.sanitizeBearerToken(accessToken)
            require(clean.isNotEmpty()) { "Не указан OAuth-токен Kick" }
            val safeLimit = limit.coerceIn(1, MAX_FOLLOWS_IMPORT)
            val nowMs = System.currentTimeMillis()
            val officialAttempt = runCatching {
                collectFollowedFromEndpoint(
                    baseEndpoint = "${apiBaseUrl.trimEnd('/')}/public/v1/channels/followed",
                    includeLimitParam = true,
                    bearerToken = clean,
                    safeLimit = safeLimit,
                    nowMs = nowMs,
                )
            }.onFailure { if (it is CancellationException) throw it }
            val officialList = officialAttempt.getOrNull()
            if (!officialList.isNullOrEmpty()) {
                officialList
            } else {
                val webAttempt = runCatching {
                    collectFollowedFromEndpoint(
                        baseEndpoint = "${webBaseUrl.trimEnd('/')}/api/v2/channels/followed",
                        includeLimitParam = false,
                        bearerToken = clean,
                        safeLimit = safeLimit,
                        nowMs = nowMs,
                    )
                }.onFailure { if (it is CancellationException) throw it }
                when {
                    webAttempt.isSuccess -> webAttempt.getOrThrow()
                    officialList != null -> officialList
                    else -> throw (officialAttempt.exceptionOrNull() ?: webAttempt.exceptionOrNull()!!)
                }
            }
        }
    }.onFailure { if (it is CancellationException) throw it }

    private suspend fun collectFollowedFromEndpoint(
        baseEndpoint: String,
        includeLimitParam: Boolean,
        bearerToken: String,
        safeLimit: Int,
        nowMs: Long,
    ): List<FavoriteChannel> {
        val collected = ArrayList<FavoriteChannel>()
        val seenCursors = HashSet<String>()
        var cursor: String? = null
        while (collected.size < safeLimit) {
            val pageSize = (safeLimit - collected.size).coerceIn(1, 50)
            val params = buildList {
                if (includeLimitParam) add("limit=$pageSize")
                if (!cursor.isNullOrBlank()) {
                    add("cursor=${URLEncoder.encode(cursor, "UTF-8")}")
                }
            }
            val url = if (params.isEmpty()) baseEndpoint else "$baseEndpoint?${params.joinToString("&")}"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer $bearerToken")
                .header("Referer", "https://kick.com/")
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .get()
                .build()
            val body = executeForBody(req, "Kick followed channels")
            val (items, nextCursor) = parseKickFollowedChannelsPage(json, body, nowMs)
            collected += items
            if (items.isEmpty() || nextCursor.isNullOrBlank() || !seenCursors.add(nextCursor)) {
                break
            }
            cursor = nextCursor
        }
        return collected.distinctBy { it.compositeKey }.take(safeLimit)
    }

    private suspend fun executeForBody(request: Request, label: String): String =
        httpClient.newCall(request).executeAsync().use { res ->
            val body = res.body?.readBoundedUtf8().orEmpty()
            if (!res.isSuccessful) {
                throw IOException("$label HTTP ${res.code}")
            }
            ensureJsonPayload(body, label)
        }

    companion object {
        const val DEFAULT_OAUTH_BASE_URL = "https://id.kick.com"
        const val MAX_FOLLOWS_IMPORT = 150
        val DEFAULT_SCOPES = listOf("user:read", "channel:read", "chat:write")
    }
}

internal fun parseKickTokenResponse(
    json: Json,
    rawJson: String,
    clientId: String,
    nowMs: Long = System.currentTimeMillis(),
): PlatformAuthToken? {
    val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
    val access = (obj["access_token"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val refresh = (obj["refresh_token"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    val expiresIn = (obj["expires_in"] as? JsonPrimitive)?.longOrNull ?: 7_200L
    val rawScope = (obj["scope"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    val scopes = rawScope.split(' ').map { it.trim() }.filter { it.isNotEmpty() }
    return PlatformAuthToken(
        platform = Platform.KICK,
        token = access,
        updatedAtEpochMs = nowMs,
        refreshToken = refresh,
        expiresAtEpochMs = nowMs + expiresIn * 1_000L,
        scopes = scopes,
        clientId = clientId,
    )
}

internal fun parseKickUserResponse(json: Json, rawJson: String): KickAuthUserInfo? {
    val first = (runCatching { json.parseToJsonElement(rawJson).jsonObject }
        .getOrNull()
        ?.get("data") as? JsonArray)
        ?.firstOrNull() as? JsonObject
        ?: return null
    val name = (first["name"] as? JsonPrimitive)?.contentOrNull?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: (first["username"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        ?: return null
    val userId = (first["user_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    return KickAuthUserInfo(userId = userId, username = name)
}

internal fun parseKickFollowedChannelsPage(
    json: Json,
    rawJson: String,
    nowMs: Long = System.currentTimeMillis(),
): Pair<List<FavoriteChannel>, String?> {
    val root: JsonElement = runCatching { json.parseToJsonElement(rawJson) }.getOrNull()
        ?: return emptyList<FavoriteChannel>() to null
    val array = extractKickFollowedArray(root) ?: return emptyList<FavoriteChannel>() to null
    val items = array.mapNotNull { el ->
        (el as? JsonObject)?.let { obj -> mapKickFollowedObject(obj, nowMs) }
    }
    return items to extractKickFollowedNextCursor(root)
}

private fun extractKickFollowedArray(root: JsonElement): JsonArray? = when (root) {
    is JsonArray -> root
    is JsonObject -> {
        (root["channels"] as? JsonArray)
            ?: (root["data"] as? JsonArray)
            ?: ((root["data"] as? JsonObject)?.get("channels") as? JsonArray)
    }
    else -> null
}

private fun extractKickFollowedNextCursor(root: JsonElement): String? {
    val obj = root as? JsonObject ?: return null
    val paginationObj = obj["pagination"] as? JsonObject
    return listOfNotNull(
        obj.strVal("nextCursor"),
        obj.strVal("next_cursor"),
        paginationObj?.strVal("next_cursor"),
    ).firstNotNullOfOrNull { raw -> raw.trim().takeIf { it.isNotEmpty() && it != "null" } }
}

private fun mapKickFollowedObject(obj: JsonObject, nowMs: Long): FavoriteChannel? {
    val nestedChannel = obj["channel"] as? JsonObject
    val userObj = (obj["user"] as? JsonObject) ?: (nestedChannel?.get("user") as? JsonObject)
    val rawSlug = listOfNotNull(
        obj.strVal("channel_slug"),
        obj.strVal("slug"),
        obj.strVal("broadcaster_slug"),
        nestedChannel?.strVal("slug"),
    ).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) } ?: return null
    val slug = rawSlug.lowercase(Locale.ROOT)
    val displayName = listOfNotNull(
        obj.strVal("user_username"),
        obj.strVal("broadcaster_name"),
        userObj?.strVal("username"),
        userObj?.strVal("name"),
        obj.strVal("username"),
        rawSlug,
    ).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) } ?: slug
    val avatar = listOfNotNull(
        obj.strVal("profile_pic"),
        obj.strVal("avatar_url"),
        userObj?.strVal("profile_pic"),
        extractKickThumbnailUrl(obj["profile_pic"]),
    ).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }
    val externalUserId = listOfNotNull(
        obj.strVal("broadcaster_user_id"),
        obj.strVal("user_id"),
        nestedChannel?.strVal("user_id"),
    ).firstNotNullOfOrNull { it.trim().takeIf { id -> id.isNotEmpty() && id != "0" } }

    return FavoriteChannel(
        platform = Platform.KICK,
        channelId = slug,
        slug = slug,
        displayName = displayName,
        avatarUrl = avatar,
        addedAtEpochMs = nowMs,
        externalUserId = externalUserId,
    )
}

private fun JsonObject.strVal(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
