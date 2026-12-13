package tv.streamhub.core.player

import android.os.Build
import java.util.Locale
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode

/**
 * Selects between TextureView and SurfaceView for ExoPlayer video rendering.
 *
 * On Android 6-9 (API 23-28) and Amlogic/SberBox hardware compositors, embedding a SurfaceView
 * inside Jetpack Compose frequently fails window hole-punching (audio plays over a gray/black
 * screen). TextureView renders directly in the Compose/View GL pipeline and eliminates that bug.
 */
object VideoSurfaceResolver {
    private const val ANDROID_9_API_LEVEL = 28

    private val COMPATIBILITY_TOKENS = listOf(
        "sber",
        "salyut",
        "amlogic",
        "meson",
        "g12a",
        "g12b",
        "sm1",
        "sc2",
        "s905",
        "rk322",
        "rk3328",
        "h616",
        "h313",
        "sun50iw",
    )

    fun currentDeviceFingerprint(): String = listOf(
        Build.MANUFACTURER,
        Build.BRAND,
        Build.MODEL,
        Build.DEVICE,
        Build.HARDWARE,
        Build.BOARD,
        Build.PRODUCT,
    ).joinToString(" ")

    fun shouldUseTextureView(
        mode: VideoRenderSurfaceMode,
        sdkInt: Int = Build.VERSION.SDK_INT,
        deviceFingerprint: String = currentDeviceFingerprint(),
        tunneledPlaybackEnabled: Boolean = false,
    ): Boolean = when (mode) {
        VideoRenderSurfaceMode.TEXTURE_VIEW -> true
        VideoRenderSurfaceMode.SURFACE_VIEW -> false
        VideoRenderSurfaceMode.AUTO -> {
            val normalized = deviceFingerprint.lowercase(Locale.ROOT)
            val isLegacyComposeSurfaceApi = sdkInt <= ANDROID_9_API_LEVEL
            val isKnownCompatibilitySoc = COMPATIBILITY_TOKENS.any { token -> token in normalized }
            when {
                isLegacyComposeSurfaceApi -> true
                tunneledPlaybackEnabled -> false
                else -> isKnownCompatibilitySoc
            }
        }
    }
}
