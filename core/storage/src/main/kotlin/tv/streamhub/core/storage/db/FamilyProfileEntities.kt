package tv.streamhub.core.storage.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import tv.streamhub.core.domain.model.FamilyProfile
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform

@Entity(tableName = "user_profiles")
data class FamilyProfileEntity(
    @PrimaryKey val id: String,
    val name: String,
    val badge: String,
    val isKidSafe: Boolean,
    val hideChat: Boolean,
    val blockedCategoriesCsv: String,
    val createdAtEpochMs: Long,
)

@Entity(
    tableName = "profile_favorites",
    indices = [Index(value = ["profileId", "addedAtEpochMs"])],
)
data class ProfileFavoriteEntity(
    @PrimaryKey val entryKey: String,
    val profileId: String,
    val compositeKey: String,
    val platform: String,
    val channelId: String,
    val slug: String,
    val displayName: String,
    val avatarUrl: String?,
    val addedAtEpochMs: Long,
    val externalUserId: String? = null,
)

@Dao
interface FamilyProfileDao {
    @Query("SELECT * FROM user_profiles ORDER BY createdAtEpochMs ASC")
    fun observeAll(): Flow<List<FamilyProfileEntity>>

    @Query("SELECT COUNT(*) FROM user_profiles")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FamilyProfileEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(entities: List<FamilyProfileEntity>)

    @Query("DELETE FROM user_profiles WHERE id = :profileId")
    suspend fun deleteById(profileId: String)
}

@Dao
interface ProfileFavoriteDao {
    @Query("SELECT * FROM profile_favorites WHERE profileId = :profileId ORDER BY addedAtEpochMs DESC")
    fun observeForProfile(profileId: String): Flow<List<ProfileFavoriteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProfileFavoriteEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ProfileFavoriteEntity>)

    @Query("DELETE FROM profile_favorites WHERE entryKey = :entryKey")
    suspend fun deleteByEntryKey(entryKey: String)

    @Query("SELECT EXISTS(SELECT 1 FROM profile_favorites WHERE entryKey = :entryKey)")
    suspend fun exists(entryKey: String): Boolean

    @Query("DELETE FROM profile_favorites WHERE profileId = :profileId")
    suspend fun clearProfile(profileId: String)
}

fun FamilyProfileEntity.toDomain(): FamilyProfile = FamilyProfile(
    id = id,
    name = name,
    badge = badge,
    isKidSafe = isKidSafe,
    hideChat = hideChat,
    blockedCategories = blockedCategoriesCsv.split('|').map { it.trim() }.filter { it.isNotEmpty() },
)

fun FamilyProfile.toEntity(createdAtEpochMs: Long = System.currentTimeMillis()): FamilyProfileEntity =
    FamilyProfileEntity(
        id = id,
        name = name,
        badge = badge,
        isKidSafe = isKidSafe,
        hideChat = hideChat,
        blockedCategoriesCsv = blockedCategories.joinToString("|"),
        createdAtEpochMs = createdAtEpochMs,
    )

fun ProfileFavoriteEntity.toDomain(): FavoriteChannel = FavoriteChannel(
    platform = runCatching { Platform.valueOf(platform) }.getOrDefault(Platform.VK_VIDEO),
    channelId = channelId,
    slug = slug,
    displayName = displayName,
    avatarUrl = avatarUrl,
    addedAtEpochMs = addedAtEpochMs,
    externalUserId = externalUserId,
)

fun FavoriteChannel.toProfileEntity(profileId: String): ProfileFavoriteEntity = ProfileFavoriteEntity(
    entryKey = "$profileId|$compositeKey",
    profileId = profileId,
    compositeKey = compositeKey,
    platform = platform.name,
    channelId = canonicalId,
    slug = slug.ifBlank { channelId }.trim(),
    displayName = displayName,
    avatarUrl = avatarUrl,
    addedAtEpochMs = addedAtEpochMs,
    externalUserId = externalUserId,
)
