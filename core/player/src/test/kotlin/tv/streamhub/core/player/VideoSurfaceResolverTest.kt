package tv.streamhub.core.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode

class VideoSurfaceResolverTest {

    @Test
    fun `AUTO uses TextureView on Android 9 and below including SberBox Top`() {
        assertTrue(
            VideoSurfaceResolver.shouldUseTextureView(
                mode = VideoRenderSurfaceMode.AUTO,
                sdkInt = 28,
                deviceFingerprint = "Sber SberBox Top g12a amlogic",
            ),
        )
        assertTrue(
            VideoSurfaceResolver.shouldUseTextureView(
                mode = VideoRenderSurfaceMode.AUTO,
                sdkInt = 28,
                deviceFingerprint = "Xiaomi MiBoxS once",
            ),
        )
    }

    @Test
    fun `AUTO uses TextureView on Amlogic, Rockchip, Allwinner, and Sber devices even on Android 10+`() {
        val compatibilityFingerprints = listOf(
            "Sber Salyut SberBox2 meson",
            "Rockchip TVBox rk322x",
            "H96Max rk3328",
            "Transpeed h616 sun50iw9p1",
            "X96Q Allwinner h313",
        )
        compatibilityFingerprints.forEach { fp ->
            assertTrue(
                "Expected TextureView for $fp",
                VideoSurfaceResolver.shouldUseTextureView(
                    mode = VideoRenderSurfaceMode.AUTO,
                    sdkInt = 30,
                    deviceFingerprint = fp,
                    tunneledPlaybackEnabled = false,
                ),
            )
        }
    }

    @Test
    fun `AUTO uses SurfaceView on modern Android 10+ non-Amlogic TVs`() {
        assertFalse(
            VideoSurfaceResolver.shouldUseTextureView(
                mode = VideoRenderSurfaceMode.AUTO,
                sdkInt = 31,
                deviceFingerprint = "Google Chromecast sabrina",
                tunneledPlaybackEnabled = false,
            ),
        )
    }

    @Test
    fun `explicit TEXTURE_VIEW and SURFACE_VIEW overrides are respected`() {
        assertTrue(
            VideoSurfaceResolver.shouldUseTextureView(
                mode = VideoRenderSurfaceMode.TEXTURE_VIEW,
                sdkInt = 34,
                deviceFingerprint = "Google Chromecast",
            ),
        )
        assertFalse(
            VideoSurfaceResolver.shouldUseTextureView(
                mode = VideoRenderSurfaceMode.SURFACE_VIEW,
                sdkInt = 28,
                deviceFingerprint = "Sber SberBox Top",
            ),
        )
    }
}
