package tv.streamhub.feature.companion

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import kotlin.coroutines.cancellation.CancellationException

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
