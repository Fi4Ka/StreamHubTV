package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpoilerSanitizerTest {

    @Test
    fun `strips match scores and map numbers when spoilerFree is enabled`() {
        val raw = "G2 [2:1] Team Spirit | Map 3 | PGL Major Final (16-14)"
        val clean = SpoilerSanitizer.sanitizeTitle(raw, spoilerFree = true)

        assertFalse(clean.contains("2:1"))
        assertFalse(clean.contains("16-14"))
        assertFalse(clean.contains("Map 3"))
        assertTrue(clean.contains("G2"))
        assertTrue(clean.contains("Team Spirit"))
        assertEquals(raw, SpoilerSanitizer.sanitizeTitle(raw, spoilerFree = false))
    }

    @Test
    fun `masks VOD total duration when spoilerFree is enabled`() {
        assertEquals("••:••", SpoilerSanitizer.formatDurationLabel(4_520L, spoilerFree = true))
        assertEquals("1:15:20", SpoilerSanitizer.formatDurationLabel(4_520L, spoilerFree = false))
    }
}
