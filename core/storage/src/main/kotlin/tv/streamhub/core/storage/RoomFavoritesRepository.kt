package tv.streamhub.core.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.canonicalChannelKey
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.storage.db.FavoriteChannelDao
import tv.streamhub.core.storage.db.toDomain
import tv.streamhub.core.storage.db.toEntity

class RoomFavoritesRepository(
    private val dao: FavoriteChannelDao,
) : FavoritesRepository {

    override fun observeFavorites(): Flow<List<FavoriteChannel>> =
        dao.observeAll().map { entities -> entities.map { it.toDomain() } }

    override suspend fun addFavorite(channel: FavoriteChannel) {
        val withTimestamp = if (channel.addedAtEpochMs == 0L) {
            channel.copy(addedAtEpochMs = System.currentTimeMillis())
        } else {
            channel
        }
        dao.upsert(withTimestamp.toEntity())
    }

    override suspend fun addFavorites(channels: List<FavoriteChannel>) {
        if (channels.isEmpty()) return
        val now = System.currentTimeMillis()
        val entities = channels.map { channel ->
            val stamped = if (channel.addedAtEpochMs == 0L) {
                channel.copy(addedAtEpochMs = now)
            } else {
                channel
            }
            stamped.toEntity()
        }
        dao.upsertAll(entities)
    }

    override suspend fun removeFavorite(platform: Platform, channelId: String) {
        dao.deleteByKey(canonicalChannelKey(platform, channelId))
    }

    override suspend fun isFavorite(platform: Platform, channelId: String): Boolean =
        dao.exists(canonicalChannelKey(platform, channelId))
}
