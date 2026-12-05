package tv.streamhub.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoStreamSyncTest {
    @Test
    fun `computeCoStreamSyncDeltaMs returns null when PDT unavailable and clamps large deltas`() {
        assertNull(StreamPlayerController.computeCoStreamSyncDeltaMs(null, 10_000L))
        assertNull(StreamPlayerController.computeCoStreamSyncDeltaMs(10_000L, null))
        assertEquals(0L, StreamPlayerController.computeCoStreamSyncDeltaMs(10_000L, 10_250L))
        assertEquals(3_500L, StreamPlayerController.computeCoStreamSyncDeltaMs(10_000L, 13_500L))
        assertEquals(-4_000L, StreamPlayerController.computeCoStreamSyncDeltaMs(14_000L, 10_000L))
        assertEquals(15_000L, StreamPlayerController.computeCoStreamSyncDeltaMs(10_000L, 50_000L))
    }
}
