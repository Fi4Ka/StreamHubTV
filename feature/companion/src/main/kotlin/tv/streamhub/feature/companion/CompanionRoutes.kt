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
import io.ktor.server.request.receiveText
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
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

private const val HEADER_COMPANION_PIN = "X-Companion-Pin"
private const val QUERY_PIN = "pin"
private const val BACKUP_FILENAME = "streamhub-backup.json"

private val routeJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private class CompanionRouteContext(
    val favoritesRepository: FavoritesRepository,
    val settingsRepository: SettingsRepository,
    val authTokenRepository: AuthTokenRepository,
    val wsHub: CompanionWsHub,
    val onRemoteCommand: suspend (CompanionRemoteCommand) -> Unit,
    val onEventMessage: (String) -> Unit,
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
) {
    if (!attributes.contains(CompanionPinGuardAttrKey)) {
        attributes.put(CompanionPinGuardAttrKey, Unit)
        install(createPinGuardPlugin(sessionPinProvider))
    }
    if (pluginOrNull(WebSockets) == null) {
        install(WebSockets)
    }
    val ctx = CompanionRouteContext(
        favoritesRepository = favoritesRepository,
        settingsRepository = settingsRepository,
        authTokenRepository = authTokenRepository,
        wsHub = CompanionWsHub(onClientsCountChanged),
        onRemoteCommand = onRemoteCommand,
        onEventMessage = onEventMessage,
    )
    routing {
        get("/") {
            call.respondText(
                text = loadWebAssetHtml(),
                contentType = ContentType.Text.Html.withCharset(Charsets.UTF_8),
                status = HttpStatusCode.OK,
            )
        }
        route("/api") {
            registerApiRoutes(ctx)
        }
        webSocket("/ws") {
            ctx.wsHub.register(this)
            try {
                for (frame in incoming) {
                    // Keep connection open until client disconnects.
                    frame.fin
                }
            } finally {
                ctx.wsHub.unregister(this)
            }
        }
    }
}

private val CompanionPinGuardAttrKey = io.ktor.util.AttributeKey<Unit>("CompanionPinGuardInstalled")

private fun createPinGuardPlugin(
    sessionPinProvider: () -> String,
) = createApplicationPlugin(name = "CompanionPinGuard") {
    onCall { call ->
        val path = call.request.path()
        val requiresPin = path == "/ws" ||
            path.startsWith("/ws/") ||
            path == "/api" ||
            path.startsWith("/api/")
        if (requiresPin) {
            val expected = sessionPinProvider().trim()
            val headerPin = call.request.headers[HEADER_COMPANION_PIN]?.trim()
            val queryPin = call.request.queryParameters[QUERY_PIN]?.trim()
            val provided = headerPin?.takeIf { it.isNotEmpty() } ?: queryPin
            if (expected.isEmpty() || provided != expected) {
                call.respondJson(HttpStatusCode.Unauthorized, ErrorResponse("Unauthorized: invalid PIN"))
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
    respondJson(
        status = HttpStatusCode.OK,
        body = CompanionStateResponse(
            favorites = favorites,
            settings = settings,
            tokens = maskedTokens,
        ),
    )
}

private suspend fun ApplicationCall.handleAddFavorite(ctx: CompanionRouteContext) {
    val req = receiveJsonOrNull<AddFavoriteRequest>()
    if (req == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid JSON body"))
        return
    }
    val fallbackPlatform = req.platform?.takeIf { it.isNotBlank() }
        ?.let(::parsePlatformOrNull)
        ?: if (req.platform.isNullOrBlank()) Platform.VK_VIDEO else null
    val parsed = fallbackPlatform?.let { ChannelUrlParser.parse(req.input, it) }
    if (parsed == null) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid channel URL or nickname"))
        return
    }
    val displayName = req.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: parsed.displayName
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
    val rawBody = receiveText()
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
    val req = receiveJsonOrNull<SaveTokenRequest>()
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
    val req = receiveJsonOrNull<RemoteSearchRequest>()
    val cleanQuery = req?.query?.trim().orEmpty()
    if (cleanQuery.isEmpty()) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Search query must not be blank"))
        return
    }
    ctx.onRemoteCommand(CompanionRemoteCommand.RunSearch(cleanQuery))
    ctx.onEventMessage("Поиск на ТВ: $cleanQuery")
    respondJson(HttpStatusCode.Accepted, AcceptedResponse())
}

private suspend fun ApplicationCall.handleRemoteOpen(ctx: CompanionRouteContext) {
    val req = receiveJsonOrNull<RemoteOpenRequest>()
    val platform = req?.platform?.let(::parsePlatformOrNull)
    val rawSlug = req?.slug?.trim().orEmpty()
    if (platform == null || rawSlug.isEmpty()) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Valid platform and slug required"))
        return
    }
    val parsed = ChannelUrlParser.parse(rawSlug, platform)
    val resolvedPlatform = parsed?.platform ?: platform
    val resolvedSlug = parsed?.slug ?: rawSlug.lowercase(Locale.ROOT)
    val resolvedName = req.displayName?.trim()?.takeIf { it.isNotEmpty() }
        ?: parsed?.displayName
        ?: resolvedSlug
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

private suspend inline fun <reified T> ApplicationCall.receiveJsonOrNull(): T? {
    val text = receiveText()
    return runCatching { routeJson.decodeFromString<T>(text) }.getOrNull()
}

private suspend inline fun <reified T> ApplicationCall.respondJson(
    status: HttpStatusCode,
    body: T,
) {
    respondText(
        text = routeJson.encodeToString(body),
        contentType = ContentType.Application.Json.withCharset(Charsets.UTF_8),
        status = status,
    )
}
