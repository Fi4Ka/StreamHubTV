package tv.streamhub.core.emotes

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.domain.model.Platform
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class EmoteRegistryAndParsersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parseSevenTvGlobalSet detects both active and data zero-width flags and normalizes urls`() {
        val emotes = EmoteParsers.parseSevenTvGlobalSet(loadFixture("seventv_global.json"))

        assertEquals(4, emotes.size)
        val rainTime = emotes.first { it.code == "RainTime" }
        assertEquals(EmoteProvider.SEVENTV, rainTime.provider)
        assertEquals("https://cdn.7tv.app/emote/01FCY771D800007PQ2DF3GDTN6/2x.webp", rainTime.imageUrl)
        assertTrue(rainTime.isAnimated)
        assertTrue(rainTime.isZeroWidth)

        val snowTime = emotes.first { it.code == "SnowTime" }
        assertTrue(snowTime.isZeroWidth)

        val gigachad = emotes.first { it.code == "GIGACHAD" }
        assertFalse(gigachad.isZeroWidth)
    }

    @Test
    fun `parseBttvGlobalEmotes and parseFfzGlobalEmotes map urls and animation flags`() {
        val bttv = EmoteParsers.parseBttvGlobalEmotes(loadFixture("bttv_global.json"))
        assertEquals(4, bttv.size)
        val catJam = bttv.first { it.code == "catJAM" }
        assertEquals("https://cdn.betterttv.net/emote/5f1b0186cf6d2144653d2970/2x.webp", catJam.imageUrl)
        assertTrue(catJam.isAnimated)

        val ffz = EmoteParsers.parseFfzGlobalEmotes(loadFixture("ffz_global.json"))
        assertEquals(3, ffz.size)
        val kekw = ffz.first { it.code == "KEKW" }
        assertEquals("https://cdn.frankerfacez.com/emote/210748/2", kekw.imageUrl)
        assertFalse(kekw.isAnimated)

        val animatedFfz = ffz.first { it.code == "SharedPog" }
        assertEquals("https://cdn.frankerfacez.com/emote/999999/animated/2", animatedFfz.imageUrl)
        assertTrue(animatedFfz.isAnimated)
    }

    @Test
    fun `imageUrlForMode selects animated, static, or disabled urls cleanly without fabricating 404 urls`() {
        val sevenTvEmotes = EmoteParsers.parseSevenTvGlobalSet(loadFixture("seventv_global.json"))
        val rainTime = sevenTvEmotes.first { it.code == "RainTime" }
        val gigachad = sevenTvEmotes.first { it.code == "GIGACHAD" }
        val bttvEmote = EmoteParsers.parseBttvGlobalEmotes(loadFixture("bttv_global.json"))
            .first { it.code == "catJAM" }
        val animatedFfz = EmoteParsers.parseFfzGlobalEmotes(loadFixture("ffz_global.json"))
            .first { it.code == "SharedPog" }

        assertNull(rainTime.imageUrlForMode(EmotePerformanceMode.DISABLED))
        assertEquals(
            "https://cdn.7tv.app/emote/01FCY771D800007PQ2DF3GDTN6/2x.webp",
            rainTime.imageUrlForMode(EmotePerformanceMode.ANIMATED),
        )
        // 7TV RainTime declares 2x_static.webp in host.files -> uses it in STATIC mode
        assertEquals(
            "https://cdn.7tv.app/emote/01FCY771D800007PQ2DF3GDTN6/2x_static.webp",
            rainTime.imageUrlForMode(EmotePerformanceMode.STATIC),
        )
        // 7TV GIGACHAD has no 2x_static.webp in host.files -> keeps 2x.webp (no fabricated 404)
        assertEquals(
            "https://cdn.7tv.app/emote/01F6ME9NHG0005TFYTWP2H9R4G/2x.webp",
            gigachad.imageUrlForMode(EmotePerformanceMode.STATIC),
        )
        assertEquals(
            "https://cdn.betterttv.net/emote/5f1b0186cf6d2144653d2970/static/2x.webp",
            bttvEmote.imageUrlForMode(EmotePerformanceMode.STATIC),
        )
        assertEquals(
            "https://cdn.frankerfacez.com/emote/999999/2",
            animatedFfz.imageUrlForMode(EmotePerformanceMode.STATIC),
        )
    }

    @Test
    fun `tokenize stacks consecutive zero-width emotes as overlays onto preceding emote`() {
        val registry = InMemoryEmoteRegistry()
        registry.putAll(EmoteParsers.parseSevenTvGlobalSet(loadFixture("seventv_global.json")))

        val tokens = registry.tokenize("Привет GIGACHAD RainTime SnowTime чат")
        assertEquals(3, tokens.size)
        assertEquals(ChatToken.Text("Привет "), tokens[0])

        val emoteToken = tokens[1] as ChatToken.EmoteToken
        assertEquals("GIGACHAD", emoteToken.emote.code)
        assertEquals(listOf("RainTime", "SnowTime"), emoteToken.overlays.map { it.code })

        assertEquals(ChatToken.Text(" чат"), tokens[2])
    }

    @Test
    fun `tokenize resolves emotes wrapped in punctuation while preserving exact matches and surrounding punctuation`() {
        val registry = InMemoryEmoteRegistry()
        registry.putAll(
            listOf(
                Emote(id = "1", code = "KEKW", provider = EmoteProvider.FFZ, imageUrl = "https://example.com/kekw"),
                Emote(id = "2", code = "Pog", provider = EmoteProvider.FFZ, imageUrl = "https://example.com/pog"),
                Emote(id = "3", code = "LUL", provider = EmoteProvider.BTTV, imageUrl = "https://example.com/lul"),
                Emote(
                    id = "4",
                    code = "PepeHands",
                    provider = EmoteProvider.SEVENTV,
                    imageUrl = "https://example.com/pepe",
                ),
                Emote(id = "5", code = ":)", provider = EmoteProvider.NATIVE, imageUrl = "https://example.com/smile"),
            ),
        )

        val tokens = registry.tokenize("Pog, это KEKW! (LUL) «PepeHands» :)")
        assertEquals(
            listOf(
                ChatToken.EmoteToken(registry.resolveByCode("Pog")!!),
                ChatToken.Text(", это "),
                ChatToken.EmoteToken(registry.resolveByCode("KEKW")!!),
                ChatToken.Text("! ("),
                ChatToken.EmoteToken(registry.resolveByCode("LUL")!!),
                ChatToken.Text(") «"),
                ChatToken.EmoteToken(registry.resolveByCode("PepeHands")!!),
                ChatToken.Text("» "),
                ChatToken.EmoteToken(registry.resolveByCode(":)")!!),
            ),
            tokens,
        )
    }

    @Test
    fun `DefaultEmoteRegistry enforces collision priority Native over Channel over 7TV over BTTV over FFZ`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val client = buildMockClient(
            mapOf(
                "https://7tv.io/v3/emote-sets/global" to (200 to loadFixture("seventv_global.json")),
                "https://api.betterttv.net/3/cached/emotes/global" to (200 to loadFixture("bttv_global.json")),
                "https://api.frankerfacez.com/v1/set/global" to (200 to loadFixture("ffz_global.json")),
                "https://7tv.io/v3/users/twitch/12345" to (200 to loadFixture("seventv_channel.json")),
                "https://api.betterttv.net/3/cached/users/twitch/12345" to (404 to "{}"),
                "https://api.frankerfacez.com/v1/room/id/12345" to (404 to "{}"),
            ),
        )

        val registry = DefaultEmoteRegistry(
            httpClient = client,
            cacheDir = tempFolder.newFolder("cache"),
            ioDispatcher = dispatcher,
        )
        registry.loadGlobalEmotes()

        // Global 7TV > Global BTTV > Global FFZ on SharedPog
        val globalShared = registry.resolveByCode("SharedPog")
        assertNotNull(globalShared)
        assertEquals(EmoteProvider.SEVENTV, globalShared?.provider)
        assertEquals("7tv_shared_code", globalShared?.id)

        // Global BTTV > Global FFZ on OMEGALUL
        val omegalul = registry.resolveByCode("OMEGALUL")
        assertEquals(EmoteProvider.BTTV, omegalul?.provider)

        // Channel > Global 7TV on SharedPog
        registry.loadChannelEmotes(Platform.TWITCH, "12345")
        val channelShared = registry.resolveByCode("SharedPog")
        assertEquals("chan_7tv_override", channelShared?.id)

        // Native > Channel on SharedPog inside tokenize()
        val nativeOverride = Emote(
            id = "vk_native_1",
            code = "SharedPog",
            provider = EmoteProvider.NATIVE,
            imageUrl = "https://images.live.vkvideo.ru/smile/1.png",
        )
        val tokens = registry.tokenize("SharedPog", listOf(nativeOverride))
        val firstToken = tokens.single() as ChatToken.EmoteToken
        assertEquals(EmoteProvider.NATIVE, firstToken.emote.provider)
        assertEquals("vk_native_1", firstToken.emote.id)
    }

    @Test
    fun `DefaultEmoteRegistry uses 6h disk cache and survives single provider failure`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var nowMs = 1_700_000_000_000L
        val networkHits = AtomicInteger(0)
        val cacheRoot = tempFolder.newFolder("tv_cache")

        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    networkHits.incrementAndGet()
                    val url = chain.request().url.toString()
                    val (code, body) = when (url) {
                        "https://7tv.io/v3/emote-sets/global" -> 500 to "Internal Error"
                        "https://api.betterttv.net/3/cached/emotes/global" -> 200 to loadFixture("bttv_global.json")
                        "https://api.frankerfacez.com/v1/set/global" -> 200 to loadFixture("ffz_global.json")
                        else -> 404 to "{}"
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val registry = DefaultEmoteRegistry(
            httpClient = client,
            cacheDir = cacheRoot,
            ioDispatcher = dispatcher,
            clockMs = { nowMs },
        )
        registry.loadGlobalEmotes()
        assertEquals(3, networkHits.get())
        assertNotNull(registry.resolveByCode("catJAM"))
        assertNotNull(registry.resolveByCode("KEKW"))

        // Reload within 6h: BTTV and FFZ are read from disk cache (only failing 7TV retries network)
        nowMs += 60_000L
        val secondRegistry = DefaultEmoteRegistry(
            httpClient = client,
            cacheDir = cacheRoot,
            ioDispatcher = dispatcher,
            clockMs = { nowMs },
        )
        secondRegistry.loadGlobalEmotes()
        assertEquals(4, networkHits.get())
        assertNotNull(secondRegistry.resolveByCode("catJAM"))
        assertNotNull(secondRegistry.resolveByCode("KEKW"))
    }

    @Test
    fun `DefaultEmoteRegistry increments revision and supports Kick 7TV and Twitch FFZ slug fallback`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val ffzRoomBySlugJson = """
            {
              "room": { "set": 77 },
              "sets": {
                "77": {
                  "emoticons": [
                    {
                      "id": 555001,
                      "name": "SlugOnlyPog",
                      "modifier": false,
                      "urls": { "2": "//cdn.frankerfacez.com/emote/555001/2" }
                    }
                  ]
                }
              }
            }
        """.trimIndent()
        val kickChannel7TvJson = """
            {
              "emote_set": {
                "id": "kick_set_1",
                "emotes": [
                  {
                    "id": "kick_7tv_1",
                    "name": "KickHype",
                    "flags": 0,
                    "data": {
                      "id": "kick_7tv_1",
                      "name": "KickHype",
                      "flags": 0,
                      "animated": true,
                      "host": {
                        "url": "//cdn.7tv.app/emote/kick_7tv_1",
                        "files": [{ "name": "2x.webp", "format": "WEBP" }]
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val client = buildMockClient(
            mapOf(
                "https://7tv.io/v3/emote-sets/global" to (200 to loadFixture("seventv_global.json")),
                "https://api.betterttv.net/3/cached/emotes/global" to (200 to loadFixture("bttv_global.json")),
                "https://api.frankerfacez.com/v1/set/global" to (200 to loadFixture("ffz_global.json")),
                "https://api.frankerfacez.com/v1/room/shroud" to (200 to ffzRoomBySlugJson),
                "https://7tv.io/v3/users/kick/987654" to (200 to kickChannel7TvJson),
            ),
        )

        val registry = DefaultEmoteRegistry(
            httpClient = client,
            cacheDir = tempFolder.newFolder("rev_cache"),
            ioDispatcher = dispatcher,
        )
        assertEquals(0, registry.revision.value)

        registry.loadGlobalEmotes()
        assertEquals(1, registry.revision.value)

        // Twitch channel without numeric externalUserId falls back to FFZ /v1/room/{slug}
        val twitchChannel = Channel(
            id = "shroud",
            platform = Platform.TWITCH,
            slug = "Shroud",
            displayName = "shroud",
            externalUserId = null,
        )
        registry.loadChannelEmotes(twitchChannel)
        assertEquals(2, registry.revision.value)
        val ffzSlugEmote = registry.resolveByCode("SlugOnlyPog")
        assertNotNull(ffzSlugEmote)
        assertEquals(EmoteProvider.FFZ, ffzSlugEmote?.provider)

        // Kick channel with numeric externalUserId loads 7TV /v3/users/kick/{id} and clears previous channel emotes
        val kickChannel = Channel(
            id = "xqc",
            platform = Platform.KICK,
            slug = "xqc",
            displayName = "xQc",
            externalUserId = "987654",
        )
        registry.loadChannelEmotes(kickChannel)
        assertEquals(3, registry.revision.value)
        assertNull(registry.resolveByCode("SlugOnlyPog"))
        val kickEmote = registry.resolveByCode("KickHype")
        assertNotNull(kickEmote)
        assertEquals(EmoteProvider.SEVENTV, kickEmote?.provider)
    }

    @Test
    fun `DefaultEmoteRegistry sends v130 User-Agent and ignores stale zapping channel response`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val observedUserAgents = mutableListOf<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    synchronized(observedUserAgents) {
                        observedUserAgents += chain.request().header("User-Agent").orEmpty()
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(loadFixture("seventv_channel.json").toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val registry = DefaultEmoteRegistry(
            httpClient = client,
            cacheDir = tempFolder.newFolder("ua_cache"),
            ioDispatcher = dispatcher,
        )
        registry.loadChannelEmotes(Platform.KICK, "987654")
        assertTrue(observedUserAgents.all { it.endsWith("StreamHubTV/1.4.3") })
        assertNotNull(registry.resolveByCode("SharedPog"))

        // Zapping to VK Video clears previous channel emotes cleanly
        registry.loadChannelEmotes(Platform.VK_VIDEO, "vk_streamer")
        assertNull(registry.resolveByCode("SharedPog"))
    }

    private fun buildMockClient(routes: Map<String, Pair<Int, String>>): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    val (code, body) = routes[url] ?: (404 to "{}")
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("Mock")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

    private fun loadFixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "Missing test fixture: $name"
        }.bufferedReader().use { it.readText() }
}
