package tv.streamhub.feature.companion

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.Serializable
import tv.streamhub.core.network.CustomHlsRelayResolver

@Serializable
internal data class RelayUrlRequest(
    val relayUrl: String = "",
)

@Serializable
internal data class RelayUrlResponse(
    val relayUrl: String,
    val enabled: Boolean,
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
    val raw = body.relayUrl.trim()
    val validated = if (raw.isEmpty()) {
        ""
    } else {
        CustomHlsRelayResolver.validateTemplateOrNull(raw) ?: run {
            respondJson(
                HttpStatusCode.BadRequest,
                ErrorResponse("Укажите https:// URL (или локальный LAN http://192.168.x.x) без учётных данных"),
            )
            return
        }
    }
    ctx.settingsRepository.updateSettings { current ->
        current.copy(customHlsRelayUrl = validated)
    }
    ctx.onEventMessage(
        if (validated.isEmpty()) "Пользовательский HLS Relay отключён" else "Обновлён пользовательский HLS Relay",
    )
    ctx.wsHub.broadcastStateUpdated()
    respondJson(HttpStatusCode.OK, RelayUrlResponse(relayUrl = validated, enabled = validated.isNotEmpty()))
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
