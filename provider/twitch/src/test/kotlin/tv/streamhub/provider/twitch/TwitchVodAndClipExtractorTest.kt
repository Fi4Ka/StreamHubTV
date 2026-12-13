package tv.streamhub.provider.twitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamProtocol

class TwitchVodAndClipExtractorTest {

    private val channel = Channel(
        id = "shroud",
        platform = Platform.TWITCH,
        slug = "shroud",
        displayName = "shroud",
    )

    @Test
    fun `parses Twitch channel VODs, signed Usher VOD URL, VOD chat chunks, and signed Clips`() {
        val vodsJson = """
            {
              "data": {
                "user": {
                  "videos": {
                    "edges": [
                      {
                        "node": {
                          "id": "2233445566",
                          "title": "Long Ranked Grind",
                          "lengthSeconds": 14425,
                          "viewCount": 125000,
                          "createdAt": "2026-12-01T18:00:00Z",
                          "previewThumbnailURL": "https://static-cdn.jtvnw.net/cf_vods/thumb-%{width}x%{height}.jpg",
                          "game": { "name": "VALORANT" }
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val vods = TwitchVodAndClipExtractor.parseChannelVods(channel, vodsJson)
        assertEquals(1, vods.size)
        assertEquals("2233445566", vods.first().id)
        assertEquals(14425L, vods.first().durationSec)
        assertEquals("VALORANT", vods.first().categoryName)
        assertTrue(vods.first().thumbnailUrl!!.contains("640x360"))

        val tokenJson = """
            {"data":{"videoPlaybackAccessToken":{"value":"{\"vod_id\":2233445566}","signature":"deadbeef"}}}
        """.trimIndent()
        val source = TwitchVodAndClipExtractor.parseVodPlaybackSource(
            vodId = "2233445566",
            rawJson = tokenJson,
            randomNonce = 123456,
            usherBaseUrl = TwitchProvider.DEFAULT_USHER_BASE_URL,
            supportedCodecs = "av1,h265,h264",
        )
        assertNotNull(source)
        assertEquals(StreamProtocol.HLS, source?.protocol)
        assertTrue(source!!.url.contains("/vod/2233445566.m3u8"))
        assertTrue(source.url.contains("allow_audio_only=true"))
        assertTrue(source.url.contains("supported_codecs=av1,h265,h264"))
        assertTrue(source.url.contains("sig=deadbeef"))

        val overflowOffsetBody = TwitchVodAndClipExtractor.buildVodChatChunkBody(
            vodId = "2233445566",
            offsetSeconds = Long.MAX_VALUE,
            cursor = null,
        )
        assertTrue(overflowOffsetBody.contains("\"offset\":${Int.MAX_VALUE}"))

        val chatJson = """
            {
              "data": {
                "video": {
                  "comments": {
                    "edges": [
                      {
                        "cursor": "cur_1",
                        "node": {
                          "id": "c1",
                          "contentOffsetSeconds": 42,
                          "commenter": { "displayName": "Alice" },
                          "message": {
                            "userColor": "#FF5500",
                            "userBadges": [{ "setID": "subscriber" }],
                            "fragments": [{ "text": "PogChamp " }, { "text": "insane shot!" }]
                          }
                        }
                      }
                    ],
                    "pageInfo": { "hasNextPage": true }
                  }
                }
              }
            }
        """.trimIndent()
        val chunk = TwitchVodAndClipExtractor.parseVodChatChunk(vods.first(), chatJson)
        assertEquals(1, chunk.messages.size)
        assertEquals("cur_1", chunk.nextCursor)
        assertEquals(42L, chunk.messages.first().offsetSeconds)
        assertEquals("Alice", chunk.messages.first().message.authorName)
        assertEquals("PogChamp insane shot!", chunk.messages.first().message.text)
        assertEquals("SUB", chunk.messages.first().message.badges.first().title)

        val clipsJson = """
            {
              "data": {
                "user": {
                  "clips": {
                    "edges": [
                      {
                        "node": {
                          "id": "clip1",
                          "slug": "InsaneAceClip",
                          "title": "1v5 Clutch",
                          "viewCount": 9800,
                          "durationSeconds": 28,
                          "createdAt": "2026-12-02T12:00:00Z",
                          "thumbnailURL": "https://clips-media-assets2.twitch.tv/thumb.jpg",
                          "curator": { "displayName": "ClipMaster" },
                          "videoQualities": [{ "sourceURL": "https://production.assets.clips.twitchcdn.net/ace.mp4" }],
                          "playbackAccessToken": { "signature": "sig123", "value": "tok456" }
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val clips = TwitchVodAndClipExtractor.parseChannelClips(channel, clipsJson)
        assertEquals(1, clips.size)
        assertEquals("InsaneAceClip", clips.first().id)
        assertEquals(28, clips.first().durationSec)
        assertTrue(clips.first().playbackUrl!!.contains("sig=sig123&token=tok456"))
    }
}
