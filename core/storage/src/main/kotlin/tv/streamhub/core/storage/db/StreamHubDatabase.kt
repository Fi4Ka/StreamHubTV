package tv.streamhub.core.storage.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [FavoriteChannelEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class StreamHubDatabase : RoomDatabase() {
    abstract fun favoriteChannelDao(): FavoriteChannelDao

    companion object {
        private const val DATABASE_NAME = "streamhub_tv.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE favorite_channels ADD COLUMN externalUserId TEXT")
            }
        }

        fun create(context: Context): StreamHubDatabase = Room.databaseBuilder(
            context.applicationContext,
            StreamHubDatabase::class.java,
            DATABASE_NAME,
        )
            .addMigrations(MIGRATION_1_2)
            .build()
    }
}
