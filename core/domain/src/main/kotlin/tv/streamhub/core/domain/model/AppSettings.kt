package tv.streamhub.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class EmotePerformanceMode {
    ANIMATED,
    STATIC,
    DISABLED,
}

@Serializable
enum class PlayerBufferProfile {
    LOW_RAM_1_5GB,
    BALANCED,
    LOW_LATENCY,
}

@Serializable
enum class ChatDisplayMode {
    SIDEBAR,
    OVERLAY,
    FLOATING_OUTLINED,
    HIDDEN,
}

@Serializable
enum class DnsOverHttpsMode {
    SYSTEM,
    CLOUDFLARE,
    GOOGLE,
    QUAD9,
}

@Serializable
enum class AdBreakBehavior {
    OFF,
    DIM_10_PERCENT,
    MUTE,
    DIM_VIDEO_AND_MUTE,
    AUTO_SWITCH_MIRROR,
}

@Serializable
enum class VideoRenderSurfaceMode {
    AUTO,
    TEXTURE_VIEW,
    SURFACE_VIEW,
}

@Serializable
enum class PreferredVideoQuality {
    AUTO,
    MAX_AVAILABLE,
    CAP_2160P,
    CAP_1440P,
    CAP_1080P,
    CAP_720P,
}

@Serializable
enum class VideoCodecPreference {
    AUTO,
    PREFER_HEVC_AV1,
    H264_ONLY,
}

@Serializable
enum class HlsRelayScope {
    TWITCH_ONLY,
    ALL_PLATFORMS,
}

@Serializable
enum class ChatPanelPosition {
    RIGHT,
    LEFT,
}

@Serializable
enum class HomeSortMode {
    MIX,
    VIEWERS_DESC,
    FRESHEST,
}

@Serializable
data class AppSettings(
    val emotePerformanceMode: EmotePerformanceMode = EmotePerformanceMode.ANIMATED,
    val maxEmoteFps: Int = 24,
    val bufferProfile: PlayerBufferProfile = PlayerBufferProfile.BALANCED,
    val chatOverlayEnabled: Boolean = true,
    val chatDisplayMode: ChatDisplayMode = ChatDisplayMode.OVERLAY,
    val chatOverlayOpacity: Float = 0.72f,
    val chatFontScale: Float = 1.0f,
    val showStatsForNerds: Boolean = false,
    val autoFrameRateEnabled: Boolean = false,
    val tunneledPlaybackEnabled: Boolean = false,
    val audioBoostDb: Int = 0,
    val showClockOverlay: Boolean = false,
    val hideChatBots: Boolean = true,
    val hideChatCommands: Boolean = false,
    val dnsOverHttpsMode: DnsOverHttpsMode = DnsOverHttpsMode.SYSTEM,
    val adBreakBehavior: AdBreakBehavior = AdBreakBehavior.DIM_10_PERCENT,
    val customHlsRelayUrl: String = "",
    val preferredHomeLanguage: StreamLanguageFilter = StreamLanguageFilter.ALL,
    val preferredHomePlatform: Platform? = null,
    val twitchOAuthClientId: String = "",
    val kickOAuthClientId: String = "",
    val vkIdOAuthClientId: String = "",
    val spoilerFreeVodMode: Boolean = false,
    val activeProfileId: String = "default",
    val videoRenderSurfaceMode: VideoRenderSurfaceMode = VideoRenderSurfaceMode.AUTO,
    val preferredVideoQuality: PreferredVideoQuality = PreferredVideoQuality.AUTO,
    val videoCodecPreference: VideoCodecPreference = VideoCodecPreference.AUTO,
    val customHlsRelayScope: HlsRelayScope = HlsRelayScope.TWITCH_ONLY,
    val customHlsRelayEnabled: Boolean = true,
    val chatPosition: ChatPanelPosition = ChatPanelPosition.RIGHT,
    val chatWidthDp: Int = 380,
    val homeSortMode: HomeSortMode = HomeSortMode.MIX,
    val lastOtaCheckEpochMs: Long = 0L,
    val recentSearchQueries: List<String> = emptyList(),
    val pipOnHomeEnabled: Boolean = true,
    val floatingChatAutoFade: Boolean = true,
    val pinnedFavoriteKeys: Set<String> = emptySet(),
    val hudAutoHideSeconds: Int = DEFAULT_HUD_AUTO_HIDE_SECONDS,
) {
    companion object {
        const val DEFAULT_HUD_AUTO_HIDE_SECONDS = 5
        const val MAX_HUD_AUTO_HIDE_SECONDS = 60
        val HUD_AUTO_HIDE_OPTIONS: List<Int> = listOf(3, 5, 8, 12, 15, 30, 0)
    }
}
