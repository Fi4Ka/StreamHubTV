package tv.streamhub.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoFrameRateTest {

    private val mode4k60 = DisplayModeInfo(modeId = 1, width = 3840, height = 2160, refreshRateHz = 60.0f)
    private val mode4k5994 = DisplayModeInfo(modeId = 2, width = 3840, height = 2160, refreshRateHz = 59.94f)
    private val mode4k50 = DisplayModeInfo(modeId = 3, width = 3840, height = 2160, refreshRateHz = 50.0f)
    private val mode4k30 = DisplayModeInfo(modeId = 4, width = 3840, height = 2160, refreshRateHz = 30.0f)
    private val mode4k25 = DisplayModeInfo(modeId = 5, width = 3840, height = 2160, refreshRateHz = 25.0f)
    private val mode4k24 = DisplayModeInfo(modeId = 6, width = 3840, height = 2160, refreshRateHz = 24.0f)
    private val mode4k23976 = DisplayModeInfo(modeId = 7, width = 3840, height = 2160, refreshRateHz = 23.976f)
    private val mode4k48 = DisplayModeInfo(modeId = 8, width = 3840, height = 2160, refreshRateHz = 48.0f)
    private val mode4k120 = DisplayModeInfo(modeId = 9, width = 3840, height = 2160, refreshRateHz = 120.0f)
    private val mode1080p50 = DisplayModeInfo(modeId = 10, width = 1920, height = 1080, refreshRateHz = 50.0f)
    private val mode1080p24 = DisplayModeInfo(modeId = 11, width = 1920, height = 1080, refreshRateHz = 24.0f)

    @Test
    fun `matches exact refresh rates for 60 59_94 50 30 25 24 and 23_976 fps`() {
        val fullTvModes = listOf(
            mode4k60,
            mode4k5994,
            mode4k50,
            mode4k30,
            mode4k25,
            mode4k24,
            mode4k23976,
            mode4k120,
        )

        // Already at 60 Hz when watching 60.0 fps -> null (no switch needed)
        assertNull(DisplayRefreshMatcher.selectBestModeId(60.0f, mode4k60, fullTvModes))

        // 60.0 fps when currently on 50 Hz -> switches to 60 Hz (id=1)
        assertEquals(1, DisplayRefreshMatcher.selectBestModeId(60.0f, mode4k50, fullTvModes))

        // Fractional 59.94 fps prefers exact 59.94 Hz (id=2) over 60.0 Hz (id=1)
        assertEquals(2, DisplayRefreshMatcher.selectBestModeId(59.94f, mode4k60, fullTvModes))

        // PAL 50 fps -> 50 Hz (id=3)
        assertEquals(3, DisplayRefreshMatcher.selectBestModeId(50.0f, mode4k60, fullTvModes))

        // 30 fps -> prefers exact 30 Hz (id=4) over 60 Hz 2x pull-down
        assertEquals(4, DisplayRefreshMatcher.selectBestModeId(30.0f, mode4k60, fullTvModes))

        // 25 fps -> prefers exact 25 Hz (id=5) over 50 Hz 2x pull-down
        assertEquals(5, DisplayRefreshMatcher.selectBestModeId(25.0f, mode4k60, fullTvModes))

        // 24.0 fps -> prefers exact 24.0 Hz (id=6) over 23.976 Hz
        assertEquals(6, DisplayRefreshMatcher.selectBestModeId(24.0f, mode4k60, fullTvModes))

        // 23.976 fps -> prefers exact 23.976 Hz (id=7) over 24.0 Hz
        assertEquals(7, DisplayRefreshMatcher.selectBestModeId(23.976f, mode4k60, fullTvModes))
    }

    @Test
    fun `falls back to 2x and 5x integer pull-down when exact refresh rate is unavailable`() {
        // TV without 24/25/30 Hz modes, only 48/50/60/120 Hz:
        val highHzOnly = listOf(mode4k60, mode4k50, mode4k48, mode4k120)

        // 25 fps -> 2x pull-down to 50 Hz (id=3)
        assertEquals(3, DisplayRefreshMatcher.selectBestModeId(25.0f, mode4k60, highHzOnly))

        // 24 fps -> 2x pull-down to 48 Hz (id=8) preferred over 5x (120 Hz)
        assertEquals(8, DisplayRefreshMatcher.selectBestModeId(24.0f, mode4k60, highHzOnly))

        // 30 fps when already at 60 Hz (2x pull-down) -> null (60 Hz is already best available)
        assertNull(DisplayRefreshMatcher.selectBestModeId(30.0f, mode4k60, highHzOnly))

        // 30 fps when currently at 50 Hz -> 2x pull-down to 60 Hz (id=1)
        assertEquals(1, DisplayRefreshMatcher.selectBestModeId(30.0f, mode4k50, highHzOnly))

        // 120 Hz TV without 24 Hz or 48 Hz (only 60 Hz + 120 Hz):
        val modes60And120 = listOf(mode4k60, mode4k120)
        // 24 fps -> 5x pull-down to 120 Hz (id=9)
        assertEquals(9, DisplayRefreshMatcher.selectBestModeId(24.0f, mode4k60, modes60And120))
        // 23.976 fps -> 5x pull-down (119.88 vs 120.0 within tolerance) to 120 Hz (id=9)
        assertEquals(9, DisplayRefreshMatcher.selectBestModeId(23.976f, mode4k60, modes60And120))
    }

    @Test
    fun `never downgrades physical display resolution and ignores invalid frame rates`() {
        // 4K TV that only offers 60 Hz at 4K, while 50 Hz and 24 Hz exist only at 1080p:
        val mixedResModes = listOf(mode4k60, mode1080p50, mode1080p24)

        // Must NEVER switch 3840x2160 down to 1920x1080!
        assertNull(DisplayRefreshMatcher.selectBestModeId(50.0f, mode4k60, mixedResModes))
        assertNull(DisplayRefreshMatcher.selectBestModeId(24.0f, mode4k60, mixedResModes))

        // Invalid / unknown FPS values must return null safely
        assertNull(DisplayRefreshMatcher.selectBestModeId(0f, mode4k60, listOf(mode4k60, mode4k50)))
        assertNull(DisplayRefreshMatcher.selectBestModeId(-1f, mode4k60, listOf(mode4k60, mode4k50)))
        assertNull(DisplayRefreshMatcher.selectBestModeId(Float.NaN, mode4k60, listOf(mode4k60, mode4k50)))
    }
}
