package tv.streamhub.feature.companion

import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tv.streamhub.core.domain.model.StreamHubBackup
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

/**
 * Exports and imports [StreamHubBackup] JSON (favorites + settings only; auth tokens are excluded).
 */
object CompanionBackupCodec {
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(backup: StreamHubBackup): String = prettyJson.encodeToString(backup)

    fun decode(rawJson: String): StreamHubBackup {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "Backup JSON must not be blank" }
        val backup = prettyJson.decodeFromString<StreamHubBackup>(trimmed)
        require(backup.version >= 1) { "Unsupported backup version: ${backup.version}" }
        return backup
    }

    suspend fun exportBackup(
        favoritesRepository: FavoritesRepository,
        settingsRepository: SettingsRepository,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): StreamHubBackup = StreamHubBackup(
        version = StreamHubBackup.CURRENT_VERSION,
        exportedAtEpochMs = nowEpochMs,
        favorites = favoritesRepository.observeFavorites().first(),
        settings = settingsRepository.observeSettings().first(),
    )

    suspend fun exportJson(
        favoritesRepository: FavoritesRepository,
        settingsRepository: SettingsRepository,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): String = encode(
        exportBackup(
            favoritesRepository = favoritesRepository,
            settingsRepository = settingsRepository,
            nowEpochMs = nowEpochMs,
        ),
    )

    suspend fun importJson(
        rawJson: String,
        favoritesRepository: FavoritesRepository,
        settingsRepository: SettingsRepository,
    ): StreamHubBackup {
        val backup = decode(rawJson)
        backup.favorites.forEach { favorite ->
            favoritesRepository.addFavorite(favorite)
        }
        val settings = backup.settings
        settingsRepository.setEmotePerformanceMode(settings.emotePerformanceMode)
        settingsRepository.setBufferProfile(settings.bufferProfile)
        settingsRepository.setChatDisplayMode(settings.chatDisplayMode)
        settingsRepository.setChatOverlayEnabled(settings.chatOverlayEnabled)
        settingsRepository.setChatOverlayOpacity(settings.chatOverlayOpacity)
        settingsRepository.setChatFontScale(settings.chatFontScale)
        settingsRepository.setShowStatsForNerds(settings.showStatsForNerds)
        return backup
    }
}
