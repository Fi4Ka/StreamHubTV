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
    HIDDEN,
}

@Serializable
enum class DnsOverHttpsMode {
    SYSTEM,
    CLOUDFLARE,
    GOOGLE,
}

@Serializable
enum class AdBreakBehavior {
    OFF,
    DIM_10_PERCENT,
    MUTE,
}

@Serializable
enum class VideoRenderSurfaceMode {
    AUTO,
    TEXTURE_VIEW,
    SURFACE_VIEW,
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
)
