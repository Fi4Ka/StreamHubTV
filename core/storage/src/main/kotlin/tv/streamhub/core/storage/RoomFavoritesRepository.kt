package tv.streamhub.core.storage

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import tv.streamhub.core.domain.model.BuiltInFamilyProfiles
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.canonicalChannelKey
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.storage.db.FavoriteChannelDao
import tv.streamhub.core.storage.db.ProfileFavoriteDao
import tv.streamhub.core.storage.db.toDomain
import tv.streamhub.core.storage.db.toEntity
import tv.streamhub.core.storage.db.toProfileEntity

@OptIn(ExperimentalCoroutinesApi::class)
class RoomFavoritesRepository(
    private val dao: FavoriteChannelDao,
    private val profileFavoriteDao: ProfileFavoriteDao? = null,
    private val activeProfileId: StateFlow<String> = MutableStateFlow(BuiltInFamilyProfiles.DEFAULT_ID),
) : FavoritesRepository {

    override fun observeFavorites(): Flow<List<FavoriteChannel>> =
        activeProfileId.flatMapLatest { profileId ->
            if (profileId == BuiltInFamilyProfiles.DEFAULT_ID || profileFavoriteDao == null) {
                dao.observeAll().map { entities -> entities.map { it.toDomain() } }
            } else {
                profileFavoriteDao.observeForProfile(profileId).map { entities ->
                    entities.map { it.toDomain() }
                }
            }
        }

    override suspend fun addFavorite(channel: FavoriteChannel) {
        val withTimestamp = if (channel.addedAtEpochMs == 0L) {
            channel.copy(addedAtEpochMs = System.currentTimeMillis())
        } else {
            channel
        }
        val profileId = activeProfileId.value
        if (profileId == BuiltInFamilyProfiles.DEFAULT_ID || profileFavoriteDao == null) {
            dao.upsert(withTimestamp.toEntity())
        } else {
            profileFavoriteDao.upsert(withTimestamp.toProfileEntity(profileId))
        }
    }

    override suspend fun addFavorites(channels: List<FavoriteChannel>) {
        if (channels.isEmpty()) return
        val now = System.currentTimeMillis()
        val stamped = channels.map { channel ->
            if (channel.addedAtEpochMs == 0L) channel.copy(addedAtEpochMs = now) else channel
        }
        val profileId = activeProfileId.value
        if (profileId == BuiltInFamilyProfiles.DEFAULT_ID || profileFavoriteDao == null) {
            dao.upsertAll(stamped.map { it.toEntity() })
        } else {
            profileFavoriteDao.upsertAll(stamped.map { it.toProfileEntity(profileId) })
        }
    }

    override suspend fun removeFavorite(platform: Platform, channelId: String) {
        val key = canonicalChannelKey(platform, channelId)
        val profileId = activeProfileId.value
        if (profileId == BuiltInFamilyProfiles.DEFAULT_ID || profileFavoriteDao == null) {
            dao.deleteByKey(key)
        } else {
            profileFavoriteDao.deleteByEntryKey("$profileId|$key")
        }
    }

    override suspend fun isFavorite(platform: Platform, channelId: String): Boolean {
        val key = canonicalChannelKey(platform, channelId)
        val profileId = activeProfileId.value
        return if (profileId == BuiltInFamilyProfiles.DEFAULT_ID || profileFavoriteDao == null) {
            dao.exists(key)
        } else {
            profileFavoriteDao.exists("$profileId|$key")
        }
    }
}
