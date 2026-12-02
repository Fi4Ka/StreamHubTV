package tv.streamhub.provider.vkvideo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class VkVideoLiveProviderTest {

    @Test
    fun `provider reports VK_VIDEO platform and returns empty catalog in Phase 0`() = runTest {
        val provider = VkVideoLiveProvider()
        assertEquals(Platform.VK_VIDEO, provider.platform)
        assertTrue(provider.getTopStreams().getOrThrow().isEmpty())
    }
}
