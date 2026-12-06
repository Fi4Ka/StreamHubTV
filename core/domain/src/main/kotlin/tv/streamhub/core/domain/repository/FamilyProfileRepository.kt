package tv.streamhub.core.domain.repository

import kotlinx.coroutines.flow.Flow
import tv.streamhub.core.domain.model.FamilyProfile

interface FamilyProfileRepository {
    fun observeProfiles(): Flow<List<FamilyProfile>>
    suspend fun saveProfile(profile: FamilyProfile)
    suspend fun deleteProfile(profileId: String)
}
