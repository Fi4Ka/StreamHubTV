package tv.streamhub.provider.twitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.EmoteProvider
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
        assertTrue(overflowOffsetBody.contains("emoticon { emoticonID }"))

        val cursorBody = TwitchVodAndClipExtractor.buildVodChatChunkBody(
            vodId = "2233445566",
            offsetSeconds = 0L,
            cursor = "cur_next",
        )
        assertTrue(cursorBody.contains("emoticon { emoticonID }"))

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
                            "fragments": [
                              { "text": "PogChamp", "emoticon": { "emoticonID": "305954156" } },
                              { "text": " insane shot! " },
                              { "text": "Kappa", "emoticon": { "emoticonID": "25" } }
                            ]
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
        val firstVodMsg = chunk.messages.first()
        assertEquals(42L, firstVodMsg.offsetSeconds)
        assertEquals("Alice", firstVodMsg.message.authorName)
        assertEquals("PogChamp insane shot! Kappa", firstVodMsg.message.text)
        assertEquals("SUB", firstVodMsg.message.badges.first().title)
        assertEquals(2, firstVodMsg.message.emotes.size)
        assertEquals("305954156", firstVodMsg.message.emotes[0].id)
        assertEquals("PogChamp", firstVodMsg.message.emotes[0].code)
        assertEquals(EmoteProvider.NATIVE, firstVodMsg.message.emotes[0].provider)
        assertEquals(
            "https://static-cdn.jtvnw.net/emoticons/v2/305954156/default/dark/2.0",
            firstVodMsg.message.emotes[0].imageUrl,
        )
        assertEquals("25", firstVodMsg.message.emotes[1].id)
        assertEquals("Kappa", firstVodMsg.message.emotes[1].code)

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
                          "videoQualities": [
                            {
                              "sourceURL": "https://production.assets.clips.twitchcdn.net/ace-360.mp4",
                              "quality": "360",
                              "frameRate": 30
                            },
                            {
                              "sourceURL": "https://production.assets.clips.twitchcdn.net/ace-1080.mp4",
                              "quality": "1080",
                              "frameRate": 60
                            },
                            {
                              "sourceURL": "https://production.assets.clips.twitchcdn.net/ace-720.mp4",
                              "quality": "720",
                              "frameRate": 60
                            }
                          ],
                          "playbackAccessToken": { "signature": "sig123", "value": "tok456" }
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val (clips, sourcesByClip) = TwitchClipPlaybackExtractor.parseChannelClipsWithSources(channel, clipsJson)
        assertEquals(1, clips.size)
        assertEquals("InsaneAceClip", clips.first().id)
        assertEquals(28, clips.first().durationSec)
        assertTrue(clips.first().playbackUrl!!.contains("ace-1080.mp4?sig=sig123&token=tok456"))
        val clipSources = sourcesByClip.getValue("InsaneAceClip")
        assertEquals(listOf("1080p60", "720p60", "360p"), clipSources.map { it.qualityLabel })
        assertTrue(clipSources.all { it.protocol == StreamProtocol.MP4 && it.url.contains("sig=sig123") })
    }
}
