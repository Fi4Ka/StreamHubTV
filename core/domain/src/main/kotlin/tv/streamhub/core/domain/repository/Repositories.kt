package tv.streamhub.core.domain.repository

import kotlinx.coroutines.flow.Flow
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlayerBufferProfile

interface FavoritesRepository {
    fun observeFavorites(): Flow<List<FavoriteChannel>>

    suspend fun addFavorite(channel: FavoriteChannel)

    suspend fun removeFavorite(platform: Platform, channelId: String)

    suspend fun isFavorite(platform: Platform, channelId: String): Boolean
}

interface SettingsRepository {
    fun observeSettings(): Flow<AppSettings>

    suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode)

    suspend fun setBufferProfile(profile: PlayerBufferProfile)

    suspend fun setChatOverlayEnabled(enabled: Boolean)

    suspend fun setChatDisplayMode(mode: ChatDisplayMode)

    suspend fun setChatOverlayOpacity(opacity: Float)

    suspend fun setChatFontScale(scale: Float)

    suspend fun setShowStatsForNerds(enabled: Boolean)
}

interface AuthTokenRepository {
    fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>>

    suspend fun saveToken(token: PlatformAuthToken)

    suspend fun clearToken(platform: Platform)
}
