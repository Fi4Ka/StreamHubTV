package tv.streamhub.core.storage

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import tv.streamhub.core.domain.model.BuiltInFamilyProfiles
import tv.streamhub.core.domain.model.FamilyProfile
import tv.streamhub.core.domain.repository.FamilyProfileRepository
import tv.streamhub.core.storage.db.FamilyProfileDao
import tv.streamhub.core.storage.db.ProfileFavoriteDao
import tv.streamhub.core.storage.db.toDomain
import tv.streamhub.core.storage.db.toEntity

class RoomFamilyProfileRepository(
    private val dao: FamilyProfileDao,
    private val profileFavoriteDao: ProfileFavoriteDao,
) : FamilyProfileRepository {

    override fun observeProfiles(): Flow<List<FamilyProfile>> =
        dao.observeAll()
            .onStart { ensureDefaultsSeeded() }
            .map { entities ->
                if (entities.isEmpty()) {
                    BuiltInFamilyProfiles.ALL_DEFAULTS
                } else {
                    entities.map { it.toDomain() }
                }
            }

    override suspend fun saveProfile(profile: FamilyProfile) {
        dao.upsert(profile.toEntity())
    }

    override suspend fun deleteProfile(profileId: String) {
        if (profileId == BuiltInFamilyProfiles.DEFAULT_ID) return
        profileFavoriteDao.clearProfile(profileId)
        dao.deleteById(profileId)
    }

    private suspend fun ensureDefaultsSeeded() {
        if (dao.count() == 0) {
            val baseTime = 1_000L
            val defaults = BuiltInFamilyProfiles.ALL_DEFAULTS.mapIndexed { idx, profile ->
                profile.toEntity(createdAtEpochMs = baseTime + idx)
            }
            dao.insertAllIgnore(defaults)
        }
    }
}
