package tv.streamhub.provider.kick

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
