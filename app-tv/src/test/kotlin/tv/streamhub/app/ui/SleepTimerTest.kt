package tv.streamhub.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepTimerTest {
    @Test
    fun `cycleSleepDeadlineEpochMs steps through presets and cancels cleanly to null`() {
        val t0 = 1_000_000L
        val d15 = cycleSleepDeadlineEpochMs(null, t0)
        assertEquals(t0 + 15 * 60_000L, d15)

        val d30 = cycleSleepDeadlineEpochMs(d15, t0 + 1_000L)
        assertEquals(t0 + 1_000L + 30 * 60_000L, d30)

        val d60 = cycleSleepDeadlineEpochMs(d30, t0 + 2_000L)
        assertEquals(t0 + 2_000L + 60 * 60_000L, d60)

        val d90 = cycleSleepDeadlineEpochMs(d60, t0 + 3_000L)
        assertEquals(t0 + 3_000L + 90 * 60_000L, d90)

        val cancelled = cycleSleepDeadlineEpochMs(d90, t0 + 4_000L)
        assertNull(cancelled)
        assertEquals(0, computeSleepRemainingSeconds(cancelled, t0 + 4_000L))
    }

    @Test
    fun `computeSleepRemainingSeconds rounds up partial seconds and clamps at zero`() {
        assertEquals(0, computeSleepRemainingSeconds(null, 5_000L))
        assertEquals(1, computeSleepRemainingSeconds(5_001L, 5_000L))
        assertEquals(2, computeSleepRemainingSeconds(6_500L, 5_000L))
        assertEquals(0, computeSleepRemainingSeconds(4_000L, 5_000L))
    }
}
