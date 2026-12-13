package tv.streamhub.feature.companion

import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.FavoriteChannel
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
        val validFavorites = backup.favorites
            .mapNotNull(::normalizeValidFavorite)
            .distinctBy { it.compositeKey }
            .take(MAX_IMPORTED_FAVORITES)
        require(backup.favorites.isEmpty() || validFavorites.isNotEmpty()) {
            "Backup contains no valid favorite channels"
        }
        val sanitizedSettings = sanitizeSettings(backup.settings)
        if (validFavorites.isNotEmpty()) {
            favoritesRepository.addFavorites(validFavorites)
        }
        var appliedSettings = sanitizedSettings
        settingsRepository.updateSettings { current ->
            // Preserve device-local network/hardware/auth/profile fields on backup import (S5/S9)
            sanitizedSettings.copy(
                dnsOverHttpsMode = current.dnsOverHttpsMode,
                tunneledPlaybackEnabled = current.tunneledPlaybackEnabled,
                customHlsRelayUrl = current.customHlsRelayUrl,
                customHlsRelayScope = current.customHlsRelayScope,
                customHlsRelayEnabled = current.customHlsRelayEnabled,
                twitchOAuthClientId = current.twitchOAuthClientId,
                kickOAuthClientId = current.kickOAuthClientId,
                vkIdOAuthClientId = current.vkIdOAuthClientId,
                activeProfileId = current.activeProfileId,
            ).also { appliedSettings = it }
        }
        return backup.copy(
            favorites = validFavorites,
            settings = appliedSettings,
        )
    }

    private fun normalizeValidFavorite(favorite: FavoriteChannel): FavoriteChannel? {
        val rawCandidate = favorite.slug.ifBlank { favorite.channelId }.trim()
        val parsed = rawCandidate.takeIf { it.isNotEmpty() }
            ?.let { ChannelUrlParser.parse(it, favorite.platform) }
        return if (parsed == null || parsed.platform != favorite.platform) {
            null
        } else {
            favorite.copy(
                channelId = parsed.slug,
                slug = parsed.slug,
                displayName = favorite.displayName.trim()
                    .take(MAX_FAVORITE_DISPLAY_NAME_CHARS)
                    .ifEmpty { parsed.displayName },
                externalUserId = favorite.externalUserId?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    }

    private fun sanitizeSettings(settings: AppSettings): AppSettings = settings.copy(
        chatOverlayOpacity = settings.chatOverlayOpacity
            .takeIf { it.isFinite() }
            ?.coerceIn(MIN_CHAT_OPACITY, MAX_CHAT_OPACITY)
            ?: DEFAULT_CHAT_OPACITY,
        chatFontScale = settings.chatFontScale
            .takeIf { it.isFinite() }
            ?.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
            ?: DEFAULT_FONT_SCALE,
        audioBoostDb = settings.audioBoostDb.coerceIn(0, MAX_AUDIO_BOOST_DB),
    )

    private const val MAX_IMPORTED_FAVORITES = 300
    private const val MAX_FAVORITE_DISPLAY_NAME_CHARS = 80
    private const val MAX_AUDIO_BOOST_DB = 12
    private const val MIN_CHAT_OPACITY = 0.2f
    private const val MAX_CHAT_OPACITY = 1.0f
    private const val DEFAULT_CHAT_OPACITY = 0.72f
    private const val MIN_FONT_SCALE = 0.75f
    private const val MAX_FONT_SCALE = 1.6f
    private const val DEFAULT_FONT_SCALE = 1.0f
}
