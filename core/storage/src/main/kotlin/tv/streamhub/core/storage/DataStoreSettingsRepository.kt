package tv.streamhub.core.storage

import android.app.ActivityManager
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.repository.SettingsRepository

private val Context.streamHubSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "streamhub_settings",
)

class DataStoreSettingsRepository(
    private val context: Context,
) : SettingsRepository {

    override fun observeSettings(): Flow<AppSettings> =
        context.streamHubSettingsDataStore.data.map { prefs ->
            val defaults = defaultSettings()
            AppSettings(
                emotePerformanceMode = prefs[KEY_EMOTE_MODE]
                    ?.let { runCatching { EmotePerformanceMode.valueOf(it) }.getOrNull() }
                    ?: defaults.emotePerformanceMode,
                maxEmoteFps = prefs[KEY_MAX_EMOTE_FPS] ?: defaults.maxEmoteFps,
                bufferProfile = prefs[KEY_BUFFER_PROFILE]
                    ?.let { runCatching { PlayerBufferProfile.valueOf(it) }.getOrNull() }
                    ?: defaults.bufferProfile,
                chatOverlayEnabled = prefs[KEY_CHAT_OVERLAY] ?: defaults.chatOverlayEnabled,
                chatDisplayMode = prefs[KEY_CHAT_DISPLAY_MODE]
                    ?.let { runCatching { ChatDisplayMode.valueOf(it) }.getOrNull() }
                    ?: defaults.chatDisplayMode,
                chatOverlayOpacity = prefs[KEY_CHAT_OPACITY] ?: defaults.chatOverlayOpacity,
                chatFontScale = prefs[KEY_CHAT_FONT_SCALE] ?: defaults.chatFontScale,
                showStatsForNerds = prefs[KEY_STATS_FOR_NERDS] ?: defaults.showStatsForNerds,
                autoFrameRateEnabled = prefs[KEY_AUTO_FRAME_RATE] ?: defaults.autoFrameRateEnabled,
            )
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

    override suspend fun updateSettings(settings: AppSettings) {
        context.streamHubSettingsDataStore.edit { prefs ->
            prefs[KEY_EMOTE_MODE] = settings.emotePerformanceMode.name
            prefs[KEY_MAX_EMOTE_FPS] = settings.maxEmoteFps
            prefs[KEY_BUFFER_PROFILE] = settings.bufferProfile.name
            prefs[KEY_CHAT_DISPLAY_MODE] = settings.chatDisplayMode.name
            prefs[KEY_CHAT_OVERLAY] = settings.chatDisplayMode != ChatDisplayMode.HIDDEN
            prefs[KEY_CHAT_OPACITY] = settings.chatOverlayOpacity.coerceIn(0.2f, 0.95f)
            prefs[KEY_CHAT_FONT_SCALE] = settings.chatFontScale.coerceIn(0.8f, 1.5f)
            prefs[KEY_STATS_FOR_NERDS] = settings.showStatsForNerds
            prefs[KEY_AUTO_FRAME_RATE] = settings.autoFrameRateEnabled
        }
    }

    private fun defaultSettings(): AppSettings {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = if (activityManager != null) {
            val memInfo = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(memInfo)
            activityManager.isLowRamDevice || memInfo.totalMem <= LOW_RAM_THRESHOLD_BYTES
        } else {
            false
        }
        return AppSettings(
            bufferProfile = if (isLowRam) {
                PlayerBufferProfile.LOW_RAM_1_5GB
            } else {
                PlayerBufferProfile.BALANCED
            },
        )
    }

    private companion object {
        const val LOW_RAM_THRESHOLD_BYTES = 2_350_000_000L
        val KEY_EMOTE_MODE = stringPreferencesKey("emote_mode")
        val KEY_MAX_EMOTE_FPS = intPreferencesKey("max_emote_fps")
        val KEY_BUFFER_PROFILE = stringPreferencesKey("buffer_profile")
        val KEY_CHAT_OVERLAY = booleanPreferencesKey("chat_overlay")
        val KEY_CHAT_DISPLAY_MODE = stringPreferencesKey("chat_display_mode")
        val KEY_CHAT_OPACITY = floatPreferencesKey("chat_opacity")
        val KEY_CHAT_FONT_SCALE = floatPreferencesKey("chat_font_scale")
        val KEY_STATS_FOR_NERDS = booleanPreferencesKey("stats_for_nerds")
        val KEY_AUTO_FRAME_RATE = booleanPreferencesKey("auto_frame_rate")
    }
}
