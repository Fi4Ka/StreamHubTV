package tv.streamhub.core.storage.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query

@Entity(
    tableName = "vod_progress",
    indices = [Index(value = ["updatedAtEpochMs"])],
)
data class VodProgressEntity(
    @PrimaryKey
    val vodKey: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtEpochMs: Long,
)

@Dao
interface VodProgressDao {
    @Query("SELECT * FROM vod_progress WHERE vodKey = :vodKey LIMIT 1")
    suspend fun getByKey(vodKey: String): VodProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: VodProgressEntity)

    @Query(
        "DELETE FROM vod_progress WHERE vodKey NOT IN (" +
            "SELECT vodKey FROM vod_progress ORDER BY updatedAtEpochMs DESC LIMIT :maxRows" +
            ")",
    )
    suspend fun trimOldEntries(maxRows: Int)
}
