package tv.streamhub.app

import kotlinx.coroutines.flow.first
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.provider.kick.KickOAuthClient
import tv.streamhub.provider.twitch.TwitchDeviceAuthClient
import tv.streamhub.provider.vkvideo.VkIdOAuthClient

/**
 * Unified near-expiry OAuth token refresher for Twitch, Kick, and VK ID.
 * Persists refreshed tokens transparently into [AuthTokenRepository].
 */
class AuthTokenRefresher(
    private val authTokenRepository: AuthTokenRepository,
    private val twitchAuthClient: TwitchDeviceAuthClient,
    private val kickOAuthClient: KickOAuthClient,
    private val vkIdOAuthClient: VkIdOAuthClient,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    suspend fun getFreshToken(platform: Platform): PlatformAuthToken? {
        val current = runCatching { authTokenRepository.observeTokens().first()[platform] }.getOrNull()
            ?: return null
        if (current.token.isBlank()) return null
        return refreshIfNeeded(current)
    }

    suspend fun refreshIfNeeded(current: PlatformAuthToken): PlatformAuthToken {
        val nearExpiry = current.expiresAtEpochMs > 0L &&
            clockMs() + REFRESH_LEEWAY_MS >= current.expiresAtEpochMs
        if (!nearExpiry || current.refreshToken.isBlank()) return current

        val refreshed = when (current.platform) {
            Platform.TWITCH -> {
                val clientId = current.clientId.ifBlank { TwitchDeviceAuthClient.DEFAULT_DEVICE_CLIENT_ID }
                twitchAuthClient.refreshToken(current.refreshToken, clientId).getOrNull()
            }
            Platform.KICK -> {
                val clientId = current.clientId.trim()
                if (clientId.isEmpty()) {
                    null
                } else {
                    kickOAuthClient.refreshToken(current.refreshToken, clientId).getOrNull()
                }
            }
            Platform.VK_VIDEO -> {
                val clientId = current.clientId.trim()
                val deviceId = current.deviceId.trim()
                if (clientId.isEmpty() || deviceId.isEmpty()) {
                    null
                } else {
                    vkIdOAuthClient.refreshToken(current.refreshToken, clientId, deviceId).getOrNull()
                }
            }
        } ?: return current

        val merged = current.copy(
            token = refreshed.token,
            refreshToken = refreshed.refreshToken.ifBlank { current.refreshToken },
            expiresAtEpochMs = refreshed.expiresAtEpochMs,
            updatedAtEpochMs = refreshed.updatedAtEpochMs,
            deviceId = refreshed.deviceId.ifBlank { current.deviceId },
        )
        runCatching { authTokenRepository.saveToken(merged) }
        return merged
    }

    companion object {
        private const val REFRESH_LEEWAY_MS = 60_000L
    }
}
