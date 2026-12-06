package tv.streamhub.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class PlatformAuthToken(
    val platform: Platform,
    val token: String,
    val username: String = "",
    val updatedAtEpochMs: Long = 0L,
    val refreshToken: String = "",
    val expiresAtEpochMs: Long = 0L,
    val scopes: List<String> = emptyList(),
    val userId: String = "",
    val clientId: String = "",
    val deviceId: String = "",
)

@Serializable
data class StreamHubBackup(
    val version: Int = CURRENT_VERSION,
    val exportedAtEpochMs: Long = 0L,
    val favorites: List<FavoriteChannel> = emptyList(),
    val settings: AppSettings = AppSettings(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}
