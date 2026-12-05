package tv.streamhub.core.storage

import android.content.Context
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.domain.repository.VodProgressRepository
import tv.streamhub.core.domain.repository.WatchHistoryRepository
import tv.streamhub.core.storage.db.StreamHubDatabase

class StreamHubStorage(context: Context) {
    private val database: StreamHubDatabase = StreamHubDatabase.create(context)

    val favoritesRepository: FavoritesRepository =
        RoomFavoritesRepository(database.favoriteChannelDao())

    val watchHistoryRepository: WatchHistoryRepository =
        RoomWatchHistoryRepository(database.watchHistoryDao())

    val vodProgressRepository: VodProgressRepository =
        RoomVodProgressRepository(database.vodProgressDao())

    val settingsRepository: SettingsRepository =
        DataStoreSettingsRepository(context)

    val authTokenRepository: AuthTokenRepository =
        DataStoreAuthTokenRepository(context)
}
