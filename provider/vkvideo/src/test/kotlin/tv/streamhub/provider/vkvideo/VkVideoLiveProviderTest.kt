package tv.streamhub.provider.vkvideo

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamProtocol

class VkVideoLiveProviderTest {

    @Test
    fun `parseTopStreams filters offline entries and maps live metadata`() {
        val raw = loadFixture("vk_top_streams.json")
        val streams = VkVideoParser.parseTopStreams(raw)

        assertEquals(1, streams.size)
        val first = streams.first()
        assertEquals(Platform.VK_VIDEO, first.channel.platform)
        assertEquals("wadim_game", first.channel.slug)
        assertEquals("Wadim game", first.channel.displayName)
        assertEquals("МИР ТАНКОВ", first.categoryName)
        assertEquals(82, first.viewerCount)
        assertTrue(first.channel.isLive)
    }

    @Test
    fun `parseSearchChannels maps both live and offline blogs`() {
        val raw = loadFixture("vk_search_blogs.json")
        val channels = VkVideoParser.parseSearchChannels(raw)

        assertEquals(2, channels.size)
        assertEquals("druzhishedota", channels[0].slug)
        assertTrue(channels[0].isLive)
        assertEquals("offline_dota_fan", channels[1].slug)
        assertEquals("DotaFan", channels[1].displayName)
        assertFalse(channels[1].isLive)
    }

    @Test
    fun `parsePlaybackSources prioritizes live_hls before cmaf and dash with headers`() {
        val raw = loadFixture("vk_blog_stream.json")
        val sources = VkVideoParser.parsePlaybackSources("rasty_airsoft", raw)

        assertEquals(3, sources.size)
        assertEquals("https://vsd166.okcdn.ru/hls/20072955579095.m3u8", sources[0].url)
        assertEquals(StreamProtocol.HLS, sources[0].protocol)
        assertEquals("https://live.vkvideo.ru/rasty_airsoft", sources[0].headers["Referer"])

        assertEquals("https://vsd166.okcdn.ru/cmaf/stream.m3u8", sources[1].url)
        assertTrue(sources[1].isLowLatency)

        assertEquals("https://vsd166.okcdn.ru/dash/stream.manifest", sources[2].url)
        assertEquals(StreamProtocol.DASH, sources[2].protocol)
    }

    @Test
    fun `blank search query returns empty list without network call`() = runTest {
        val provider = VkVideoLiveProvider()
        assertEquals(Platform.VK_VIDEO, provider.platform)
        assertTrue(provider.searchChannels("   ").getOrThrow().isEmpty())
    }

    private fun loadFixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "Missing test fixture: $name"
        }.bufferedReader().use { it.readText() }
}
