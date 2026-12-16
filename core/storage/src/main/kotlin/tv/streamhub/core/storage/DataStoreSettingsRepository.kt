package tv.streamhub.core.storage

import android.app.ActivityManager
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.repository.SettingsRepository

private val Context.streamHubSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "streamhub_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

class DataStoreSettingsRepository(
    private val context: Context,
) : SettingsRepository {

    private val cachedDefaultSettings: AppSettings by lazy { computeDefaultSettings() }

    override fun observeSettings(): Flow<AppSettings> =
        context.streamHubSettingsDataStore.data
            .catch { error ->
                if (error is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw error
                }
            }
            .map { prefs ->
                mapPreferencesToSettings(prefs, cachedDefaultSettings)
            }

    override suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode) {
        context.streamHubSettingsDataStore.edit { it[KEY_EMOTE_MODE] = mode.name }
    }

    override suspend fun setBufferProfile(profile: PlayerBufferProfile) {
        context.streamHubSettingsDataStore.edit { it[KEY_BUFFER_PROFILE] = profile.name }
    }

    override suspend fun setChatOverlayEnabled(enabled: Boolean) {
        context.streamHubSettingsDataStore.edit { it[KEY_CHAT_OVERLAY] = enabled }
    }

    override suspend fun setChatDisplayMode(mode: ChatDisplayMode) {
        context.streamHubSettingsDataStore.edit {
            it[KEY_CHAT_DISPLAY_MODE] = mode.name
            it[KEY_CHAT_OVERLAY] = mode != ChatDisplayMode.HIDDEN
        }
    }

    override suspend fun setChatOverlayOpacity(opacity: Float) {
        context.streamHubSettingsDataStore.edit { it[KEY_CHAT_OPACITY] = opacity.coerceIn(0.2f, 0.95f) }
    }

    override suspend fun setChatFontScale(scale: Float) {
        context.streamHubSettingsDataStore.edit { it[KEY_CHAT_FONT_SCALE] = scale.coerceIn(0.8f, 1.5f) }
    }

    override suspend fun setShowStatsForNerds(enabled: Boolean) {
        context.streamHubSettingsDataStore.edit { it[KEY_STATS_FOR_NERDS] = enabled }
    }

    override suspend fun setAutoFrameRateEnabled(enabled: Boolean) {
        context.streamHubSettingsDataStore.edit { it[KEY_AUTO_FRAME_RATE] = enabled }
    }

    override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
        context.streamHubSettingsDataStore.edit { prefs ->
            val current = mapPreferencesToSettings(prefs, cachedDefaultSettings)
            writeSettingsToPreferences(prefs, transform(current))
        }
    }

    private fun computeDefaultSettings(): AppSettings {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = if (activityManager != null) {
            val memInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memInfo)
            isLowRamDevice(activityManager.isLowRamDevice, memInfo.totalMem)
        } else {
            false
        }
        return AppSettings(
            emotePerformanceMode = if (isLowRam) {
                EmotePerformanceMode.STATIC
            } else {
                EmotePerformanceMode.ANIMATED
            },
            bufferProfile = if (isLowRam) {
                PlayerBufferProfile.LOW_RAM_1_5GB
            } else {
                PlayerBufferProfile.BALANCED
            },
        )
    }

    internal companion object {
        const val LOW_RAM_THRESHOLD_BYTES = 1_650_000_000L
        const val MAX_AUDIO_BOOST_DB = 12
        const val MIN_CHAT_WIDTH_DP = 240
        const val MAX_CHAT_WIDTH_DP = 600
        const val MAX_RECENT_SEARCH_QUERIES = 10

        val KEY_EMOTE_MODE = stringPreferencesKey("emote_mode")
        val KEY_MAX_EMOTE_FPS = intPreferencesKey("max_emote_fps")
        val KEY_BUFFER_PROFILE = stringPreferencesKey("buffer_profile")
        val KEY_CHAT_OVERLAY = booleanPreferencesKey("chat_overlay")
        val KEY_CHAT_DISPLAY_MODE = stringPreferencesKey("chat_display_mode")
        val KEY_CHAT_OPACITY = floatPreferencesKey("chat_opacity")
        val KEY_CHAT_FONT_SCALE = floatPreferencesKey("chat_font_scale")
        val KEY_STATS_FOR_NERDS = booleanPreferencesKey("stats_for_nerds")
        val KEY_AUTO_FRAME_RATE = booleanPreferencesKey("auto_frame_rate")
        val KEY_TUNNELED_PLAYBACK = booleanPreferencesKey("tunneled_playback")
        val KEY_AUDIO_BOOST_DB = intPreferencesKey("audio_boost_db")
        val KEY_SHOW_CLOCK = booleanPreferencesKey("show_clock_overlay")
        val KEY_HIDE_CHAT_BOTS = booleanPreferencesKey("hide_chat_bots")
        val KEY_HIDE_CHAT_COMMANDS = booleanPreferencesKey("hide_chat_commands")
        val KEY_DOH_MODE = stringPreferencesKey("doh_mode")
        val KEY_AD_BREAK_BEHAVIOR = stringPreferencesKey("ad_break_behavior")
        val KEY_CUSTOM_HLS_RELAY_URL = stringPreferencesKey("custom_hls_relay_url")
        val KEY_HOME_LANGUAGE = stringPreferencesKey("home_language")
        val KEY_HOME_PLATFORM = stringPreferencesKey("home_platform")
        val KEY_TWITCH_OAUTH_CLIENT_ID = stringPreferencesKey("twitch_oauth_client_id")
        val KEY_KICK_OAUTH_CLIENT_ID = stringPreferencesKey("kick_oauth_client_id")
        val KEY_VK_ID_OAUTH_CLIENT_ID = stringPreferencesKey("vk_id_oauth_client_id")
        val KEY_SPOILER_FREE_VOD = booleanPreferencesKey("spoiler_free_vod_mode")
        val KEY_ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
        val KEY_VIDEO_RENDER_SURFACE = stringPreferencesKey("video_render_surface_mode")
        val KEY_PREFERRED_VIDEO_QUALITY = stringPreferencesKey("preferred_video_quality")
        val KEY_VIDEO_CODEC_PREFERENCE = stringPreferencesKey("video_codec_preference")
        val KEY_CUSTOM_HLS_RELAY_SCOPE = stringPreferencesKey("custom_hls_relay_scope")
        val KEY_CUSTOM_HLS_RELAY_ENABLED = booleanPreferencesKey("custom_hls_relay_enabled")
        val KEY_CHAT_POSITION = stringPreferencesKey("chat_position")
        val KEY_CHAT_WIDTH_DP = intPreferencesKey("chat_width_dp")
        val KEY_HOME_SORT_MODE = stringPreferencesKey("home_sort_mode")
        val KEY_LAST_OTA_CHECK_EPOCH_MS = longPreferencesKey("last_ota_check_epoch_ms")
        val KEY_RECENT_SEARCH_QUERIES = stringPreferencesKey("recent_search_queries")
        val KEY_PIP_ON_HOME_ENABLED = booleanPreferencesKey("pip_on_home_enabled")
        val KEY_FLOATING_CHAT_AUTO_FADE = booleanPreferencesKey("floating_chat_auto_fade")
        val KEY_PINNED_FAVORITE_KEYS = stringPreferencesKey("pinned_favorite_keys")
        val KEY_HUD_AUTO_HIDE_SECONDS = intPreferencesKey("hud_auto_hide_seconds")

        internal fun isLowRamDevice(activityManagerLowRamFlag: Boolean, totalMemBytes: Long): Boolean =
            activityManagerLowRamFlag || totalMemBytes <= LOW_RAM_THRESHOLD_BYTES

        internal fun mapPreferencesToSettings(
            prefs: Preferences,
            defaults: AppSettings = AppSettings(),
        ): AppSettings = readSettingsFromPreferences(prefs, defaults)

        internal fun writeSettingsToPreferences(prefs: MutablePreferences, settings: AppSettings) {
            writeAllSettingsToPreferences(prefs, settings)
        }

        internal fun encodePinnedFavoriteKeys(keys: Set<String>): String =
            keys.asSequence()
                .map { it.replace('\n', ' ').replace('\r', ' ').replace(',', ' ').trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(",")

        internal fun decodePinnedFavoriteKeys(encoded: String): Set<String> =
            if (encoded.isBlank()) {
                emptySet()
            } else {
                encoded.splitToSequence(',', '\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
            }

        internal fun encodeRecentSearchQueries(queries: List<String>): String =
            queries.asSequence()
                .map { it.replace('\n', ' ').replace('\r', ' ').trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(MAX_RECENT_SEARCH_QUERIES)
                .joinToString("\n")

        internal fun decodeRecentSearchQueries(encoded: String): List<String> =
            if (encoded.isBlank()) {
                emptyList()
            } else {
                encoded.splitToSequence('\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .take(MAX_RECENT_SEARCH_QUERIES)
                    .toList()
            }
    }
}

private fun readSettingsFromPreferences(
    prefs: Preferences,
    defaults: AppSettings,
): AppSettings =
    applyExtendedSettings(
        base = applyFeatureSettings(
            base = AppSettings(
                emotePerformanceMode = prefs.readEnumOrDefault(
                    DataStoreSettingsRepository.KEY_EMOTE_MODE,
                    defaults.emotePerformanceMode,
                ),
                maxEmoteFps = prefs[DataStoreSettingsRepository.KEY_MAX_EMOTE_FPS] ?: defaults.maxEmoteFps,
                bufferProfile = prefs.readEnumOrDefault(
                    DataStoreSettingsRepository.KEY_BUFFER_PROFILE,
                    defaults.bufferProfile,
                ),
                chatOverlayEnabled = prefs[DataStoreSettingsRepository.KEY_CHAT_OVERLAY] ?: defaults.chatOverlayEnabled,
                chatDisplayMode = prefs.readEnumOrDefault(
                    DataStoreSettingsRepository.KEY_CHAT_DISPLAY_MODE,
                    defaults.chatDisplayMode,
                ),
                chatOverlayOpacity = prefs[DataStoreSettingsRepository.KEY_CHAT_OPACITY] ?: defaults.chatOverlayOpacity,
                chatFontScale = prefs[DataStoreSettingsRepository.KEY_CHAT_FONT_SCALE] ?: defaults.chatFontScale,
                showStatsForNerds = prefs[DataStoreSettingsRepository.KEY_STATS_FOR_NERDS]
                    ?: defaults.showStatsForNerds,
                autoFrameRateEnabled = prefs[DataStoreSettingsRepository.KEY_AUTO_FRAME_RATE]
                    ?: defaults.autoFrameRateEnabled,
                tunneledPlaybackEnabled = prefs[DataStoreSettingsRepository.KEY_TUNNELED_PLAYBACK]
                    ?: defaults.tunneledPlaybackEnabled,
                audioBoostDb = (prefs[DataStoreSettingsRepository.KEY_AUDIO_BOOST_DB] ?: defaults.audioBoostDb)
                    .coerceIn(0, DataStoreSettingsRepository.MAX_AUDIO_BOOST_DB),
            ),
            prefs = prefs,
            defaults = defaults,
        ),
        prefs = prefs,
        defaults = defaults,
    )

private fun applyFeatureSettings(
    base: AppSettings,
    prefs: Preferences,
    defaults: AppSettings,
): AppSettings = base.copy(
    showClockOverlay = prefs[DataStoreSettingsRepository.KEY_SHOW_CLOCK] ?: defaults.showClockOverlay,
    hideChatBots = prefs[DataStoreSettingsRepository.KEY_HIDE_CHAT_BOTS] ?: defaults.hideChatBots,
    hideChatCommands = prefs[DataStoreSettingsRepository.KEY_HIDE_CHAT_COMMANDS] ?: defaults.hideChatCommands,
    dnsOverHttpsMode = prefs.readEnumOrDefault(DataStoreSettingsRepository.KEY_DOH_MODE, defaults.dnsOverHttpsMode),
    adBreakBehavior = prefs.readEnumOrDefault(
        DataStoreSettingsRepository.KEY_AD_BREAK_BEHAVIOR,
        defaults.adBreakBehavior,
    ),
    customHlsRelayUrl = prefs[DataStoreSettingsRepository.KEY_CUSTOM_HLS_RELAY_URL] ?: defaults.customHlsRelayUrl,
    preferredHomeLanguage = prefs.readEnumOrDefault(
        DataStoreSettingsRepository.KEY_HOME_LANGUAGE,
        defaults.preferredHomeLanguage,
    ),
    preferredHomePlatform = prefs[DataStoreSettingsRepository.KEY_HOME_PLATFORM]?.let { raw ->
        runCatching { Platform.valueOf(raw) }.getOrNull()
    } ?: defaults.preferredHomePlatform,
    twitchOAuthClientId = prefs[DataStoreSettingsRepository.KEY_TWITCH_OAUTH_CLIENT_ID] ?: defaults.twitchOAuthClientId,
    kickOAuthClientId = prefs[DataStoreSettingsRepository.KEY_KICK_OAUTH_CLIENT_ID] ?: defaults.kickOAuthClientId,
    vkIdOAuthClientId = prefs[DataStoreSettingsRepository.KEY_VK_ID_OAUTH_CLIENT_ID] ?: defaults.vkIdOAuthClientId,
    spoilerFreeVodMode = prefs[DataStoreSettingsRepository.KEY_SPOILER_FREE_VOD] ?: defaults.spoilerFreeVodMode,
    activeProfileId = prefs[DataStoreSettingsRepository.KEY_ACTIVE_PROFILE_ID]?.takeIf { it.isNotBlank() }
        ?: defaults.activeProfileId,
    videoRenderSurfaceMode = prefs.readEnumOrDefault(
        DataStoreSettingsRepository.KEY_VIDEO_RENDER_SURFACE,
        defaults.videoRenderSurfaceMode,
    ),
)

private fun applyExtendedSettings(
    base: AppSettings,
    prefs: Preferences,
    defaults: AppSettings,
): AppSettings = base.copy(
    preferredVideoQuality = prefs.readEnumOrDefault(
        DataStoreSettingsRepository.KEY_PREFERRED_VIDEO_QUALITY,
        defaults.preferredVideoQuality,
    ),
    videoCodecPreference = prefs.readEnumOrDefault(
        DataStoreSettingsRepository.KEY_VIDEO_CODEC_PREFERENCE,
        defaults.videoCodecPreference,
    ),
    customHlsRelayScope = prefs.readEnumOrDefault(
        DataStoreSettingsRepository.KEY_CUSTOM_HLS_RELAY_SCOPE,
        defaults.customHlsRelayScope,
    ),
    customHlsRelayEnabled = prefs[DataStoreSettingsRepository.KEY_CUSTOM_HLS_RELAY_ENABLED]
        ?: defaults.customHlsRelayEnabled,
    chatPosition = prefs.readEnumOrDefault(DataStoreSettingsRepository.KEY_CHAT_POSITION, defaults.chatPosition),
    chatWidthDp = (prefs[DataStoreSettingsRepository.KEY_CHAT_WIDTH_DP] ?: defaults.chatWidthDp)
        .coerceIn(DataStoreSettingsRepository.MIN_CHAT_WIDTH_DP, DataStoreSettingsRepository.MAX_CHAT_WIDTH_DP),
    homeSortMode = prefs.readEnumOrDefault(DataStoreSettingsRepository.KEY_HOME_SORT_MODE, defaults.homeSortMode),
    lastOtaCheckEpochMs = (prefs[DataStoreSettingsRepository.KEY_LAST_OTA_CHECK_EPOCH_MS]
        ?: defaults.lastOtaCheckEpochMs).coerceAtLeast(0L),
    recentSearchQueries = prefs[DataStoreSettingsRepository.KEY_RECENT_SEARCH_QUERIES]
        ?.let(DataStoreSettingsRepository::decodeRecentSearchQueries)
        ?: defaults.recentSearchQueries,
    pipOnHomeEnabled = prefs[DataStoreSettingsRepository.KEY_PIP_ON_HOME_ENABLED] ?: defaults.pipOnHomeEnabled,
    floatingChatAutoFade = prefs[DataStoreSettingsRepository.KEY_FLOATING_CHAT_AUTO_FADE]
        ?: defaults.floatingChatAutoFade,
    pinnedFavoriteKeys = prefs[DataStoreSettingsRepository.KEY_PINNED_FAVORITE_KEYS]
        ?.let(DataStoreSettingsRepository::decodePinnedFavoriteKeys)
        ?: defaults.pinnedFavoriteKeys,
    hudAutoHideSeconds = (prefs[DataStoreSettingsRepository.KEY_HUD_AUTO_HIDE_SECONDS]
        ?: defaults.hudAutoHideSeconds).coerceIn(0, AppSettings.MAX_HUD_AUTO_HIDE_SECONDS),
)

private inline fun <reified T : Enum<T>> Preferences.readEnumOrDefault(
    key: Preferences.Key<String>,
    fallback: T,
): T = this[key]?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: fallback

private fun writeAllSettingsToPreferences(prefs: MutablePreferences, settings: AppSettings) {
    prefs[DataStoreSettingsRepository.KEY_EMOTE_MODE] = settings.emotePerformanceMode.name
    prefs[DataStoreSettingsRepository.KEY_MAX_EMOTE_FPS] = settings.maxEmoteFps
    prefs[DataStoreSettingsRepository.KEY_BUFFER_PROFILE] = settings.bufferProfile.name
    prefs[DataStoreSettingsRepository.KEY_CHAT_DISPLAY_MODE] = settings.chatDisplayMode.name
    prefs[DataStoreSettingsRepository.KEY_CHAT_OVERLAY] = settings.chatDisplayMode != ChatDisplayMode.HIDDEN
    prefs[DataStoreSettingsRepository.KEY_CHAT_OPACITY] = settings.chatOverlayOpacity.coerceIn(0.2f, 0.95f)
    prefs[DataStoreSettingsRepository.KEY_CHAT_FONT_SCALE] = settings.chatFontScale.coerceIn(0.8f, 1.5f)
    prefs[DataStoreSettingsRepository.KEY_STATS_FOR_NERDS] = settings.showStatsForNerds
    prefs[DataStoreSettingsRepository.KEY_AUTO_FRAME_RATE] = settings.autoFrameRateEnabled
    prefs[DataStoreSettingsRepository.KEY_TUNNELED_PLAYBACK] = settings.tunneledPlaybackEnabled
    prefs[DataStoreSettingsRepository.KEY_AUDIO_BOOST_DB] =
        settings.audioBoostDb.coerceIn(0, DataStoreSettingsRepository.MAX_AUDIO_BOOST_DB)
    prefs[DataStoreSettingsRepository.KEY_SHOW_CLOCK] = settings.showClockOverlay
    prefs[DataStoreSettingsRepository.KEY_HIDE_CHAT_BOTS] = settings.hideChatBots
    prefs[DataStoreSettingsRepository.KEY_HIDE_CHAT_COMMANDS] = settings.hideChatCommands
    prefs[DataStoreSettingsRepository.KEY_DOH_MODE] = settings.dnsOverHttpsMode.name
    prefs[DataStoreSettingsRepository.KEY_AD_BREAK_BEHAVIOR] = settings.adBreakBehavior.name
    prefs[DataStoreSettingsRepository.KEY_CUSTOM_HLS_RELAY_URL] = settings.customHlsRelayUrl.trim()
    prefs[DataStoreSettingsRepository.KEY_HOME_LANGUAGE] = settings.preferredHomeLanguage.name
    val platformName = settings.preferredHomePlatform?.name
    if (platformName != null) {
        prefs[DataStoreSettingsRepository.KEY_HOME_PLATFORM] = platformName
    } else {
        prefs.remove(DataStoreSettingsRepository.KEY_HOME_PLATFORM)
    }
    prefs[DataStoreSettingsRepository.KEY_TWITCH_OAUTH_CLIENT_ID] = settings.twitchOAuthClientId.trim()
    prefs[DataStoreSettingsRepository.KEY_KICK_OAUTH_CLIENT_ID] = settings.kickOAuthClientId.trim()
    prefs[DataStoreSettingsRepository.KEY_VK_ID_OAUTH_CLIENT_ID] = settings.vkIdOAuthClientId.trim()
    prefs[DataStoreSettingsRepository.KEY_SPOILER_FREE_VOD] = settings.spoilerFreeVodMode
    prefs[DataStoreSettingsRepository.KEY_ACTIVE_PROFILE_ID] = settings.activeProfileId.trim().ifEmpty { "default" }
    prefs[DataStoreSettingsRepository.KEY_VIDEO_RENDER_SURFACE] = settings.videoRenderSurfaceMode.name
    writeExtendedSettingsToPreferences(prefs, settings)
}

private fun writeExtendedSettingsToPreferences(prefs: MutablePreferences, settings: AppSettings) {
    prefs[DataStoreSettingsRepository.KEY_PREFERRED_VIDEO_QUALITY] = settings.preferredVideoQuality.name
    prefs[DataStoreSettingsRepository.KEY_VIDEO_CODEC_PREFERENCE] = settings.videoCodecPreference.name
    prefs[DataStoreSettingsRepository.KEY_CUSTOM_HLS_RELAY_SCOPE] = settings.customHlsRelayScope.name
    prefs[DataStoreSettingsRepository.KEY_CUSTOM_HLS_RELAY_ENABLED] = settings.customHlsRelayEnabled
    prefs[DataStoreSettingsRepository.KEY_CHAT_POSITION] = settings.chatPosition.name
    prefs[DataStoreSettingsRepository.KEY_CHAT_WIDTH_DP] = settings.chatWidthDp.coerceIn(
        DataStoreSettingsRepository.MIN_CHAT_WIDTH_DP,
        DataStoreSettingsRepository.MAX_CHAT_WIDTH_DP,
    )
    prefs[DataStoreSettingsRepository.KEY_HOME_SORT_MODE] = settings.homeSortMode.name
    prefs[DataStoreSettingsRepository.KEY_LAST_OTA_CHECK_EPOCH_MS] = settings.lastOtaCheckEpochMs.coerceAtLeast(0L)
    prefs[DataStoreSettingsRepository.KEY_RECENT_SEARCH_QUERIES] =
        DataStoreSettingsRepository.encodeRecentSearchQueries(settings.recentSearchQueries)
    prefs[DataStoreSettingsRepository.KEY_HUD_AUTO_HIDE_SECONDS] =
        settings.hudAutoHideSeconds.coerceIn(0, AppSettings.MAX_HUD_AUTO_HIDE_SECONDS)
    prefs[DataStoreSettingsRepository.KEY_PIP_ON_HOME_ENABLED] = settings.pipOnHomeEnabled
    prefs[DataStoreSettingsRepository.KEY_FLOATING_CHAT_AUTO_FADE] = settings.floatingChatAutoFade
    prefs[DataStoreSettingsRepository.KEY_PINNED_FAVORITE_KEYS] =
        DataStoreSettingsRepository.encodePinnedFavoriteKeys(settings.pinnedFavoriteKeys)
}
