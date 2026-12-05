package tv.streamhub.core.storage.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface WatchHistoryDao {
    @Query("SELECT * FROM watch_history ORDER BY lastWatchedAtEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<WatchHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: WatchHistoryEntity)

    @Query(
        "DELETE FROM watch_history WHERE compositeKey NOT IN " +
            "(SELECT compositeKey FROM watch_history ORDER BY lastWatchedAtEpochMs DESC LIMIT :maxRows)",
    )
    suspend fun trimToLatest(maxRows: Int)

    @Query("DELETE FROM watch_history")
    suspend fun clearAll()
}
