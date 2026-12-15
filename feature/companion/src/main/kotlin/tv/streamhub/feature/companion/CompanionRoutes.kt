package tv.streamhub.feature.companion

import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.application.pluginOrNull
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.close
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.network.NetworkClientFactory

private const val HEADER_COMPANION_PIN = "X-Companion-Pin"
private const val QUERY_PIN = "pin"
private const val QUERY_TOKEN = "token"
private const val BACKUP_FILENAME = "streamhub-backup.json"
private const val DIAGNOSTICS_FILENAME = "streamhub-diagnostics.json"
private const val MAX_CHAT_SEND_CHARS = 500
private const val MAX_DISPLAY_NAME_CHARS = 80
private const val MAX_SEARCH_QUERY_CHARS = 120

internal val routeJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal class CompanionRouteContext(
    val favoritesRepository: FavoritesRepository,
    val settingsRepository: SettingsRepository,
    val authTokenRepository: AuthTokenRepository,
    val wsHub: CompanionWsHub,
    val onRemoteCommand: suspend (CompanionRemoteCommand) -> Unit,
    val onEventMessage: (String) -> Unit,
    val activeChannelProvider: () -> CompanionActiveChannel? = { null },
    val onSendChatMessage: suspend (Channel, String, PlatformAuthToken) -> Result<Unit> = { channel, _, _ ->
        Result.failure(UnsupportedOperationException("Отправка чата не настроена для ${channel.platform.displayName}"))
    },
    val channelEmotesProvider: () -> List<CompanionEmoteOption> = { emptyList() },
    val diagnosticsProvider: () -> String = { "{}" },
    val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    val proxyHttpClient: OkHttpClient = createSafeProxyHttpClient(httpClient),
    val activePlaybackSourceProvider: () -> PlaybackSource? = { null },
    val privateListeningEnabledProvider: () -> Boolean = { false },
    val onTogglePrivateListening: () -> Boolean = { false },
    val privateListeningProxy: PrivateListeningProxyRegistry = PrivateListeningProxyRegistry(),
    val allowedLanIpProvider: () -> String? = { null },
    val serverPort: Int = CompanionServerState.DEFAULT_PORT,
    val pkceBridge: CompanionPkceBridge = CompanionPkceBridge(),
    val pkceSessions: PkceSessionStore = PkceSessionStore(),
    val privateAudioHub: PrivateAudioHub = PrivateAudioHub(),
)

fun Application.configureCompanionRouting(
    favoritesRepository: FavoritesRepository,
    settingsRepository: SettingsRepository,
    authTokenRepository: AuthTokenRepository,
    sessionPinProvider: () -> String,
    loadWebAssetHtml: () -> String,
    onRemoteCommand: suspend (CompanionRemoteCommand) -> Unit = {},
    onClientsCountChanged: (Int) -> Unit = {},
    onEventMessage: (String) -> Unit = {},
    pinGuard: PinGuard = PinGuard(sessionPinProvider = sessionPinProvider),
    allowedLanIpProvider: () -> String? = { null },
    serverPort: Int = CompanionServerState.DEFAULT_PORT,
    activeChannelProvider: () -> CompanionActiveChannel? = { null },
    onSendChatMessage: suspend (Channel, String, PlatformAuthToken) -> Result<Unit> = { channel, _, _ ->
        Result.failure(UnsupportedOperationException("Отправка чата не настроена для ${channel.platform.displayName}"))
    },
    channelEmotesProvider: () -> List<CompanionEmoteOption> = { emptyList() },
    diagnosticsProvider: () -> String = { "{}" },
    httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    activePlaybackSourceProvider: () -> PlaybackSource? = { null },
    privateListeningEnabledProvider: () -> Boolean = { false },
    onTogglePrivateListening: () -> Boolean = { false },
    pkceBridge: CompanionPkceBridge = CompanionPkceBridge(),
    privateAudioHub: PrivateAudioHub? = null,
) {
    if (!attributes.contains(CompanionPinGuardAttrKey)) {
        attributes.put(CompanionPinGuardAttrKey, Unit)
        install(
            createSecurityGuardPlugin(
                pinGuard = pinGuard,
                allowedLanIpProvider = allowedLanIpProvider,
                serverPort = serverPort,
            ),
        )
    }
    if (pluginOrNull(WebSockets) == null) {
        install(WebSockets) {
            pingPeriodMillis = WS_PING_PERIOD_MS
            timeoutMillis = WS_TIMEOUT_MS
            maxFrameSize = WS_MAX_FRAME_BYTES
            masking = false
        }
    }
    val ctx = CompanionRouteContext(
        favoritesRepository = favoritesRepository,
        settingsRepository = settingsRepository,
        authTokenRepository = authTokenRepository,
        wsHub = attributes.getOrNull(CompanionWsHubAttrKey)
            ?: CompanionWsHub(onClientsCountChanged = onClientsCountChanged),
        onRemoteCommand = onRemoteCommand,
        onEventMessage = onEventMessage,
        activeChannelProvider = activeChannelProvider,
        onSendChatMessage = onSendChatMessage,
        channelEmotesProvider = channelEmotesProvider,
        diagnosticsProvider = diagnosticsProvider,
        httpClient = httpClient,
        activePlaybackSourceProvider = activePlaybackSourceProvider,
        privateListeningEnabledProvider = privateListeningEnabledProvider,
        onTogglePrivateListening = onTogglePrivateListening,
        privateListeningProxy = attributes.getOrNull(CompanionPrivateListeningProxyAttrKey)
            ?: PrivateListeningProxyRegistry(),
        allowedLanIpProvider = allowedLanIpProvider,
        serverPort = serverPort,
        pkceBridge = pkceBridge,
        pkceSessions = attributes.getOrNull(CompanionPkceSessionsAttrKey) ?: PkceSessionStore(),
        privateAudioHub = privateAudioHub
            ?: attributes.getOrNull(CompanionPrivateAudioHubAttrKey)
            ?: PrivateAudioHub(),
    )
    routing {
        get("/") {
            call.applyCompanionSecurityHeaders()
            call.respondText(
                text = loadWebAssetHtml(),
                contentType = ContentType.Text.Html.withCharset(Charsets.UTF_8),
                status = HttpStatusCode.OK,
            )
        }
        get("/oauth/callback/{platform}") {
            call.handlePkceBrowserCallback(ctx)
        }
        route("/api") {
            registerApiRoutes(ctx)
        }
        webSocket("/ws") {
            if (!ctx.wsHub.register(this)) {
                close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Too many companion clients"))
                return@webSocket
            }
            try {
                for (frame in incoming) {
                    // Keep connection open until client disconnects.
                    frame.fin
                }
            } finally {
                ctx.wsHub.unregister(this)
            }
        }
        webSocket("/ws/audio") {
            handlePrivateAudioWebSocket(ctx.privateAudioHub)
        }
    }
}

private const val WS_PING_PERIOD_MS = 15_000L
private const val WS_TIMEOUT_MS = 15_000L
private const val WS_MAX_FRAME_BYTES = 65_536L

private val CompanionPinGuardAttrKey = io.ktor.util.AttributeKey<Unit>("CompanionPinGuardInstalled")
internal val CompanionWsHubAttrKey = io.ktor.util.AttributeKey<CompanionWsHub>("CompanionWsHub")
internal val CompanionPrivateListeningProxyAttrKey =
    io.ktor.util.AttributeKey<PrivateListeningProxyRegistry>("CompanionPrivateListeningProxy")
internal val CompanionPrivateAudioHubAttrKey =
    io.ktor.util.AttributeKey<PrivateAudioHub>("CompanionPrivateAudioHub")
internal val CompanionPkceSessionsAttrKey =
    io.ktor.util.AttributeKey<PkceSessionStore>("CompanionPkceSessions")

private fun createSecurityGuardPlugin(
    pinGuard: PinGuard,
    allowedLanIpProvider: () -> String?,
    serverPort: Int,
) = createApplicationPlugin(name = "CompanionPinGuard") {
    onCall { call ->
        val path = call.request.path()
        val isWsPath = path == "/ws" || path.startsWith("/ws/")
        val isApiPath = path == "/api" || path.startsWith("/api/")
        if (isWsPath || isApiPath) {
            if (isApiPath) {
                call.applyCompanionSecurityHeaders()
            }
            val trustedRequest = CompanionRequestSecurity.isTrustedHostAndOrigin(
                call = call,
                isWebSocketPath = isWsPath,
                allowedLanIp = allowedLanIpProvider(),
                serverPort = serverPort,
            )
            if (!trustedRequest) {
                call.respondJson(
                    HttpStatusCode.Forbidden,
                    ErrorResponse("Forbidden: untrusted Host or Origin"),
                )
            } else {
                val allowQueryPin = isWsPath || path.startsWith("/api/private-listening/")
                val headerPin = call.request.headers[HEADER_COMPANION_PIN]?.trim()
                val queryPin = if (allowQueryPin) {
                    call.request.queryParameters[QUERY_PIN]?.trim()?.takeIf { it.isNotEmpty() }
                        ?: call.request.queryParameters[QUERY_TOKEN]?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                val providedPin = headerPin?.takeIf { it.isNotEmpty() } ?: queryPin
                val clientIp = call.request.local.remoteHost
                when (val decision = pinGuard.verify(providedPin, clientIp)) {
                    PinGuard.Decision.Allowed -> Unit
                    PinGuard.Decision.Unauthorized -> {
                        call.respondJson(
                            HttpStatusCode.Unauthorized,
                            ErrorResponse("Unauthorized: invalid PIN"),
                        )
                    }
                    is PinGuard.Decision.RateLimited -> {
                        call.response.header(HttpHeaders.RetryAfter, decision.retryAfterSeconds.toString())
                        call.respondJson(
                            HttpStatusCode.TooManyRequests,
                            ErrorResponse("Too many wrong PIN attempts"),
                        )
                    }
                }
            }
        }
    }
}

private fun Route.registerApiRoutes(ctx: CompanionRouteContext) {
    get("/state") { call.handleGetState(ctx) }
    post("/favorites") { call.handleAddFavorite(ctx) }
    delete("/favorites/{platform}/{channelId}") { call.handleDeleteFavorite(ctx) }
    get("/backup") { call.handleExportBackup(ctx) }
    post("/backup") { call.handleImportBackup(ctx) }
    post("/tokens") { call.handleSaveToken(ctx) }
    delete("/tokens/{platform}") { call.handleClearToken(ctx) }
    post("/remote/search") { call.handleRemoteSearch(ctx) }
    post("/remote/open") { call.handleRemoteOpen(ctx) }
    post("/remote/control") { call.handleRemoteControl(ctx) }
    post("/chat/send") { call.handleSendChat(ctx) }
    get("/diagnostics") { call.handleDiagnosticsExport(ctx) }
    get("/passport") { call.handleExportPassport(ctx) }
    post("/passport") { call.handleImportPassport(ctx) }
    post("/settings/relay") { call.handleSetRelayUrl(ctx) }
    post("/settings/relay/test") { call.handleTestRelayUrl(ctx) }
    post("/settings/twitch-client-id") { call.handleSetTwitchClientId(ctx) }
    post("/settings/oauth-clients") { call.handleSaveOAuthClients(ctx) }
    post("/oauth/{platform}/start") { call.handleStartPkceOAuth(ctx) }
    post("/oauth/{platform}/complete-url") { call.handleCompletePkceFromUrl(ctx) }
    post("/private-listening/toggle") { call.handleTogglePrivateListening(ctx) }
    get("/private-listening/stream.m3u8") { call.handlePrivateListeningManifest(ctx) }
    get("/private-listening/seg") { call.handlePrivateListeningSegment(ctx) }
}

private suspend fun ApplicationCall.handleGetState(ctx: CompanionRouteContext) {
    val favorites = ctx.favoritesRepository.observeFavorites().first()
    val settings = ctx.settingsRepository.observeSettings().first()
    val storedTokens = ctx.authTokenRepository.observeTokens().first()
    val maskedTokens = Platform.entries.associate { platform ->
        val token = storedTokens[platform]
        val isConfigured = token != null && token.token.isNotBlank()
        platform.name to MaskedTokenStatusDto(
            configured = isConfigured,
            username = if (isConfigured) token?.username.orEmpty() else "",
            updatedAtEpochMs = if (isConfigured) token?.updatedAtEpochMs ?: 0L else 0L,
        )
    }
    val activeDto = ctx.activeChannelProvider()?.let { active ->
        CompanionActiveChannelDto(
            platform = active.channel.platform.name,
            slug = active.channel.slug.ifBlank { active.channel.id },
            displayName = active.channel.displayName,
            title = active.title,
        )
    }
    val channelEmotes = if (activeDto != null) {
        ctx.channelEmotesProvider().map { CompanionEmoteDto(code = it.code, imageUrl = it.imageUrl) }
    } else {
        emptyList()
    }
    respondJson(
        status = HttpStatusCode.OK,
        body = CompanionStateResponse(
            favorites = favorites,
            settings = settings,
            tokens = maskedTokens,
            activeChannel = activeDto,
            channelEmotes = channelEmotes,
            privateListeningEnabled = ctx.privateListeningEnabledProvider(),
            builtinOAuth = BuiltinOAuthStatusDto(
                twitch = tv.streamhub.core.network.OAuthBuiltinClients.hasBuiltinClientId(Platform.TWITCH),
                kick = tv.streamhub.core.network.OAuthBuiltinClients.hasBuiltinClientId(Platform.KICK),
                vk = tv.streamhub.core.network.OAuthBuiltinClients.hasBuiltinClientId(Platform.VK_VIDEO),
                relayUrl = tv.streamhub.core.network.OAuthBuiltinClients.DEFAULT_OAUTH_RELAY_URL,
            ),
        ),
    )
}

private suspend fun ApplicationCall.handleSendChat(ctx: CompanionRouteContext) {
    val req = when (val outcome = receiveBoundedJson<SendChatRequest>()) {
        is JsonBodyOutcome.Ok -> outcome.value
        JsonBodyOutcome.InvalidJson -> null
        JsonBodyOutcome.PayloadTooLargeResponded -> return
    }
    val sanitizedText = req?.text
        ?.replace("\r", " ")
        ?.replace("\n", " ")
        ?.replace("\u0000", "")
        ?.trim()
        .orEmpty()
    val active = ctx.activeChannelProvider()

    when {
        req == null || sanitizedText.isEmpty() || sanitizedText.length > MAX_CHAT_SEND_CHARS -> {
            respondJson(
                HttpStatusCode.BadRequest,
                ErrorResponse("Текст сообщения должен содержать от 1 до $MAX_CHAT_SEND_CHARS символов"),
            )
        }
        active == null -> {
            respondJson(
                HttpStatusCode.Conflict,
                ErrorResponse("Откройте стрим на ТВ, чтобы писать в чат"),
            )
        }
        else -> {
            val platform = active.channel.platform
            val token = ctx.authTokenRepository.observeTokens().first()[platform]
            if (token == null || token.token.isBlank()) {
                respondJson(
                    HttpStatusCode.BadRequest,
                    ErrorResponse("Сначала сохраните токен для ${platform.displayName} в разделе «Токены»"),
                )
            } else {
                val sendResult = ctx.onSendChatMessage(active.channel, sanitizedText, token)
                sendResult.fold(
                    onSuccess = {
                        ctx.onEventMessage("Отправлено сообщение в чат")
                        respondJson(HttpStatusCode.OK, SendChatResponse(sent = true))
                    },
                    onFailure = { error ->
                        if (error is CancellationException) throw error
                        respondJson(
                            HttpStatusCode.BadGateway,
                            ErrorResponse(error.message ?: "Не удалось отправить сообщение в чат"),
                        )
                    },
                )
            }
        }
    }
}

private suspend fun ApplicationCall.handleAddFavorite(ctx: CompanionRouteContext) {
    val req = when (val outcome = receiveBoundedJson<AddFavoriteRequest>()) {
        is JsonBodyOutcome.Ok -> outcome.value
        JsonBodyOutcome.InvalidJson -> {
            respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid JSON body"))
            return
        }
        JsonBodyOutcome.PayloadTooLargeResponded -> return
    }
    val fallbackPlatform = req.platform?.takeIf { it.isNotBlank() }
        ?.let(::parsePlatformOrNull)
        ?: if (req.platform.isNullOrBlank()) Platform.VK_VIDEO else null
    val parsed = fallbackPlatform?.let { ChannelUrlParser.parse(req.input, it) }
    if (parsed == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid channel URL or nickname"))
        return
    }
    val displayName = req.displayName?.trim()
        ?.take(MAX_DISPLAY_NAME_CHARS)
        ?.takeIf { it.isNotEmpty() }
        ?: parsed.displayName.take(MAX_DISPLAY_NAME_CHARS)
    val favorite = FavoriteChannel(
        platform = parsed.platform,
        channelId = parsed.slug,
        slug = parsed.slug,
        displayName = displayName,
        addedAtEpochMs = System.currentTimeMillis(),
    )
    ctx.favoritesRepository.addFavorite(favorite)
    ctx.onEventMessage("Добавлен в избранное: $displayName (${parsed.platform.shortBadge})")
    ctx.wsHub.broadcastStateUpdated()
    respondJson(HttpStatusCode.OK, favorite)
}

private suspend fun ApplicationCall.handleDeleteFavorite(ctx: CompanionRouteContext) {
    val platform = parameters["platform"]?.let(::parsePlatformOrNull)
    val channelId = parameters["channelId"]?.trim()?.takeIf { it.isNotEmpty() }
    if (platform == null || channelId == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid platform or channelId"))
        return
    }
    ctx.favoritesRepository.removeFavorite(platform, channelId)
    ctx.onEventMessage("Удалён из избранного: $channelId (${platform.shortBadge})")
    ctx.wsHub.broadcastStateUpdated()
    respond(HttpStatusCode.NoContent)
}

private suspend fun ApplicationCall.handleExportBackup(ctx: CompanionRouteContext) {
    val payload = CompanionBackupCodec.exportJson(
        favoritesRepository = ctx.favoritesRepository,
        settingsRepository = ctx.settingsRepository,
    )
    response.header(
        HttpHeaders.ContentDisposition,
        ContentDisposition.Attachment
            .withParameter(ContentDisposition.Parameters.FileName, BACKUP_FILENAME)
            .toString(),
    )
    respondText(
        text = payload,
        contentType = ContentType.Application.Json.withCharset(Charsets.UTF_8),
        status = HttpStatusCode.OK,
    )
}

private suspend fun ApplicationCall.handleImportBackup(ctx: CompanionRouteContext) {
    val rawBody = when (val bodyResult = receiveBoundedUtf8Text()) {
        is BoundedBodyResult.Ok -> bodyResult.text
        BoundedBodyResult.PayloadTooLarge -> {
            respondJson(HttpStatusCode.PayloadTooLarge, ErrorResponse("Payload too large (max 512 KB)"))
            return
        }
    }
    val unwrappedJson = unwrapBackupJson(rawBody)
    val importedResult = runCatching {
        CompanionBackupCodec.importJson(
            rawJson = unwrappedJson,
            favoritesRepository = ctx.favoritesRepository,
            settingsRepository = ctx.settingsRepository,
        )
    }
    val backup = importedResult.getOrElse { error ->
        if (error is CancellationException) throw error
        respondJson(HttpStatusCode.BadRequest, ErrorResponse(error.message ?: "Invalid backup JSON"))
        return
    }
    ctx.onEventMessage("Импортирован бэкап (${backup.favorites.size} каналов)")
    ctx.wsHub.broadcastStateUpdated()
    respondJson(HttpStatusCode.OK, ImportBackupResponse(importedFavorites = backup.favorites.size))
}

private suspend fun ApplicationCall.handleSaveToken(ctx: CompanionRouteContext) {
    val req = when (val outcome = receiveBoundedJson<SaveTokenRequest>()) {
        is JsonBodyOutcome.Ok -> outcome.value
        JsonBodyOutcome.InvalidJson -> null
        JsonBodyOutcome.PayloadTooLargeResponded -> return
    }
    val platform = req?.platform?.let(::parsePlatformOrNull)
    val cleanToken = req?.token?.trim().orEmpty()
    if (platform == null || cleanToken.isEmpty()) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Valid platform and non-blank token required"))
        return
    }
    val cleanUsername = req.username?.trim().orEmpty()
    val now = System.currentTimeMillis()
    ctx.authTokenRepository.saveToken(
        PlatformAuthToken(
            platform = platform,
            token = cleanToken,
            username = cleanUsername,
            updatedAtEpochMs = now,
        ),
    )
    ctx.onEventMessage("Сохранён токен: ${platform.displayName}")
    ctx.wsHub.broadcastStateUpdated()
    respondJson(
        status = HttpStatusCode.OK,
        body = SavedTokenStatusResponse(
            platform = platform.name,
            configured = true,
            username = cleanUsername,
            updatedAtEpochMs = now,
        ),
    )
}

private suspend fun ApplicationCall.handleClearToken(ctx: CompanionRouteContext) {
    val platform = parameters["platform"]?.let(::parsePlatformOrNull)
    if (platform == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid platform"))
        return
    }
    ctx.authTokenRepository.clearToken(platform)
    ctx.onEventMessage("Очищен токен: ${platform.displayName}")
    ctx.wsHub.broadcastStateUpdated()
    respond(HttpStatusCode.NoContent)
}

private suspend fun ApplicationCall.handleRemoteSearch(ctx: CompanionRouteContext) {
    val req = when (val outcome = receiveBoundedJson<RemoteSearchRequest>()) {
        is JsonBodyOutcome.Ok -> outcome.value
        JsonBodyOutcome.InvalidJson -> null
        JsonBodyOutcome.PayloadTooLargeResponded -> return
    }
    val cleanQuery = req?.query?.trim()?.take(MAX_SEARCH_QUERY_CHARS).orEmpty()
    if (cleanQuery.isEmpty()) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Search query must not be blank"))
        return
    }
    ctx.onRemoteCommand(CompanionRemoteCommand.RunSearch(cleanQuery))
    ctx.onEventMessage("Поиск на ТВ: $cleanQuery")
    respondJson(HttpStatusCode.Accepted, AcceptedResponse())
}

private suspend fun ApplicationCall.handleRemoteOpen(ctx: CompanionRouteContext) {
    val req = when (val outcome = receiveBoundedJson<RemoteOpenRequest>()) {
        is JsonBodyOutcome.Ok -> outcome.value
        JsonBodyOutcome.InvalidJson -> null
        JsonBodyOutcome.PayloadTooLargeResponded -> return
    }
    val platform = req?.platform?.let(::parsePlatformOrNull)
    val rawSlug = req?.slug?.trim().orEmpty()
    if (platform == null || rawSlug.isEmpty()) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Valid platform and slug required"))
        return
    }
    val parsed = ChannelUrlParser.parse(rawSlug, platform)
    val resolvedPlatform = parsed?.platform ?: platform
    val resolvedSlug = parsed?.slug ?: rawSlug.lowercase(Locale.ROOT)
    val resolvedName = (
        req.displayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: parsed?.displayName
            ?: resolvedSlug
        ).take(MAX_DISPLAY_NAME_CHARS)
    ctx.onRemoteCommand(
        CompanionRemoteCommand.OpenChannel(
            platform = resolvedPlatform,
            slug = resolvedSlug,
            displayName = resolvedName,
        ),
    )
    ctx.onEventMessage("Открыт на ТВ: $resolvedName (${resolvedPlatform.shortBadge})")
    respondJson(HttpStatusCode.Accepted, AcceptedResponse())
}

private suspend fun ApplicationCall.handleRemoteControl(ctx: CompanionRouteContext) {
    val req = when (val outcome = receiveBoundedJson<RemoteControlRequest>()) {
        is JsonBodyOutcome.Ok -> outcome.value
        JsonBodyOutcome.InvalidJson -> null
        JsonBodyOutcome.PayloadTooLargeResponded -> return
    }
    val action = req?.action?.trim()?.uppercase(Locale.ROOT)?.let { raw ->
        CompanionPlayerAction.entries.firstOrNull { it.name == raw }
    }
    if (action == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Unknown remote control action"))
        return
    }
    ctx.onRemoteCommand(CompanionRemoteCommand.PlayerControl(action))
    ctx.onEventMessage("Пульт с телефона: ${action.name}")
    respondJson(HttpStatusCode.Accepted, AcceptedResponse())
}

private suspend fun ApplicationCall.handleDiagnosticsExport(ctx: CompanionRouteContext) {
    val payload = ctx.diagnosticsProvider()
    response.header(
        HttpHeaders.ContentDisposition,
        ContentDisposition.Attachment
            .withParameter(ContentDisposition.Parameters.FileName, DIAGNOSTICS_FILENAME)
            .toString(),
    )
    respondText(
        text = payload,
        contentType = ContentType.Application.Json.withCharset(Charsets.UTF_8),
        status = HttpStatusCode.OK,
    )
}

private fun parsePlatformOrNull(raw: String): Platform? {
    val normalized = raw.trim().uppercase(Locale.ROOT)
    return Platform.entries.firstOrNull { it.name == normalized }
}

private fun unwrapBackupJson(rawBody: String): String {
    val obj = runCatching { routeJson.decodeFromString<JsonObject>(rawBody) }.getOrNull()
    val wrapped = obj?.get("json")?.let { element ->
        runCatching { element.jsonPrimitive.content }.getOrNull()
    }
    return if (wrapped != null && "favorites" !in obj && "settings" !in obj) {
        wrapped
    } else {
        rawBody
    }
}

internal sealed interface JsonBodyOutcome<out T> {
    data class Ok<T>(val value: T) : JsonBodyOutcome<T>
    data object InvalidJson : JsonBodyOutcome<Nothing>
    data object PayloadTooLargeResponded : JsonBodyOutcome<Nothing>
}

internal suspend inline fun <reified T> ApplicationCall.receiveBoundedJson(): JsonBodyOutcome<T> =
    when (val bodyResult = receiveBoundedUtf8Text()) {
        BoundedBodyResult.PayloadTooLarge -> {
            respondJson(HttpStatusCode.PayloadTooLarge, ErrorResponse("Payload too large (max 512 KB)"))
            JsonBodyOutcome.PayloadTooLargeResponded
        }
        is BoundedBodyResult.Ok -> {
            val decoded = runCatching { routeJson.decodeFromString<T>(bodyResult.text) }.getOrNull()
            if (decoded != null) JsonBodyOutcome.Ok(decoded) else JsonBodyOutcome.InvalidJson
        }
    }

internal suspend inline fun <reified T> ApplicationCall.respondJson(
    status: HttpStatusCode,
    body: T,
) {
    respondText(
        text = routeJson.encodeToString(body),
        contentType = ContentType.Application.Json.withCharset(Charsets.UTF_8),
        status = status,
    )
}
