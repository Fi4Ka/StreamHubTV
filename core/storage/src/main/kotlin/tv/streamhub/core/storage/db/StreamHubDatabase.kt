package tv.streamhub.core.storage.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [FavoriteChannelEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class StreamHubDatabase : RoomDatabase() {
    abstract fun favoriteChannelDao(): FavoriteChannelDao

    companion object {
        private const val DATABASE_NAME = "streamhub_tv.db"

        fun create(context: Context): StreamHubDatabase = Room.databaseBuilder(
            context.applicationContext,
            StreamHubDatabase::class.java,
            DATABASE_NAME,
        ).build()
    }
}
