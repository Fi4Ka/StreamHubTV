package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.network.OAuthBuiltinClients
import tv.streamhub.feature.companion.QrMatrixGenerator
import tv.streamhub.feature.companion.startDirectPkceQrLogin
import tv.streamhub.provider.twitch.DeviceTokenPollResult
import tv.streamhub.provider.twitch.TwitchDeviceAuthClient

fun StreamHubViewModel.startTwitchQrLogin() {
    val authClient = twitchAuthClient ?: return
    val tokenRepo = authTokenRepository ?: return
    oauthJob?.cancel()
    oauthJob = viewModelScope.launch {
        mutableTwitchOAuthState.value = TwitchOAuthUiState.RequestingCode
        val configuredClientId = uiState.value.settings.twitchOAuthClientId.trim()
        val effectiveClientId = OAuthBuiltinClients.resolveEffectiveClientId(Platform.TWITCH, configuredClientId)
        if (effectiveClientId.isEmpty()) {
            ensureCompanionStartedForOAuth()
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(
                "Для входа нужен Twitch Client-ID (или OAuth-токен) — укажите 1 раз в QR-Компаньоне выше",
            )
            return@launch
        }
        val session = authClient.requestDeviceCode(clientId = effectiveClientId).getOrElse { err ->
            val hint = if (configuredClientId.isBlank()) {
                "Укажите свой Twitch Public Client-ID (dev.twitch.tv) через QR-Компаньон"
            } else {
                err.message ?: "Не удалось запросить код авторизации Twitch"
            }
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(hint)
            return@launch
        }
        val qrMatrix = withContext(Dispatchers.Default) {
            QrMatrixGenerator.generate(session.qrVerificationUri)
        }
        val deadlineMs = System.currentTimeMillis() + session.expiresInSec * 1_000L
        mutableTwitchOAuthState.value = TwitchOAuthUiState.WaitingForUser(
            userCode = session.userCode,
            verificationUri = session.verificationUri,
            qrMatrix = qrMatrix,
            expiresAtEpochMs = deadlineMs,
        )

        var pollIntervalMs = session.intervalSec * 1_000L
        while (System.currentTimeMillis() < deadlineMs) {
            delay(pollIntervalMs)
            when (val poll = authClient.pollDeviceToken(session.deviceCode, clientId = effectiveClientId)) {
                DeviceTokenPollResult.Pending -> Unit
                DeviceTokenPollResult.SlowDown -> pollIntervalMs += 2_000L
                DeviceTokenPollResult.Expired -> {
                    mutableTwitchOAuthState.value = TwitchOAuthUiState.Error("Код истёк — попробуйте ещё раз")
                    return@launch
                }
                is DeviceTokenPollResult.Error -> {
                    mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(poll.message)
                    return@launch
                }
                is DeviceTokenPollResult.Authorized -> {
                    completeTwitchOAuthLogin(authClient, tokenRepo, poll, effectiveClientId)
                    return@launch
                }
            }
        }
        mutableTwitchOAuthState.value = TwitchOAuthUiState.Error("Время ожидания подтверждения истекло")
    }
}

fun StreamHubViewModel.startDirectPlatformQrLogin(platform: Platform) {
    if (platform != Platform.KICK && platform != Platform.VK_VIDEO) return
    val controller = companionController ?: return
    val tokenRepo = authTokenRepository ?: return
    oauthJob?.cancel()
    oauthJob = viewModelScope.launch {
        mutableTwitchOAuthState.value = TwitchOAuthUiState.RequestingCode
        val settings = uiState.value.settings
        val customClientId = when (platform) {
            Platform.KICK -> settings.kickOAuthClientId.trim()
            Platform.VK_VIDEO -> settings.vkIdOAuthClientId.trim()
            Platform.TWITCH -> ""
        }
        val effectiveClientId = OAuthBuiltinClients.resolveEffectiveClientId(platform, customClientId)
        if (effectiveClientId.isEmpty()) {
            ensureCompanionStartedForOAuth()
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(
                "Для ${platform.displayName} укажите Client-ID в QR-Компаньоне выше",
            )
            return@launch
        }
        val startedAtMs = System.currentTimeMillis()
        val session = withContext(Dispatchers.IO) {
            controller.startDirectPkceQrLogin(platform = platform, customClientId = customClientId)
        }.getOrElse { err ->
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(
                err.message ?: "Не удалось подготовить QR-вход для ${platform.displayName}",
            )
            return@launch
        }
        mutableTwitchOAuthState.value = TwitchOAuthUiState.WaitingForDirectQr(
            platform = platform,
            qrMatrix = session.qrMatrix,
            expiresAtEpochMs = session.expiresAtEpochMs,
        )
        val timeoutMs = (session.expiresAtEpochMs - System.currentTimeMillis()).coerceAtLeast(30_000L)
        val connectedToken = withTimeoutOrNull(timeoutMs) {
            tokenRepo.observeTokens().first { tokens ->
                val t = tokens[platform]
                t != null && t.token.isNotBlank() && t.updatedAtEpochMs >= startedAtMs
            }[platform]
        }
        if (connectedToken != null) {
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Connected(
                username = connectedToken.username.ifBlank { platform.displayName },
            )
            refreshCatalog()
        } else {
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(
                "Время ожидания входа в ${platform.displayName} истекло — попробуйте ещё раз",
            )
        }
    }
}

fun StreamHubViewModel.cancelTwitchQrLogin() {
    oauthJob?.cancel()
    oauthJob = null
    mutableTwitchOAuthState.value = TwitchOAuthUiState.Idle
}

fun StreamHubViewModel.disconnectTwitchAccount() {
    cancelTwitchQrLogin()
    disconnectPlatformAccount(Platform.TWITCH)
    mutableTwitchOAuthState.value = TwitchOAuthUiState.Idle
}

fun StreamHubViewModel.disconnectPlatformAccount(platform: Platform) {
    val tokenRepo = authTokenRepository ?: return
    viewModelScope.launch {
        tokenRepo.clearToken(platform)
        diagnostics?.record("${platform.shortBadge} account disconnected")
    }
}

fun StreamHubViewModel.ensureCompanionStartedForOAuth() {
    val controller = companionController ?: return
    if (!controller.state.value.isRunning) {
        viewModelScope.launch(Dispatchers.IO) {
            controller.start()
        }
    }
}

fun StreamHubViewModel.importTwitchFollowedChannels() {
    val authClient = twitchAuthClient ?: return
    val tokenRepo = authTokenRepository ?: return
    oauthJob?.cancel()
    oauthJob = viewModelScope.launch {
        val saved = tokenRepo.observeTokens().first()[Platform.TWITCH]
        if (saved == null || saved.token.isBlank()) {
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Error("Сначала войдите в Twitch")
            return@launch
        }
        val activeToken = authTokenRefresher?.refreshIfNeeded(saved)
            ?: refreshTwitchTokenIfNeeded(authClient, tokenRepo, saved)
        val validated = authClient.validateToken(activeToken.token).getOrElse { err ->
            mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(err.message ?: "Токен устарел — войдите заново")
            return@launch
        }
        mutableTwitchOAuthState.value = TwitchOAuthUiState.ImportingFollows(validated.login)
        val clientId = validated.clientId.ifBlank {
            activeToken.clientId.ifBlank { TwitchDeviceAuthClient.DEFAULT_DEVICE_CLIENT_ID }
        }
        authClient.fetchFollowedChannels(
            accessToken = activeToken.token,
            userId = validated.userId,
            clientId = clientId,
        ).fold(
            onSuccess = { followed ->
                if (followed.isNotEmpty()) {
                    favoritesRepository.addFavorites(followed)
                }
                mutableTwitchOAuthState.value = TwitchOAuthUiState.Connected(
                    username = validated.login,
                    importedCount = followed.size,
                )
                diagnostics?.record("Twitch OAuth imported ${followed.size} followed channels")
                refreshCatalog()
            },
            onFailure = { err ->
                mutableTwitchOAuthState.value = TwitchOAuthUiState.Error(
                    err.message ?: "Не удалось загрузить подписки Twitch",
                )
            },
        )
    }
}

private suspend fun StreamHubViewModel.completeTwitchOAuthLogin(
    authClient: TwitchDeviceAuthClient,
    tokenRepo: tv.streamhub.core.domain.repository.AuthTokenRepository,
    authorized: DeviceTokenPollResult.Authorized,
    fallbackClientId: String,
) {
    val validated = authClient.validateToken(authorized.accessToken).getOrNull()
    val login = validated?.login.orEmpty()
    val userId = validated?.userId.orEmpty()
    val clientId = validated?.clientId.orEmpty().ifBlank { fallbackClientId }
    val now = System.currentTimeMillis()
    tokenRepo.saveToken(
        PlatformAuthToken(
            platform = Platform.TWITCH,
            token = authorized.accessToken,
            username = login,
            updatedAtEpochMs = now,
            refreshToken = authorized.refreshToken,
            expiresAtEpochMs = now + authorized.expiresInSec * 1_000L,
            scopes = authorized.scopes,
            userId = userId,
            clientId = clientId,
        ),
    )
    diagnostics?.record("Twitch OAuth connected as @$login")
    if (userId.isBlank()) {
        mutableTwitchOAuthState.value = TwitchOAuthUiState.Connected(username = login.ifBlank { "Twitch" })
        return
    }
    mutableTwitchOAuthState.value = TwitchOAuthUiState.ImportingFollows(login)
    val followed = authClient.fetchFollowedChannels(
        accessToken = authorized.accessToken,
        userId = userId,
        clientId = clientId,
    ).getOrDefault(emptyList())
    if (followed.isNotEmpty()) {
        favoritesRepository.addFavorites(followed)
        refreshCatalog()
    }
    mutableTwitchOAuthState.value = TwitchOAuthUiState.Connected(
        username = login,
        importedCount = followed.size,
    )
}

private suspend fun refreshTwitchTokenIfNeeded(
    authClient: TwitchDeviceAuthClient,
    tokenRepo: tv.streamhub.core.domain.repository.AuthTokenRepository,
    current: PlatformAuthToken,
): PlatformAuthToken {
    val nearExpiry = current.expiresAtEpochMs > 0L &&
        System.currentTimeMillis() + 60_000L >= current.expiresAtEpochMs
    if (!nearExpiry || current.refreshToken.isBlank()) return current
    val clientId = current.clientId.ifBlank { TwitchDeviceAuthClient.DEFAULT_DEVICE_CLIENT_ID }
    val refreshed = authClient.refreshToken(current.refreshToken, clientId).getOrNull() ?: return current
    val merged = current.copy(
        token = refreshed.token,
        refreshToken = refreshed.refreshToken,
        expiresAtEpochMs = refreshed.expiresAtEpochMs,
        updatedAtEpochMs = refreshed.updatedAtEpochMs,
    )
    tokenRepo.saveToken(merged)
    return merged
}
