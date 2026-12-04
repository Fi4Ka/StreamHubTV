package tv.streamhub.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.repository.AuthTokenRepository

private val Context.streamHubAuthTokensDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "streamhub_auth_tokens",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

class DataStoreAuthTokenRepository(
    private val context: Context,
    private val cipher: TokenCipher = AndroidKeyStoreTokenCipher(),
) : AuthTokenRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override fun observeTokens(): Flow<Map<Platform, PlatformAuthToken>> =
        context.streamHubAuthTokensDataStore.data
            .catch { error ->
                if (error is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw error
                }
            }
            .map { prefs ->
                Platform.entries.mapNotNull { platform ->
                    val raw = prefs[keyFor(platform)] ?: return@mapNotNull null
                    val decryptedJson = cipher.decrypt(raw) ?: return@mapNotNull null
                    runCatching { json.decodeFromString<PlatformAuthToken>(decryptedJson) }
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
        val encodedJson = json.encodeToString(stamped)
        val encrypted = cipher.encrypt(encodedJson)
        context.streamHubAuthTokensDataStore.edit { prefs ->
            prefs[keyFor(token.platform)] = encrypted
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
