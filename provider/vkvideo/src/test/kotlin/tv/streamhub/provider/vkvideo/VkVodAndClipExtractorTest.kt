package tv.streamhub.provider.vkvideo

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamProtocol

class VkVodAndClipExtractorTest {

    private val channel = Channel(id = "cake", platform = Platform.VK_VIDEO, slug = "cake", displayName = "CAKE")

    @Test
    fun `parses VK Video Live VODs and Clips cleanly`() {
        val vodsJson = """
            {
              "data": {
                "records": [
                  {
                    "id": "rec_1",
                    "title": "Стрим по Dota 2",
                    "duration": 5400,
                    "views": 1200,
                    "previewUrl": "https://images.live.vkvideo.ru/rec1.jpg",
                    "category": { "title": "Dota 2" },
                    "data": [
                      {
                        "playerUrls": [
                          { "type": "hls", "url": "https://cdn.vkvideo.ru/rec1/index.m3u8" },
                          { "type": "high", "url": "https://cdn.vkvideo.ru/rec1/1080p.mp4" }
                        ]
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val vods = VkVodAndClipExtractor.parseChannelVods(channel, vodsJson, limit = 10)
        assertEquals(1, vods.size)
        assertEquals("rec_1", vods.first().id)
        assertEquals(5400L, vods.first().durationSec)
        val sources = VkVodAndClipExtractor.buildVodPlaybackSources(vods.first())
        assertEquals(StreamProtocol.HLS, sources.first().protocol)

        val clipsJson = """
            {
              "data": {
                "clips": [
                  {
                    "id": "clip_vk1",
                    "title": "Рампага!",
                    "duration": 25,
                    "views": 350,
                    "author": { "displayName": "Fan1" },
                    "url": "https://cdn.vkvideo.ru/clips/rampage.mp4"
                  }
                ]
              }
            }
        """.trimIndent()
        val clips = VkVodAndClipExtractor.parseChannelClips(channel, clipsJson, limit = 10)
        assertEquals(1, clips.size)
        assertEquals("clip_vk1", clips.first().id)
        assertEquals("Fan1", clips.first().creatorName)
    }
}
