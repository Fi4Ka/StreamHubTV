package tv.streamhub.provider.kick

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class KickProviderTest {

    @Test
    fun `provider reports KICK platform and returns empty catalog in Phase 0`() = runTest {
        val provider = KickProvider()
        assertEquals(Platform.KICK, provider.platform)
        assertTrue(provider.getTopStreams().getOrThrow().isEmpty())
    }
}
