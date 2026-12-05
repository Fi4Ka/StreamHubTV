package tv.streamhub.core.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tv.streamhub.core.domain.model.WatchHistoryEntry
import tv.streamhub.core.domain.repository.WatchHistoryRepository
import tv.streamhub.core.storage.db.WatchHistoryDao
import tv.streamhub.core.storage.db.toDomain
import tv.streamhub.core.storage.db.toEntity

class RoomWatchHistoryRepository(
    private val dao: WatchHistoryDao,
) : WatchHistoryRepository {

    override fun observeHistory(limit: Int): Flow<List<WatchHistoryEntry>> =
        dao.observeRecent(limit.coerceIn(1, MAX_HISTORY_LIMIT))
            .map { rows -> rows.map { it.toDomain() } }

    override suspend fun recordWatched(entry: WatchHistoryEntry) {
        val stamped = if (entry.lastWatchedAtEpochMs == 0L) {
            entry.copy(lastWatchedAtEpochMs = System.currentTimeMillis())
        } else {
            entry
        }
        dao.upsert(stamped.toEntity())
        dao.trimToLatest(MAX_STORED_HISTORY_ROWS)
    }

    override suspend fun clearHistory() {
        dao.clearAll()
    }

    private companion object {
        const val MAX_HISTORY_LIMIT = 50
        const val MAX_STORED_HISTORY_ROWS = 200
    }
}
