package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamUptimeFormatterTest {

    @Test
    fun `formatLiveUptimeCompact handles null, sub-minute, minutes, and hours`() {
        val now = 10_000_000L
        assertNull(formatLiveUptimeCompact(null, now))
        assertNull(formatLiveUptimeCompact(0L, now))
        assertEquals("<1м", formatLiveUptimeCompact(now - 30_000L, now))
        assertEquals("42м", formatLiveUptimeCompact(now - 42 * 60_000L, now))
        assertEquals("2ч", formatLiveUptimeCompact(now - 120 * 60_000L, now))
        assertEquals("2ч 14м", formatLiveUptimeCompact(now - 134 * 60_000L, now))
        // Future clock skew clamps safely to <1м
        assertEquals("<1м", formatLiveUptimeCompact(now + 15_000L, now))
    }

    @Test
    fun `formatLiveUptimeClock formats seconds cleanly`() {
        val now = 50_000_000L
        assertNull(formatLiveUptimeClock(null, now))
        assertEquals("05:09", formatLiveUptimeClock(now - (5 * 60L + 9L) * 1_000L, now))
        assertEquals("2:14:05", formatLiveUptimeClock(now - (2 * 3_600L + 14 * 60L + 5L) * 1_000L, now))
    }
}
