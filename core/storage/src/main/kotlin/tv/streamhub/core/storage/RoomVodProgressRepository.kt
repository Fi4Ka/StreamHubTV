package tv.streamhub.core.storage

import tv.streamhub.core.domain.model.VodProgressEntry
import tv.streamhub.core.domain.repository.VodProgressRepository
import tv.streamhub.core.storage.db.VodProgressDao
import tv.streamhub.core.storage.db.VodProgressEntity

private const val MAX_VOD_PROGRESS_ROWS = 100

class RoomVodProgressRepository(
    private val dao: VodProgressDao,
) : VodProgressRepository {

    override suspend fun getProgress(vodKey: String): VodProgressEntry? =
        dao.getByKey(vodKey)?.let { entity ->
            VodProgressEntry(
                vodKey = entity.vodKey,
                positionMs = entity.positionMs,
                durationMs = entity.durationMs,
                updatedAtEpochMs = entity.updatedAtEpochMs,
            )
        }

    override suspend fun saveProgress(entry: VodProgressEntry) {
        dao.upsert(
            VodProgressEntity(
                vodKey = entry.vodKey,
                positionMs = entry.positionMs.coerceAtLeast(0L),
                durationMs = entry.durationMs.coerceAtLeast(0L),
                updatedAtEpochMs = entry.updatedAtEpochMs,
            ),
        )
        dao.trimOldEntries(MAX_VOD_PROGRESS_ROWS)
    }
}
