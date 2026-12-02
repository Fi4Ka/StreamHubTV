package tv.streamhub.provider.twitch

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class TwitchProviderTest {

    @Test
    fun `provider reports TWITCH platform and returns empty catalog in Phase 0`() = runTest {
        val provider = TwitchProvider()
        assertEquals(Platform.TWITCH, provider.platform)
        assertTrue(provider.getTopStreams().getOrThrow().isEmpty())
    }
}
