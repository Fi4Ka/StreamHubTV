package tv.streamhub.provider.twitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class TwitchCatalogFilterTest {

    @Test
    fun `buildTopStreamsBody encodes RU language and normalizes Counter-Strike 2 to Counter-Strike`() {
        val body = TwitchQueries.buildTopStreamsBody(
            limit = 24,
            language = "ru",
            category = "Counter-Strike 2",
        )
        assertTrue(body.contains("\"game\":\"Counter-Strike\""))
        assertTrue(body.contains("\"langs\":[\"RU\"]"))
        assertTrue(body.contains("broadcasterLanguage"))
    }

    @Test
    fun `parseTopStreams reads game streams edges and broadcasterLanguage`() {
        val raw = """
            {
              "data": {
                "game": {
                  "name": "Counter-Strike",
                  "streams": {
                    "edges": [
                      {
                        "node": {
                          "id": "101",
                          "title": "FACEIT 3500 ELO",
                          "viewersCount": 14500,
                          "broadcasterLanguage": "ru",
                          "game": { "name": "Counter-Strike" },
                          "broadcaster": {
                            "id": "555",
                            "login": "cs2_pro_ru",
                            "displayName": "CS2ProRU"
                          }
                        }
                      },
                      {
                        "node": {
                          "id": "102",
                          "title": "ESL Major Live",
                          "viewersCount": 22000,
                          "broadcasterLanguage": "en",
                          "game": { "name": "Counter-Strike" },
                          "broadcaster": {
                            "id": "556",
                            "login": "esl_cs",
                            "displayName": "ESL_CS"
                          }
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()

        val streams = TwitchParsers.parseTopStreams(raw)
        assertEquals(2, streams.size)
        assertEquals(Platform.TWITCH, streams[0].channel.platform)
        assertEquals("cs2_pro_ru", streams[0].channel.slug)
        assertEquals("ru", streams[0].language)
        assertEquals("Counter-Strike", streams[0].categoryName)
        assertEquals("en", streams[1].language)
    }
}
