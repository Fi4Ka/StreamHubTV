package tv.streamhub.core.storage.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoriteChannelDao {
    @Query("SELECT * FROM favorite_channels ORDER BY addedAtEpochMs DESC")
    fun observeAll(): Flow<List<FavoriteChannelEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FavoriteChannelEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<FavoriteChannelEntity>)

    @Query("DELETE FROM favorite_channels WHERE compositeKey = :compositeKey")
    suspend fun deleteByKey(compositeKey: String)

    @Query("SELECT EXISTS(SELECT 1 FROM favorite_channels WHERE compositeKey = :compositeKey)")
    suspend fun exists(compositeKey: String): Boolean
}
