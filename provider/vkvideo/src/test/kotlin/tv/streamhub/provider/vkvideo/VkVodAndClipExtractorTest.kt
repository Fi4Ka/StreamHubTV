package tv.streamhub.provider.vkvideo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform

class VkVodAndClipExtractorTest {

    @Test
    fun `parses VK record list without playerUrls and resolves detail sharedPlayerUrls`() {
        val channel = Channel(
            id = "sharoh",
            platform = Platform.VK_VIDEO,
            slug = "sharoh",
            displayName = "SharoH",
        )
        val listJson = """
            {
              "data": {
                "records": [
                  {
                    "id": "rec_42",
                    "title": "Dota 2 стрим",
                    "duration": 13114,
                    "count": { "views": 543 },
                    "createdAt": 1796686506,
                    "category": { "title": "Dota 2" }
                  }
                ]
              }
            }
        """.trimIndent()

        val vods = VkVodAndClipExtractor.parseChannelVods(channel, listJson, limit = 16)
        assertEquals(1, vods.size)
        assertEquals("rec_42", vods[0].id)
        assertEquals(543, vods[0].viewCount)
        assertEquals(13114L, vods[0].durationSec)
        assertEquals("2026-12-07", vods[0].createdAtLabel)
        assertNull(vods[0].playbackUrlHint)

        val detailJson = """
            {
              "data": {
                "record": {
                  "id": "rec_42",
                  "data": [
                    {
                      "sharedPlayerUrls": [
                        { "type": "hls", "url": "https://vsd1.okcdn.ru/vod/rec_42.m3u8" }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val resolved = VkVodAndClipExtractor.parseVodDetailPlaybackUrl(detailJson)
        assertEquals("https://vsd1.okcdn.ru/vod/rec_42.m3u8", resolved)

        val direct2k4kDetailJson = """
            {
              "data": {
                "record": {
                  "id": "rec_4k",
                  "data": [
                    {
                      "sharedPlayerUrls": [
                        { "type": "high", "url": "https://vsd1.okcdn.ru/vod/rec_720.mp4" },
                        { "type": "full_hd", "url": "https://vsd1.okcdn.ru/vod/rec_1080.mp4" },
                        { "type": "quad_hd", "url": "https://vsd1.okcdn.ru/vod/rec_1440.mp4" },
                        { "type": "ultra_hd", "url": "https://vsd1.okcdn.ru/vod/rec_2160.mp4" }
                      ]
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        assertEquals(
            "https://vsd1.okcdn.ru/vod/rec_2160.mp4",
            VkVodAndClipExtractor.parseVodDetailPlaybackUrl(direct2k4kDetailJson),
        )
    }
}
