package tv.streamhub.provider.kick

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamProtocol

class KickVodAndClipExtractorTest {

    private val channel = Channel(id = "xqc", platform = Platform.KICK, slug = "xqc", displayName = "xQc")

    @Test
    fun `parses Kick VODs and Clips cleanly`() {
        val vodsJson = """
            [
              {
                "id": "991122",
                "session_title": "Late Night Variety",
                "source": "https://stream.kick.com/vod/991122/master.m3u8",
                "duration": 7200000,
                "views": 42000,
                "created_at": "2026-12-03T10:00:00Z",
                "thumbnail": { "src": "https://images.kick.com/vod.jpg" },
                "categories": [{ "name": "Just Chatting" }]
              }
            ]
        """.trimIndent()
        val vods = KickVodAndClipExtractor.parseChannelVods(channel, vodsJson, limit = 10)
        assertEquals(1, vods.size)
        assertEquals(7200L, vods.first().durationSec)
        assertEquals("Just Chatting", vods.first().categoryName)
        val sources = KickVodAndClipExtractor.buildVodPlaybackSources(vods.first())
        assertEquals(StreamProtocol.HLS, sources.first().protocol)

        val clipsJson = """
            {
              "clips": [
                {
                  "id": "clip_k1",
                  "title": "Funny moment",
                  "clip_url": "https://clips.kick.com/clip_k1.m3u8",
                  "duration": 35,
                  "views": 5400,
                  "thumbnail_url": "https://clips.kick.com/thumb.jpg",
                  "creator": { "username": "viewer1" }
                }
              ]
            }
        """.trimIndent()
        val clips = KickVodAndClipExtractor.parseChannelClips(channel, clipsJson, limit = 10)
        assertEquals(1, clips.size)
        assertEquals("clip_k1", clips.first().id)
        assertEquals("viewer1", clips.first().creatorName)
    }
}
