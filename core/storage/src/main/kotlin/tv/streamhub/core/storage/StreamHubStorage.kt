package tv.streamhub.core.storage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import tv.streamhub.core.domain.model.BuiltInFamilyProfiles
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FamilyProfileRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.domain.repository.VodProgressRepository
import tv.streamhub.core.domain.repository.WatchHistoryRepository
import tv.streamhub.core.storage.db.StreamHubDatabase

class StreamHubStorage(context: Context) {
    private val database: StreamHubDatabase = StreamHubDatabase.create(context)

    private val activeProfileIdState = MutableStateFlow(BuiltInFamilyProfiles.DEFAULT_ID)

    val familyProfileRepository: FamilyProfileRepository = RoomFamilyProfileRepository(
        dao = database.familyProfileDao(),
        profileFavoriteDao = database.profileFavoriteDao(),
    )

    val favoritesRepository: FavoritesRepository = RoomFavoritesRepository(
        dao = database.favoriteChannelDao(),
        profileFavoriteDao = database.profileFavoriteDao(),
        activeProfileId = activeProfileIdState,
    )

    val watchHistoryRepository: WatchHistoryRepository =
        RoomWatchHistoryRepository(database.watchHistoryDao())

    val vodProgressRepository: VodProgressRepository =
        RoomVodProgressRepository(database.vodProgressDao())

    val settingsRepository: SettingsRepository =
        DataStoreSettingsRepository(context)

    val authTokenRepository: AuthTokenRepository =
        DataStoreAuthTokenRepository(context)

    fun setActiveProfileId(profileId: String) {
        activeProfileIdState.value = profileId.trim().ifEmpty { BuiltInFamilyProfiles.DEFAULT_ID }
    }
}
