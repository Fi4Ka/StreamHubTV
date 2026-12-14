package tv.streamhub.provider.vkvideo

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.StreamProtocol

@OptIn(ExperimentalCoroutinesApi::class)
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
    fun `parseSearchChannels maps both live and offline blogs with liveTitle category and viewers`() {
        val raw = loadFixture("vk_search_blogs.json")
        val channels = VkVideoParser.parseSearchChannels(raw)

        assertEquals(2, channels.size)
        assertEquals("druzhishedota", channels[0].slug)
        assertTrue(channels[0].isLive)
        assertEquals("Dota 1 iCCup", channels[0].liveTitle)
        assertEquals(24, channels[0].liveViewerCount)
        assertEquals("offline_dota_fan", channels[1].slug)
        assertEquals("DotaFan", channels[1].displayName)
        assertFalse(channels[1].isLive)
        assertNull(channels[1].liveTitle)
        assertNull(channels[1].liveCategoryName)
        assertNull(channels[1].liveViewerCount)
    }

    @Test
    fun `getFilteredStreams tries server category endpoint first and falls back to top and active`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var serverCategoryAvailable = true
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val url = chain.request().url.toString()
                    val (code, body) = when {
                        url.contains("/search/public_video_stream/category/") && serverCategoryAvailable ->
                            200 to """{"data":{"categories":[{"id":"cat_tanks_1","title":"МИР ТАНКОВ"}]}}"""
                        url.contains("/catalog/public_video_streams/category/cat_tanks_1/") && serverCategoryAvailable ->
                            200 to """
                                {
                                  "data": {
                                    "streamBlogs": [
                                      {
                                        "blog": { "blogUrl": "server_tanker", "title": "ServerTanker" },
                                        "stream": {
                                          "id": "st1",
                                          "title": "Ранговые бои",
                                          "isOnline": true,
                                          "category": { "id": "cat_tanks_1", "title": "МИР ТАНКОВ" },
                                          "count": { "viewers": 510 }
                                        }
                                      }
                                    ]
                                  }
                                }
                            """.trimIndent()
                        url.contains("/catalog/public_video_streams/top/") ||
                            url.contains("/catalog/public_video_streams/active/") ->
                            200 to loadFixture("vk_top_streams.json")
                        else -> 404 to "{}"
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        val serverProvider = VkVideoLiveProvider(httpClient = client, ioDispatcher = dispatcher)
        val serverStreams = serverProvider.getFilteredStreams(limit = 10, category = "World of Tanks").getOrThrow()
        assertEquals(listOf("server_tanker"), serverStreams.map { it.channel.slug })

        serverCategoryAvailable = false
        val fallbackProvider = VkVideoLiveProvider(httpClient = client, ioDispatcher = dispatcher)
        val fallbackStreams = fallbackProvider.getFilteredStreams(limit = 10, category = "World of Tanks").getOrThrow()
        assertEquals(listOf("wadim_game"), fallbackStreams.map { it.channel.slug })
    }

    @Test
    fun `resolvePlaybackSources passes Bearer OAuth token for sub or 18+ streams with anonymous fallback`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val authHeaders = mutableListOf<String?>()
        val client = OkHttpClient.Builder()
            .addInterceptor(
                Interceptor { chain ->
                    val auth = chain.request().header("Authorization")
                    authHeaders += auth
                    val (code, body) = if (auth == "Bearer vk_sub_token_99") {
                        200 to loadFixture("vk_blog_stream.json")
                    } else {
                        403 to """{"error":"subscribers_only"}"""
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

        val provider = VkVideoLiveProvider(
            httpClient = client,
            ioDispatcher = dispatcher,
            authTokenProvider = { PlatformAuthToken(Platform.VK_VIDEO, "Bearer vk_sub_token_99") },
        )
        val channel = Channel(
            id = "rasty_airsoft",
            platform = Platform.VK_VIDEO,
            slug = "rasty_airsoft",
            displayName = "Rasty",
        )
        val sources = provider.resolvePlaybackSources(channel).getOrThrow()
        assertTrue(sources.isNotEmpty())
        assertEquals(listOf("Bearer vk_sub_token_99"), authHeaders)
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

        val rawDirect2k4k = """
            {
              "isOnline": true,
              "data": [
                {
                  "playerUrls": [
                    { "type": "quad_hd", "url": "https://vsd166.okcdn.ru/direct/1440p.mp4" },
                    { "type": "ultra_hd", "url": "https://vsd166.okcdn.ru/direct/2160p.m3u8" },
                    { "type": "dash", "url": "https://vsd166.okcdn.ru/direct/live.mpd" }
                  ]
                }
              ]
            }
        """.trimIndent()
        val directSources = VkVideoParser.parsePlaybackSources("uhd_streamer", rawDirect2k4k)
        assertEquals(listOf("Auto (DASH)", "4K (Direct)", "2K (Direct)"), directSources.map { it.qualityLabel })
        assertEquals(
            listOf(StreamProtocol.DASH, StreamProtocol.HLS, StreamProtocol.MP4),
            directSources.map { it.protocol },
        )
    }

    @Test
    fun `getStreamsPage paginates with numeric offset and getTopCategories aggregates fallback with coverUrl`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            val capturedUrls = mutableListOf<String>()
            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val url = chain.request().url.toString()
                        capturedUrls += url
                        val (code, body) = when {
                            url.contains("/catalog/public_video_streams/categories/") -> 404 to "{}"
                            else -> 200 to loadFixture("vk_top_streams.json")
                        }
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message("OK")
                            .body(body.toResponseBody("application/json".toMediaType()))
                            .build()
                    },
                )
                .build()
            val provider = VkVideoLiveProvider(httpClient = client, ioDispatcher = dispatcher)

            val page = provider.getStreamsPage(limit = 1, language = "ru", category = null, cursor = "10").getOrThrow()
            assertEquals(1, page.streams.size)
            assertEquals("11", page.nextCursor)
            assertTrue(capturedUrls.any { it.contains("limit=1&offset=10") })

            val catsPage = provider.getTopCategories(limit = 10, cursor = null).getOrThrow()
            assertEquals(1, catsPage.categories.size)
            assertEquals("World of Tanks", catsPage.categories.single().displayName)
            assertEquals(82, catsPage.categories.single().viewerCount)
            assertTrue(!catsPage.categories.single().coverUrl.isNullOrBlank())
        }

    @Test
    fun `blank search query returns empty list without network call`() = runTest {
        val provider = VkVideoLiveProvider()
        assertEquals(Platform.VK_VIDEO, provider.platform)
        assertTrue(provider.searchChannels("   ").getOrThrow().isEmpty())
    }

    @Test
    fun `VkChatSendCodec serializes escaped text block via DTO without raw string injection`() {
        val payload = VkChatSendCodec.buildChatBlocksPayload("""Привет "чат" \ тест""")
        assertEquals(
            """[{"type":"text","content":"[\"Привет \\\"чат\\\" \\\\ тест\",\"unstyled\",[]]"}]""",
            payload,
        )
    }

    @Test
    fun `sendChatMessage posts DTO block with Bearer header and Referer, validates limits, and maps 401 403 429`() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            var nextStatusCode = 200
            var capturedUrl = ""
            var capturedAuth = ""
            var capturedReferer = ""
            var capturedBody = ""

            val client = OkHttpClient.Builder()
                .addInterceptor(
                    Interceptor { chain ->
                        val req = chain.request()
                        capturedUrl = req.url.toString()
                        capturedAuth = req.header("Authorization").orEmpty()
                        capturedReferer = req.header("Referer").orEmpty()
                        capturedBody = Buffer().also { req.body?.writeTo(it) }.readUtf8()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(nextStatusCode)
                            .message("Mock")
                            .body("""{"status":"ok"}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    },
                )
                .build()

            val provider = VkVideoLiveProvider(httpClient = client, ioDispatcher = dispatcher)
            val channel = Channel(
                id = "kuplinov",
                platform = Platform.VK_VIDEO,
                slug = "kuplinov",
                displayName = "Kuplinov",
            )
            val token = PlatformAuthToken(
                platform = Platform.VK_VIDEO,
                token = "  Bearer vk_secret_jwt_token  ",
                username = "viewer",
            )

            // Validation checks before hitting network
            assertTrue(provider.sendChatMessage(channel, "   ", token).isFailure)
            assertTrue(provider.sendChatMessage(channel, "x".repeat(501), token).isFailure)
            assertTrue(
                provider.sendChatMessage(
                    channel,
                    "Привет",
                    PlatformAuthToken(Platform.VK_VIDEO, "   "),
                ).isFailure,
            )

            // 200 OK
            assertTrue(provider.sendChatMessage(channel, "Всем привет!\nКак стрим?", token).isSuccess)
            assertEquals("https://api.live.vkvideo.ru/v1/blog/kuplinov/public_video_stream/chat", capturedUrl)
            assertEquals("Bearer vk_secret_jwt_token", capturedAuth)
            assertEquals("https://live.vkvideo.ru/kuplinov", capturedReferer)
            assertEquals(
                """[{"type":"text","content":"[\"Всем привет! Как стрим?\",\"unstyled\",[]]"}]""",
                capturedBody,
            )

            // 401, 403, 429 mapped to Russian messages
            nextStatusCode = 401
            val err401 = provider.sendChatMessage(channel, "Тест", token).exceptionOrNull()?.message.orEmpty()
            assertTrue(err401.contains("401") && err401.contains("токен"))

            nextStatusCode = 403
            val err403 = provider.sendChatMessage(channel, "Тест", token).exceptionOrNull()?.message.orEmpty()
            assertTrue(err403.contains("403") && err403.contains("запрещён"))

            nextStatusCode = 429
            val err429 = provider.sendChatMessage(channel, "Тест", token).exceptionOrNull()?.message.orEmpty()
            assertTrue(err429.contains("429") && err429.contains("частая"))
        }

    private fun loadFixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "Missing test fixture: $name"
        }.bufferedReader().use { it.readText() }
}
