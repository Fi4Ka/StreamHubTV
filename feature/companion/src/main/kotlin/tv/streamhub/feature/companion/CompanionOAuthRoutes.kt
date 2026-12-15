package tv.streamhub.feature.companion

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.network.OAuthBuiltinClients
import tv.streamhub.core.network.OAuthPkceHelper

data class CompanionPkceCompletionResult(
    val username: String,
    val importedCount: Int = 0,
)

data class CompanionPkceBridge(
    val buildAuthorizeUrl: (
        platform: Platform,
        clientId: String,
        redirectUri: String,
        state: String,
        codeChallenge: String,
    ) -> String? = { _, _, _, _, _ -> null },
    val completeAuthorization: suspend (
        platform: Platform,
        clientId: String,
        code: String,
        deviceId: String,
        redirectUri: String,
        codeVerifier: String,
        state: String,
    ) -> Result<CompanionPkceCompletionResult> = { platform, _, _, _, _, _, _ ->
        Result.failure(UnsupportedOperationException("OAuth PKCE не настроен для ${platform.displayName}"))
    },
)

internal data class PendingPkceSession(
    val platform: Platform,
    val clientId: String,
    val redirectUri: String,
    val codeVerifier: String,
    val state: String,
    val expiresAtMs: Long,
)

/**
 * Thread-safe single-use CSRF state & PKCE verifier store with 10-minute expiration.
 */
internal class PkceSessionStore(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val sessions = LinkedHashMap<String, PendingPkceSession>()

    fun put(session: PendingPkceSession) {
        synchronized(lock) {
            pruneExpiredLocked(clockMs())
            if (sessions.size >= MAX_PENDING_SESSIONS) {
                val oldest = sessions.keys.firstOrNull()
                if (oldest != null) sessions.remove(oldest)
            }
            sessions[session.state] = session
        }
    }

    fun consume(platform: Platform, state: String?): PendingPkceSession? {
        val clean = state?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        synchronized(lock) {
            val now = clockMs()
            pruneExpiredLocked(now)
            val found = sessions[clean] ?: return null
            if (found.platform != platform || found.expiresAtMs < now) return null
            sessions.remove(clean)
            return found
        }
    }

    fun nowMs(): Long = clockMs()

    fun hasActiveSessions(): Boolean = synchronized(lock) {
        pruneExpiredLocked(clockMs())
        sessions.isNotEmpty()
    }

    fun clear() {
        synchronized(lock) { sessions.clear() }
    }

    private fun pruneExpiredLocked(now: Long) {
        val expired = sessions.entries.filter { it.value.expiresAtMs < now }.map { it.key }
        expired.forEach { sessions.remove(it) }
    }

    companion object {
        const val SESSION_TTL_MS = 10 * 60_000L
        private const val MAX_PENDING_SESSIONS = 16
    }
}

@Serializable
internal data class SaveOAuthClientsRequest(
    val twitchClientId: String? = null,
    val kickClientId: String? = null,
    val vkClientId: String? = null,
)

@Serializable
internal data class SaveOAuthClientsResponse(
    val twitchConfigured: Boolean,
    val kickConfigured: Boolean,
    val vkConfigured: Boolean,
)

@Serializable
internal data class StartPkceOAuthRequest(
    val redirectUri: String? = null,
    val useRelay: Boolean = false,
)

@Serializable
internal data class StartPkceOAuthResponse(
    val platform: String,
    val authorizeUrl: String,
    val redirectUri: String,
    val state: String,
)

@Serializable
internal data class CompletePkceUrlRequest(
    val callbackUrl: String = "",
)

@Serializable
internal data class CompletePkceResponse(
    val platform: String,
    val username: String,
    val importedCount: Int,
)

private val SAFE_CLIENT_ID_REGEX = Regex("^[a-zA-Z0-9_.-]{4,80}$")

internal suspend fun ApplicationCall.handleSaveOAuthClients(ctx: CompanionRouteContext) {
    val body = when (val parsed = receiveBoundedJson<SaveOAuthClientsRequest>()) {
        JsonBodyOutcome.PayloadTooLargeResponded -> return
        JsonBodyOutcome.InvalidJson -> {
            respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid OAuth clients JSON"))
            return
        }
        is JsonBodyOutcome.Ok -> parsed.value
    }
    val values = listOfNotNull(body.twitchClientId, body.kickClientId, body.vkClientId).map { it.trim() }
    if (values.any { it.isNotEmpty() && !SAFE_CLIENT_ID_REGEX.matches(it) }) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Некорректный формат Client-ID"))
        return
    }
    var updatedTwitch = false
    var updatedKick = false
    var updatedVk = false
    ctx.settingsRepository.updateSettings { current ->
        val next = current.copy(
            twitchOAuthClientId = body.twitchClientId?.trim() ?: current.twitchOAuthClientId,
            kickOAuthClientId = body.kickClientId?.trim() ?: current.kickOAuthClientId,
            vkIdOAuthClientId = body.vkClientId?.trim() ?: current.vkIdOAuthClientId,
        )
        updatedTwitch = next.twitchOAuthClientId.isNotEmpty()
        updatedKick = next.kickOAuthClientId.isNotEmpty()
        updatedVk = next.vkIdOAuthClientId.isNotEmpty()
        next
    }
    ctx.onEventMessage("Обновлены OAuth Client-ID приложений")
    ctx.wsHub.broadcastStateUpdated()
    respondJson(
        HttpStatusCode.OK,
        SaveOAuthClientsResponse(
            twitchConfigured = updatedTwitch,
            kickConfigured = updatedKick,
            vkConfigured = updatedVk,
        ),
    )
}

internal suspend fun ApplicationCall.handleStartPkceOAuth(ctx: CompanionRouteContext) {
    val platform = parsePkcePlatform(parameters["platform"])
    if (platform == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Поддерживаются только KICK и VK_VIDEO"))
        return
    }
    val req = when (val parsed = receiveBoundedJson<StartPkceOAuthRequest>()) {
        JsonBodyOutcome.PayloadTooLargeResponded -> return
        JsonBodyOutcome.InvalidJson -> StartPkceOAuthRequest()
        is JsonBodyOutcome.Ok -> parsed.value
    }
    val settings = ctx.settingsRepository.observeSettings().first()
    val customClientId = when (platform) {
        Platform.KICK -> settings.kickOAuthClientId.trim()
        Platform.VK_VIDEO -> settings.vkIdOAuthClientId.trim()
        Platform.TWITCH -> ""
    }
    val clientId = OAuthBuiltinClients.resolveEffectiveClientId(platform, customClientId)
    if (clientId.isEmpty()) {
        val hint = if (platform == Platform.KICK) {
            "Укажите Kick Client-ID (kick.com/settings/developer) ниже и нажмите «Сохранить»"
        } else {
            "Укажите VK ID Client-ID (id.vk.com/about/business) ниже и нажмите «Сохранить»"
        }
        respondJson(HttpStatusCode.BadRequest, ErrorResponse(hint))
        return
    }
    val useBuiltin = OAuthBuiltinClients.isUsingBuiltinClientId(platform, customClientId)
    val pkce = OAuthPkceHelper.generatePair()
    val (redirectUri, effectiveState) = resolvePkceRedirectAndState(
        platform = platform,
        baseState = pkce.state,
        lanIp = ctx.allowedLanIpProvider(),
        serverPort = ctx.serverPort,
        explicitRedirectUri = req.redirectUri,
        preferRelay = useBuiltin || req.useRelay,
    )
    val authorizeUrl = ctx.pkceBridge.buildAuthorizeUrl(
        platform,
        clientId,
        redirectUri,
        effectiveState,
        pkce.codeChallenge,
    )
    if (authorizeUrl.isNullOrBlank()) {
        respondJson(HttpStatusCode.ServiceUnavailable, ErrorResponse("OAuth PKCE недоступен"))
        return
    }
    ctx.pkceSessions.put(
        PendingPkceSession(
            platform = platform,
            clientId = clientId,
            redirectUri = redirectUri,
            codeVerifier = pkce.codeVerifier,
            state = effectiveState,
            expiresAtMs = ctx.pkceSessions.nowMs() + PkceSessionStore.SESSION_TTL_MS,
        ),
    )
    respondJson(
        HttpStatusCode.OK,
        StartPkceOAuthResponse(
            platform = platform.name,
            authorizeUrl = authorizeUrl,
            redirectUri = redirectUri,
            state = effectiveState,
        ),
    )
}

internal suspend fun ApplicationCall.handlePkceBrowserCallback(ctx: CompanionRouteContext) {
    applyCompanionSecurityHeaders()
    val trustedHost = CompanionRequestSecurity.isTrustedHostAndOrigin(
        call = this,
        isWebSocketPath = false,
        allowedLanIp = ctx.allowedLanIpProvider(),
        serverPort = ctx.serverPort,
    )
    if (!trustedHost) {
        respondOAuthHtmlResult(
            success = false,
            title = "Недоверенный хост",
            detail = "Запрос отклонён защитой локального сервера (untrusted Host).",
        )
        return
    }
    val platform = parsePkcePlatform(parameters["platform"])
    val code = request.queryParameters["code"]?.trim().orEmpty()
    val state = request.queryParameters["state"]?.trim().orEmpty()
    val deviceId = request.queryParameters["device_id"]?.trim().orEmpty()
    val error = request.queryParameters["error"]?.trim().orEmpty()
    if (platform == null || error.isNotEmpty() || code.isEmpty()) {
        respondOAuthHtmlResult(
            success = false,
            title = "Авторизация отменена",
            detail = error.ifEmpty { "Отсутствует код авторизации OAuth." },
        )
        return
    }
    val outcome = completePkceWithState(ctx, platform, code, deviceId, state)
    outcome.fold(
        onSuccess = { res ->
            val extra = if (res.importedCount > 0) " Импортировано подписок: ${res.importedCount}." else ""
            respondOAuthHtmlResult(
                success = true,
                title = "Вход в ${platform.displayName} выполнен!",
                detail = "Аккаунт ${res.username} сохранён на телевизоре (AES-256-GCM).$extra Можно закрыть вкладку.",
            )
        },
        onFailure = { err ->
            respondOAuthHtmlResult(
                success = false,
                title = "Ошибка входа в ${platform.displayName}",
                detail = err.message ?: "Не удалось завершить авторизацию.",
            )
        },
    )
}

internal suspend fun ApplicationCall.handleCompletePkceFromUrl(ctx: CompanionRouteContext) {
    val platform = parsePkcePlatform(parameters["platform"])
    if (platform == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Некорректная платформа"))
        return
    }
    val req = when (val parsed = receiveBoundedJson<CompletePkceUrlRequest>()) {
        JsonBodyOutcome.PayloadTooLargeResponded -> return
        JsonBodyOutcome.InvalidJson -> {
            respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid JSON"))
            return
        }
        is JsonBodyOutcome.Ok -> parsed.value
    }
    val params = parseQueryParamsFromUrl(req.callbackUrl)
    val code = params["code"].orEmpty()
    val state = params["state"].orEmpty()
    val deviceId = params["device_id"].orEmpty()
    if (code.isEmpty() || state.isEmpty()) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("В ссылке не найдены параметры code и state"))
        return
    }
    completePkceWithState(ctx, platform, code, deviceId, state).fold(
        onSuccess = { res ->
            respondJson(
                HttpStatusCode.OK,
                CompletePkceResponse(
                    platform = platform.name,
                    username = res.username,
                    importedCount = res.importedCount,
                ),
            )
        },
        onFailure = { err ->
            respondJson(HttpStatusCode.BadRequest, ErrorResponse(err.message ?: "Ошибка обмена кода OAuth"))
        },
    )
}

private suspend fun completePkceWithState(
    ctx: CompanionRouteContext,
    platform: Platform,
    code: String,
    deviceId: String,
    state: String,
): Result<CompanionPkceCompletionResult> {
    val session = ctx.pkceSessions.consume(platform, state)
        ?: return Result.failure(IllegalArgumentException("Сессия входа устарела или неверный CSRF state"))
    return ctx.pkceBridge.completeAuthorization(
        platform,
        session.clientId,
        code,
        deviceId,
        session.redirectUri,
        session.codeVerifier,
        session.state,
    ).onSuccess { res ->
        ctx.onEventMessage("Вход выполнен: ${platform.displayName} (${res.username})")
        ctx.wsHub.broadcastStateUpdated()
    }
}

private suspend fun ApplicationCall.respondOAuthHtmlResult(
    success: Boolean,
    title: String,
    detail: String,
) {
    val safeTitle = escapeHtmlText(title)
    val safeDetail = escapeHtmlText(detail)
    val accent = if (success) "#2ea043" else "#e53935"
    val html = """
        <!doctype html><html lang="ru"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <title>StreamHub TV OAuth</title>
        <style>body{background:#0b0f17;color:#e6edf3;font-family:system-ui,sans-serif;display:flex;
        align-items:center;justify-content:center;min-height:100vh;margin:0;padding:20px;}
        .box{max-width:440px;background:#161b22;border:1px solid $accent;border-radius:14px;padding:24px;}
        h1{margin:0 0 10px;font-size:20px;color:$accent;}p{margin:0 0 16px;line-height:1.45;}
        a{color:#4c9aff;text-decoration:none;font-weight:600;}</style></head>
        <body><div class="box"><h1>$safeTitle</h1><p>$safeDetail</p>
        <a href="/">← Вернуться в QR-Компаньон</a></div></body></html>
    """.trimIndent()
    respondText(
        text = html,
        contentType = ContentType.Text.Html.withCharset(Charsets.UTF_8),
        status = if (success) HttpStatusCode.OK else HttpStatusCode.BadRequest,
    )
}

internal fun parseQueryParamsFromUrl(rawUrl: String): Map<String, String> {
    val query = runCatching { URI(rawUrl.trim()).rawQuery }.getOrNull()
        ?: rawUrl.substringAfter('?', "").substringBefore('#')
    if (query.isBlank()) return emptyMap()
    return query.split('&').mapNotNull { pair ->
        val idx = pair.indexOf('=')
        if (idx <= 0) return@mapNotNull null
        val key = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrNull()
            ?: return@mapNotNull null
        val value = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrNull().orEmpty()
        key to value
    }.toMap()
}

data class DirectPkceQrSession(
    val platform: Platform,
    val authorizeUrl: String,
    val redirectUri: String,
    val qrMatrix: QrCodeMatrix,
    val expiresAtEpochMs: Long,
)

/**
 * Starts a direct on-TV QR OAuth 2.1 PKCE login for Kick or VK ID.
 * Ensures the local Companion HTTP server is listening for `/oauth/callback/{platform}`
 * and encodes the TV's LAN IP into CSRF `state` when using the GitHub Pages relay.
 */
suspend fun CompanionServerController.startDirectPkceQrLogin(
    platform: Platform,
    customClientId: String = "",
): Result<DirectPkceQrSession> = runCatching {
    require(platform == Platform.KICK || platform == Platform.VK_VIDEO) {
        "Прямой PKCE QR поддерживается только для Kick и VK"
    }
    val effectiveClientId = OAuthBuiltinClients.resolveEffectiveClientId(platform, customClientId)
    check(effectiveClientId.isNotEmpty()) {
        "Client-ID для ${platform.displayName} ещё не настроен — укажите в QR-Компаньоне"
    }
    if (!state.value.isRunning) {
        start()
    }
    val lanIp = activeLanIp.get()
    check(state.value.isRunning && !lanIp.isNullOrBlank()) {
        state.value.errorMessage ?: "Нет активного подключения к Wi-Fi или локальной сети"
    }
    val useBuiltin = OAuthBuiltinClients.isUsingBuiltinClientId(platform, customClientId)
    val pkce = OAuthPkceHelper.generatePair()
    val (redirectUri, effectiveState) = resolvePkceRedirectAndState(
        platform = platform,
        baseState = pkce.state,
        lanIp = lanIp,
        serverPort = serverPort,
        preferRelay = useBuiltin,
    )
    val authorizeUrl = pkceBridgeRef.get().buildAuthorizeUrl(
        platform,
        effectiveClientId,
        redirectUri,
        effectiveState,
        pkce.codeChallenge,
    )
    check(!authorizeUrl.isNullOrBlank()) { "OAuth PKCE недоступен для ${platform.displayName}" }
    val expiresAt = pkceSessions.nowMs() + PkceSessionStore.SESSION_TTL_MS
    pkceSessions.put(
        PendingPkceSession(
            platform = platform,
            clientId = effectiveClientId,
            redirectUri = redirectUri,
            codeVerifier = pkce.codeVerifier,
            state = effectiveState,
            expiresAtMs = expiresAt,
        ),
    )
    scheduleIdleAutoStop()
    DirectPkceQrSession(
        platform = platform,
        authorizeUrl = authorizeUrl,
        redirectUri = redirectUri,
        qrMatrix = QrMatrixGenerator.generate(authorizeUrl),
        expiresAtEpochMs = expiresAt,
    )
}

internal fun resolvePkceRedirectAndState(
    platform: Platform,
    baseState: String,
    lanIp: String?,
    serverPort: Int,
    explicitRedirectUri: String? = null,
    preferRelay: Boolean = false,
): Pair<String, String> {
    val cleanExplicit = explicitRedirectUri?.trim()?.takeIf {
        it.startsWith("http://") || it.startsWith("https://")
    }
    if (cleanExplicit != null) {
        val relayState = if (cleanExplicit.startsWith(OAuthBuiltinClients.DEFAULT_OAUTH_RELAY_URL)) {
            OAuthBuiltinClients.encodeLanRelayState(baseState, platform, lanIp, serverPort) ?: baseState
        } else {
            baseState
        }
        return cleanExplicit to relayState
    }
    val effectiveHost = lanIp?.trim()?.takeIf { it.isNotEmpty() } ?: "127.0.0.1"
    if (preferRelay) {
        val relayState = OAuthBuiltinClients.encodeLanRelayState(baseState, platform, effectiveHost, serverPort)
        if (relayState != null) {
            return OAuthBuiltinClients.DEFAULT_OAUTH_RELAY_URL to relayState
        }
    }
    val localRedirect = "http://$effectiveHost:$serverPort/oauth/callback/${platform.name.lowercase(Locale.ROOT)}"
    return localRedirect to baseState
}

private fun parsePkcePlatform(raw: String?): Platform? = when (raw?.trim()?.uppercase(Locale.ROOT)) {
    "KICK" -> Platform.KICK
    "VK", "VK_VIDEO" -> Platform.VK_VIDEO
    else -> null
}

private fun escapeHtmlText(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
