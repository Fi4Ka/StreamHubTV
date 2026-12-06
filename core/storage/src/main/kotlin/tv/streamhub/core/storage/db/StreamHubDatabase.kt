package tv.streamhub.core.storage.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        FavoriteChannelEntity::class,
        WatchHistoryEntity::class,
        VodProgressEntity::class,
        FamilyProfileEntity::class,
        ProfileFavoriteEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class StreamHubDatabase : RoomDatabase() {
    abstract fun favoriteChannelDao(): FavoriteChannelDao
    abstract fun watchHistoryDao(): WatchHistoryDao
    abstract fun vodProgressDao(): VodProgressDao
    abstract fun familyProfileDao(): FamilyProfileDao
    abstract fun profileFavoriteDao(): ProfileFavoriteDao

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

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `vod_progress` (
                        `vodKey` TEXT NOT NULL,
                        `positionMs` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `updatedAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`vodKey`)
                    )
                    """.trimIndent(),
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `user_profiles` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `badge` TEXT NOT NULL,
                        `isKidSafe` INTEGER NOT NULL,
                        `hideChat` INTEGER NOT NULL,
                        `blockedCategoriesCsv` TEXT NOT NULL,
                        `createdAtEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `profile_favorites` (
                        `entryKey` TEXT NOT NULL,
                        `profileId` TEXT NOT NULL,
                        `compositeKey` TEXT NOT NULL,
                        `platform` TEXT NOT NULL,
                        `channelId` TEXT NOT NULL,
                        `slug` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `avatarUrl` TEXT,
                        `addedAtEpochMs` INTEGER NOT NULL,
                        `externalUserId` TEXT,
                        PRIMARY KEY(`entryKey`)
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
            .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
            .build()
    }
}
