package tv.streamhub.core.domain.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.VodProgressEntry
import tv.streamhub.core.domain.model.WatchHistoryEntry

interface FavoritesRepository {
    fun observeFavorites(): Flow<List<FavoriteChannel>>

    suspend fun addFavorite(channel: FavoriteChannel)

    suspend fun addFavorites(channels: List<FavoriteChannel>) {
        channels.forEach { addFavorite(it) }
    }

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

    suspend fun setAutoFrameRateEnabled(enabled: Boolean) = Unit

    suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(observeSettings().first())
        setEmotePerformanceMode(next.emotePerformanceMode)
        setBufferProfile(next.bufferProfile)
        setChatDisplayMode(next.chatDisplayMode)
        setChatOverlayOpacity(next.chatOverlayOpacity)
        setChatFontScale(next.chatFontScale)
        setShowStatsForNerds(next.showStatsForNerds)
        setAutoFrameRateEnabled(next.autoFrameRateEnabled)
    }
}

suspend fun SettingsRepository.updateSettings(settings: AppSettings) {
    updateSettings { settings }
}

interface AuthTokenRepository {
    fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>>

    suspend fun saveToken(token: PlatformAuthToken)

    suspend fun clearToken(platform: Platform)
}

interface WatchHistoryRepository {
    fun observeHistory(limit: Int = 12): Flow<List<WatchHistoryEntry>>

    suspend fun recordWatched(entry: WatchHistoryEntry)

    suspend fun clearHistory()
}

interface VodProgressRepository {
    suspend fun getProgress(vodKey: String): VodProgressEntry?

    suspend fun saveProgress(entry: VodProgressEntry)
}
