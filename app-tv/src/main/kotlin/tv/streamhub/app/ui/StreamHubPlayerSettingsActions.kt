package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import tv.streamhub.core.domain.model.ChatPanelPosition
import tv.streamhub.core.domain.model.HlsRelayScope
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PreferredVideoQuality
import tv.streamhub.core.domain.model.VideoCodecPreference
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode
import tv.streamhub.core.network.AppVersionConstants
import tv.streamhub.core.network.CustomHlsRelayResolver
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

private val CHAT_WIDTH_PRESETS_DP = listOf(300, 380, 440)
private const val RELAY_TEST_TIMEOUT_SEC = 6L
private const val RELAY_TEST_MAX_BYTES = 128 * 1024
private const val SILENT_OTA_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1_000L

internal fun StreamHubViewModel.maybeRunSilentOtaCheck(
    initialSettings: tv.streamhub.core.domain.model.AppSettings?,
) {
    val updater = otaUpdater ?: return
    if (silentOtaTriggered) return
    silentOtaTriggered = true
    val now = System.currentTimeMillis()
    val lastCheck = initialSettings?.lastOtaCheckEpochMs ?: 0L
    if (lastCheck > 0L && now - lastCheck < SILENT_OTA_CHECK_INTERVAL_MS) return
    viewModelScope.launch {
        runCatching { updater.cleanupStaleApkFiles() }
        val result = updater.checkForUpdates().getOrNull()
        runCatching { settingsRepository.updateSettings { it.copy(lastOtaCheckEpochMs = now) } }
        if (result != null && mutableOtaState.value is tv.streamhub.app.system.OtaUpdateUiState.Idle) {
            mutableOtaState.value = tv.streamhub.app.system.OtaUpdateUiState.Available(result)
        }
    }
}

fun StreamHubViewModel.toggleTunneledPlayback() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(tunneledPlaybackEnabled = !current.tunneledPlaybackEnabled)
        }
    }
}

fun StreamHubViewModel.togglePipOnHome() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(pipOnHomeEnabled = !current.pipOnHomeEnabled)
        }
    }
}

fun StreamHubViewModel.cycleHudAutoHideSeconds() {
    val options = tv.streamhub.core.domain.model.AppSettings.HUD_AUTO_HIDE_OPTIONS
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val idx = options.indexOf(current.hudAutoHideSeconds)
            val next = options[(idx + 1) % options.size]
            current.copy(hudAutoHideSeconds = next)
        }
    }
}

fun StreamHubViewModel.toggleFloatingChatAutoFade() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(floatingChatAutoFade = !current.floatingChatAutoFade)
        }
    }
}

fun StreamHubViewModel.cycleVideoRenderSurfaceMode() {
    val modes = VideoRenderSurfaceMode.entries
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = modes[(current.videoRenderSurfaceMode.ordinal + 1) % modes.size]
            current.copy(videoRenderSurfaceMode = next)
        }
    }
}

fun StreamHubViewModel.cyclePreferredVideoQuality() {
    val values = PreferredVideoQuality.entries
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = values[(current.preferredVideoQuality.ordinal + 1) % values.size]
            current.copy(preferredVideoQuality = next)
        }
    }
}

fun StreamHubViewModel.cycleVideoCodecPreference() {
    val values = VideoCodecPreference.entries
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = values[(current.videoCodecPreference.ordinal + 1) % values.size]
            current.copy(videoCodecPreference = next)
        }
    }
}

fun StreamHubViewModel.cycleChatPosition() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = if (current.chatPosition == ChatPanelPosition.RIGHT) {
                ChatPanelPosition.LEFT
            } else {
                ChatPanelPosition.RIGHT
            }
            current.copy(chatPosition = next)
        }
    }
}

fun StreamHubViewModel.cycleChatWidthDp() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val idx = CHAT_WIDTH_PRESETS_DP.indexOf(current.chatWidthDp)
            val next = CHAT_WIDTH_PRESETS_DP[(idx + 1) % CHAT_WIDTH_PRESETS_DP.size]
            current.copy(chatWidthDp = next)
        }
    }
}

fun StreamHubViewModel.cycleCustomHlsRelayState() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            when {
                !current.customHlsRelayEnabled -> current.copy(
                    customHlsRelayEnabled = true,
                    customHlsRelayScope = HlsRelayScope.TWITCH_ONLY,
                )
                current.customHlsRelayScope == HlsRelayScope.TWITCH_ONLY -> current.copy(
                    customHlsRelayEnabled = true,
                    customHlsRelayScope = HlsRelayScope.ALL_PLATFORMS,
                )
                else -> current.copy(customHlsRelayEnabled = false)
            }
        }
    }
}

fun StreamHubViewModel.testCustomHlsRelayConnection() {
    val settings = uiState.value.settings
    val template = settings.customHlsRelayUrl.trim()
    val testSlug = catalogState.value.liveStreams
        .firstOrNull { it.channel.platform == Platform.TWITCH }
        ?.channel?.canonicalId
        ?: "twitch"
    val source = CustomHlsRelayResolver.buildRelayPlaybackSource(
        rawTemplate = template,
        platform = Platform.TWITCH,
        channelSlug = testSlug,
        scope = HlsRelayScope.ALL_PLATFORMS,
        enabled = true,
    )
    if (source == null) {
        mutableRelayTestStatus.value = "⚠ Некорректный URL шаблона Relay (нужен HTTPS или LAN HTTP)"
        return
    }
    val client = httpClient
    if (client == null) {
        mutableRelayTestStatus.value = "✓ Шаблон валиден (${source.url.take(48)})"
        return
    }
    relayTestJob?.cancel()
    relayTestJob = viewModelScope.launch {
        mutableRelayTestStatus.value = "Проверка HLS Relay ($testSlug)..."
        val resultText = withContext(Dispatchers.IO) {
            val probeClient = client.newBuilder()
                .connectTimeout(RELAY_TEST_TIMEOUT_SEC, TimeUnit.SECONDS)
                .readTimeout(RELAY_TEST_TIMEOUT_SEC, TimeUnit.SECONDS)
                .build()
            val startMs = System.currentTimeMillis()
            val req = Request.Builder()
                .url(source.url)
                .header("User-Agent", AppVersionConstants.USER_AGENT)
                .get()
                .build()
            runCatching {
                probeClient.newCall(req).executeAsync().use { resp ->
                    val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    val body = resp.body?.readBoundedUtf8(RELAY_TEST_MAX_BYTES).orEmpty()
                    when {
                        !resp.isSuccessful -> "⚠ Relay вернул HTTP ${resp.code} (${latencyMs} мс)"
                        "#EXTM3U" in body -> "✓ Relay отвечает: HTTP 200 • HLS OK • ${latencyMs} мс"
                        else -> "⚠ HTTP 200 (${latencyMs} мс), но ответ не содержит #EXTM3U"
                    }
                }
            }.getOrElse { err ->
                "⚠ Ошибка подключения к Relay: ${err.localizedMessage ?: "таймаут"}"
            }
        }
        mutableRelayTestStatus.value = resultText
    }
}
