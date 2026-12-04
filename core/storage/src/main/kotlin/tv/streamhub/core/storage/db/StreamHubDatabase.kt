package tv.streamhub.core.storage.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [FavoriteChannelEntity::class, WatchHistoryEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class StreamHubDatabase : RoomDatabase() {
    abstract fun favoriteChannelDao(): FavoriteChannelDao
    abstract fun watchHistoryDao(): WatchHistoryDao

    companion object {
        private const val DATABASE_NAME = "streamhub_tv.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE favorite_channels ADD COLUMN externalUserId TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `watch_history` (
                        `compositeKey` TEXT NOT NULL,
                        `platform` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `slug` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `categoryName` TEXT NOT NULL,
                        `avatarUrl` TEXT,
                        `lastWatchedAtEpochMs` INTEGER NOT NULL,
                        `externalUserId` TEXT,
                        PRIMARY KEY(`compositeKey`)
                    )
                    """.trimIndent(),
                )
            }
        }

        fun create(context: Context): StreamHubDatabase = Room.databaseBuilder(
            context.applicationContext,
            StreamHubDatabase::class.java,
            DATABASE_NAME,
        )
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
            .build()
    }
}
