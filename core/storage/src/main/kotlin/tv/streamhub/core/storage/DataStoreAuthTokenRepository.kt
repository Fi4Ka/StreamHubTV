package tv.streamhub.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.repository.AuthTokenRepository

private val Context.streamHubAuthTokensDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "streamhub_auth_tokens",
)

class DataStoreAuthTokenRepository(
    private val context: Context,
) : AuthTokenRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>> =
        context.streamHubAuthTokensDataStore.data.map { prefs ->
            Platform.entries.mapNotNull { platform ->
                val raw = prefs[keyFor(platform)] ?: return@mapNotNull null
                runCatching { json.decodeFromString<PlatformAuthToken>(raw) }
                    .getOrNull()
                    ?.let { platform to it }
            }.toMap()
        }

    override suspend fun saveToken(token: PlatformAuthToken) {
        val stamped = if (token.updatedAtEpochMs == 0L) {
            token.copy(updatedAtEpochMs = System.currentTimeMillis())
        } else {
            token
        }
        context.streamHubAuthTokensDataStore.edit { prefs ->
            prefs[keyFor(token.platform)] = json.encodeToString(stamped)
        }
    }

    override suspend fun clearToken(platform: Platform) {
        context.streamHubAuthTokensDataStore.edit { prefs ->
            prefs.remove(keyFor(platform))
        }
    }

    private fun keyFor(platform: Platform): Preferences.Key<String> =
        stringPreferencesKey("auth_token_${platform.name.lowercase()}")
}
