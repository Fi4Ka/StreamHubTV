package tv.streamhub.provider.twitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Platform

class TwitchCatalogFilterTest {

    @Test
    fun `buildTopStreamsBody encodes RU language, requests broadcastSettings language, and normalizes CS2`() {
        val body = TwitchQueries.buildTopStreamsBody(
            limit = 24,
            language = "ru",
            category = "Counter-Strike 2",
        )
        assertTrue(body.contains("\"game\":\"Counter-Strike\""))
        assertTrue(body.contains("\"langs\":[\"RU\"]"))
        assertTrue(body.contains("[String!]"))
        assertTrue(body.contains("broadcastSettings { language }"))
        assertFalse(body.contains("broadcasterLanguage"))
        assertTrue(body.contains("hasNextPage"))

        val pagedBody = TwitchQueries.buildTopStreamsBody(
            limit = 30,
            language = null,
            category = null,
            cursor = "eyJfaSI6MzB9",
        )
        assertTrue(pagedBody.contains("\"cursor\":\"eyJfaSI6MzB9\""))
    }

    @Test
    fun `parseStreamsPage reads game streams edges, broadcastSettings language, and nextCursor`() {
        val raw = """
            {
              "data": {
                "game": {
                  "name": "Counter-Strike",
                  "streams": {
                    "edges": [
                      {
                        "cursor": "cur_cs_1",
                        "node": {
                          "id": "101",
                          "title": "FACEIT 3500 ELO",
                          "viewersCount": 14500,
                          "game": { "name": "Counter-Strike" },
                          "broadcaster": {
                            "id": "555",
                            "login": "cs2_pro_ru",
                            "displayName": "CS2ProRU",
                            "broadcastSettings": { "language": "RU" }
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

        val page = TwitchParsers.parseStreamsPage(raw, defaultLanguage = "")
        assertEquals(1, page.streams.size)
        assertEquals("cur_cs_1", page.nextCursor)
        assertEquals(Platform.TWITCH, page.streams[0].channel.platform)
        assertEquals("cs2_pro_ru", page.streams[0].channel.slug)
        assertEquals("ru", page.streams[0].language)
        assertEquals("Counter-Strike", page.streams[0].categoryName)
    }

    @Test
    fun `buildTopCategoriesBody and parseTopCategories map boxArtURL, viewersCount, and pagination cursor`() {
        val queryBody = TwitchQueries.buildTopCategoriesBody(limit = 25, cursor = "cat_cur_0")
        assertTrue(queryBody.contains("games(first:"))
        assertTrue(queryBody.contains("boxArtURL(width: 285, height: 380)"))
        assertTrue(queryBody.contains("\"cursor\":\"cat_cur_0\""))

        val raw = """
            {
              "data": {
                "games": {
                  "edges": [
                    {
                      "cursor": "cat_cur_1",
                      "node": {
                        "id": "32399",
                        "name": "Counter-Strike",
                        "displayName": "Counter-Strike",
                        "viewersCount": 145200,
                        "boxArtURL": "https://static-cdn.jtvnw.net/ttv-boxart/32399-285x380.jpg"
                      }
                    }
                  ],
                  "pageInfo": { "hasNextPage": false }
                }
              }
            }
        """.trimIndent()

        val page = TwitchParsers.parseTopCategories(raw)
        assertEquals(1, page.categories.size)
        assertNull(page.nextCursor)
        val cat = page.categories.single()
        assertEquals("32399", cat.id)
        assertEquals("Counter-Strike", cat.name)
        assertEquals(145_200, cat.viewerCount)
        assertEquals("https://static-cdn.jtvnw.net/ttv-boxart/32399-285x380.jpg", cat.coverUrl)
        assertEquals(setOf(Platform.TWITCH), cat.platforms)
    }
}
