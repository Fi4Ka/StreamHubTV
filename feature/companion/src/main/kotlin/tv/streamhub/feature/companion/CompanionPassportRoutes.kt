package tv.streamhub.feature.companion

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.HlsRelayScope
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.network.AppVersionConstants
import tv.streamhub.core.network.CustomHlsRelayResolver
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

@Serializable
internal data class RelayUrlRequest(
    val relayUrl: String = "",
    val scope: String? = null,
    val enabled: Boolean? = null,
)

@Serializable
internal data class RelayUrlResponse(
    val relayUrl: String,
    val enabled: Boolean,
    val scope: String = HlsRelayScope.TWITCH_ONLY.name,
)

@Serializable
internal data class RelayTestRequest(
    val relayUrl: String = "",
    val testChannel: String? = null,
)

@Serializable
internal data class RelayTestResponse(
    val ok: Boolean,
    val statusCode: Int,
    val latencyMs: Long,
    val message: String,
)

@Serializable
internal data class TwitchClientIdRequest(
    val clientId: String = "",
)

@Serializable
internal data class TwitchClientIdResponse(
    val configured: Boolean,
)

private val VALID_TWITCH_CLIENT_ID = Regex("^[a-zA-Z0-9]{15,40}$")
private val RELAY_IPV4_REGEX = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")
private const val RELAY_TEST_CONNECT_TIMEOUT_MS = 3_500L
private const val RELAY_TEST_READ_TIMEOUT_MS = 5_000L
private const val RELAY_TEST_MAX_BYTES = 128 * 1024

internal suspend fun ApplicationCall.handleSetTwitchClientId(ctx: CompanionRouteContext) {
    val body = when (val parsed = receiveBoundedJson<TwitchClientIdRequest>()) {
        JsonBodyOutcome.PayloadTooLargeResponded -> return
        JsonBodyOutcome.InvalidJson -> {
            respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid JSON"))
            return
        }
        is JsonBodyOutcome.Ok -> parsed.value
    }
    val raw = body.clientId.trim()
    if (raw.isNotEmpty() && !VALID_TWITCH_CLIENT_ID.matches(raw)) {
        respondJson(HttpStatusCode.BadRequest, ErrorResponse("Некорректный формат Twitch Client-ID"))
        return
    }
    ctx.settingsRepository.updateSettings { current ->
        current.copy(twitchOAuthClientId = raw)
    }
    ctx.onEventMessage(if (raw.isEmpty()) "Twitch Client-ID сброшен" else "Сохранён Twitch Public Client-ID")
    ctx.wsHub.broadcastStateUpdated()
    respondJson(HttpStatusCode.OK, TwitchClientIdResponse(configured = raw.isNotEmpty()))
}

internal suspend fun ApplicationCall.handleSetRelayUrl(ctx: CompanionRouteContext) {
    val body = when (val parsed = receiveBoundedJson<RelayUrlRequest>()) {
        JsonBodyOutcome.PayloadTooLargeResponded -> return
        JsonBodyOutcome.InvalidJson -> {
            respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid relay JSON"))
            return
        }
        is JsonBodyOutcome.Ok -> parsed.value
    }
    val validated = validateRelayUrlInputOrNull(body.relayUrl)
    val scopeResult = parseOptionalRelayScope(body.scope)
    if (validated == null || !scopeResult.second) {
        val errMsg = if (validated == null) {
            "Укажите https:// URL (или локальный LAN http://192.168.x.x) без учётных данных"
        } else {
            "Некорректный scope HLS Relay"
        }
        respondJson(HttpStatusCode.BadRequest, ErrorResponse(errMsg))
        return
    }
    val updated = applyRelaySettingsUpdate(ctx, validated, scopeResult.first, body.enabled)
    val effectiveEnabled = validated.isNotEmpty() && updated.customHlsRelayEnabled
    ctx.onEventMessage(
        if (!effectiveEnabled) "Пользовательский HLS Relay отключён" else "Обновлён пользовательский HLS Relay",
    )
    ctx.wsHub.broadcastStateUpdated()
    respondJson(
        HttpStatusCode.OK,
        RelayUrlResponse(
            relayUrl = validated,
            enabled = effectiveEnabled,
            scope = updated.customHlsRelayScope.name,
        ),
    )
}

private fun validateRelayUrlInputOrNull(rawUrl: String): String? {
    val raw = rawUrl.trim()
    return if (raw.isEmpty()) "" else CustomHlsRelayResolver.validateTemplateOrNull(raw)
}

private fun parseOptionalRelayScope(rawScope: String?): Pair<HlsRelayScope?, Boolean> {
    val trimmed = rawScope?.trim().orEmpty()
    if (trimmed.isEmpty()) return null to true
    val matched = HlsRelayScope.entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
    return matched to (matched != null)
}

private suspend fun applyRelaySettingsUpdate(
    ctx: CompanionRouteContext,
    validatedUrl: String,
    parsedScope: HlsRelayScope?,
    requestedEnabled: Boolean?,
): AppSettings {
    var updated = AppSettings()
    ctx.settingsRepository.updateSettings { current ->
        val nextScope = parsedScope ?: current.customHlsRelayScope
        val nextEnabled = requestedEnabled ?: if (validatedUrl.isNotEmpty()) current.customHlsRelayEnabled else false
        current.copy(
            customHlsRelayUrl = validatedUrl,
            customHlsRelayScope = nextScope,
            customHlsRelayEnabled = nextEnabled,
        ).also { updated = it }
    }
    return updated
}

internal suspend fun ApplicationCall.handleTestRelayUrl(ctx: CompanionRouteContext) {
    val body = when (val parsed = receiveBoundedJson<RelayTestRequest>()) {
        JsonBodyOutcome.PayloadTooLargeResponded -> return
        JsonBodyOutcome.InvalidJson -> {
            respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid relay test JSON"))
            return
        }
        is JsonBodyOutcome.Ok -> parsed.value
    }
    val candidateTemplate = body.relayUrl.trim().ifEmpty {
        ctx.settingsRepository.observeSettings().first().customHlsRelayUrl.trim()
    }
    val validatedTemplate = CustomHlsRelayResolver.validateTemplateOrNull(candidateTemplate)
    val activeTwitchSlug = ctx.activeChannelProvider()
        ?.channel
        ?.takeIf { it.platform == Platform.TWITCH }
        ?.slug
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    val testSlug = body.testChannel?.trim()?.takeIf { it.isNotEmpty() } ?: activeTwitchSlug ?: "twitch"
    val probeSource = validatedTemplate?.let { template ->
        CustomHlsRelayResolver.buildRelayPlaybackSource(
            rawTemplate = template,
            platform = Platform.TWITCH,
            channelSlug = testSlug,
            scope = HlsRelayScope.TWITCH_ONLY,
            enabled = true,
        )
    }
    val forbiddenTarget = probeSource == null ||
        isForbiddenRelayProbeTarget(probeSource.url, ctx.allowedLanIpProvider(), ctx.serverPort)
    if (forbiddenTarget) {
        respondJson(
            HttpStatusCode.BadRequest,
            RelayTestResponse(
                ok = false,
                statusCode = 0,
                latencyMs = 0L,
                message = "Укажите корректный https:// URL (или локальный LAN http://192.168.x.x) без loopback",
            ),
        )
        return
    }
    val probeOutcome = executeSsrfSafeRelayProbe(ctx.httpClient, requireNotNull(probeSource).url)
    respondJson(HttpStatusCode.OK, probeOutcome)
}

private suspend fun executeSsrfSafeRelayProbe(
    baseClient: OkHttpClient,
    probeUrl: String,
): RelayTestResponse = withContext(Dispatchers.IO) {
    val uri = runCatching { URI(probeUrl) }.getOrNull()
    val isHttps = uri?.scheme.equals("https", ignoreCase = true)
    val probeClient = baseClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(RELAY_TEST_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(RELAY_TEST_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .dns(SsrfSafeRelayDns(delegate = baseClient.dns, blockPrivateLanIps = isHttps))
        .build()

    val req = Request.Builder()
        .url(probeUrl)
        .header("Accept", "application/vnd.apple.mpegurl, application/x-mpegURL, text/plain, */*")
        .header("User-Agent", AppVersionConstants.USER_AGENT)
        .get()
        .build()

    val startedNs = System.nanoTime()
    runCatching {
        probeClient.newCall(req).executeAsync().use { response ->
            val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
            val body = response.body?.readBoundedUtf8(RELAY_TEST_MAX_BYTES).orEmpty()
            val hasExtM3u = body.contains("#EXTM3U")
            when {
                response.code == 200 && hasExtM3u -> RelayTestResponse(
                    ok = true,
                    statusCode = 200,
                    latencyMs = latencyMs,
                    message = "HLS Relay работает (${latencyMs} мс, #EXTM3U подтверждён)",
                )
                response.code == 200 -> RelayTestResponse(
                    ok = false,
                    statusCode = 200,
                    latencyMs = latencyMs,
                    message = "Сервер ответил HTTP 200, но ответ не содержит HLS-манифест (#EXTM3U)",
                )
                else -> RelayTestResponse(
                    ok = false,
                    statusCode = response.code,
                    latencyMs = latencyMs,
                    message = "HLS Relay вернул HTTP ${response.code}",
                )
            }
        }
    }.getOrElse { error ->
        if (error is CancellationException) throw error
        val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        RelayTestResponse(
            ok = false,
            statusCode = 0,
            latencyMs = latencyMs,
            message = error.message ?: "Не удалось подключиться к HLS Relay",
        )
    }
}

internal fun isForbiddenRelayProbeTarget(
    probeUrl: String,
    allowedLanIp: String?,
    companionPort: Int,
): Boolean {
    val uri = runCatching { URI(probeUrl) }.getOrNull() ?: return true
    val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
    val host = uri.host?.trim()?.lowercase(Locale.ROOT)?.removePrefix("[")?.removeSuffix("]").orEmpty()
    val validHttpUri = uri.rawUserInfo == null && host.isNotEmpty() && (scheme == "https" || scheme == "http")
    if (!validHttpUri) return true
    return isSelfCompanionEndpoint(uri.port, scheme, host, allowedLanIp, companionPort) ||
        isForbiddenRelayHostLiteral(host)
}

private fun isSelfCompanionEndpoint(
    rawPort: Int,
    scheme: String,
    host: String,
    allowedLanIp: String?,
    companionPort: Int,
): Boolean {
    val effectivePort = if (rawPort > 0) rawPort else if (scheme == "https") 443 else 80
    if (effectivePort != companionPort) return false
    val selfLan = allowedLanIp?.trim()?.lowercase(Locale.ROOT)
    return (!selfLan.isNullOrEmpty() && host == selfLan) || host in detectAllLocalIpv4Addresses()
}

private fun isForbiddenRelayHostLiteral(host: String): Boolean = when {
    host == "localhost" || host.endsWith(".internal") -> true
    RELAY_IPV4_REGEX.matches(host) -> isReservedIpv4Text(host)
    host.contains(':') -> host == "::1" || host == "::" || host.startsWith("fe80:")
    else -> false
}

private fun isReservedIpv4Text(ipText: String): Boolean {
    val octets = ipText.split('.').mapNotNull { it.toIntOrNull() }
    if (octets.size != 4 || octets.any { it !in 0..255 }) return true
    val a = octets[0]
    val b = octets[1]
    val reservedFirstOctet = a == 0 || a == 127 || a >= 224
    val linkLocalOrCgnat = (a == 169 && b == 254) || (a == 100 && b in 64..127)
    return reservedFirstOctet || linkLocalOrCgnat
}

private class SsrfSafeRelayDns(
    private val delegate: Dns,
    private val blockPrivateLanIps: Boolean,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val cleanHost = hostname.trim().lowercase(Locale.ROOT)
        val isExplicitLanHostname = cleanHost.endsWith(".local") || cleanHost.endsWith(".lan") ||
            RELAY_IPV4_REGEX.matches(cleanHost)
        val resolved = delegate.lookup(hostname)
        if (resolved.isEmpty()) {
            throw UnknownHostException("Не удалось разрешить адрес $hostname")
        }
        val unsafe = resolved.any { addr ->
            val forbiddenAlways = addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isMulticastAddress ||
                isReservedRelayIpv4(addr)
            val forbiddenRebindToLan = blockPrivateLanIps && !isExplicitLanHostname && addr.isSiteLocalAddress
            forbiddenAlways || forbiddenRebindToLan
        }
        if (unsafe) {
            throw UnknownHostException("Запрещённый локальный/внутренний IP для HLS Relay ($hostname)")
        }
        return resolved
    }

    private fun isReservedRelayIpv4(addr: InetAddress): Boolean {
        val text = addr.hostAddress ?: return true
        if (!RELAY_IPV4_REGEX.matches(text)) return false
        val octets = text.split('.').mapNotNull { it.toIntOrNull() }
        if (octets.size != 4) return true
        val a = octets[0]
        val b = octets[1]
        return a == 0 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }
}

internal suspend fun ApplicationCall.handleExportPassport(ctx: CompanionRouteContext) {
    val (passport, count) = CompactPassportCodec.exportPassport(
        favoritesRepository = ctx.favoritesRepository,
        settingsRepository = ctx.settingsRepository,
    )
    respondJson(HttpStatusCode.OK, PassportResponse(passport = passport, favoritesCount = count))
}

internal suspend fun ApplicationCall.handleImportPassport(ctx: CompanionRouteContext) {
    val body = when (val parsed = receiveBoundedJson<PassportRequest>()) {
        JsonBodyOutcome.PayloadTooLargeResponded -> return
        JsonBodyOutcome.InvalidJson -> {
            respondJson(HttpStatusCode.BadRequest, ErrorResponse("Invalid passport JSON"))
            return
        }
        is JsonBodyOutcome.Ok -> parsed.value
    }
    val imported = runCatching {
        CompactPassportCodec.importPassport(
            rawPassport = body.passport,
            favoritesRepository = ctx.favoritesRepository,
            settingsRepository = ctx.settingsRepository,
        )
    }.onFailure { if (it is CancellationException) throw it }
    imported.fold(
        onSuccess = { decoded ->
            ctx.onEventMessage("Импортирован QR-паспорт (${decoded.favorites.size} каналов)")
            ctx.wsHub.broadcastStateUpdated()
            respondJson(HttpStatusCode.OK, ImportBackupResponse(importedFavorites = decoded.favorites.size))
        },
        onFailure = { error ->
            respondJson(HttpStatusCode.BadRequest, ErrorResponse(error.message ?: "Ошибка QR-паспорта"))
        },
    )
}
