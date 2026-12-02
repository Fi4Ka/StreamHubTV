package tv.streamhub.provider.vkvideo

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.network.NetworkClientFactory
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class VkVideoLiveProvider(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val baseUrl: String = DEFAULT_BASE_URL,
    webSocketFactory: WebSocket.Factory = httpClient,
) : StreamPlatformProvider {

    private val chatClient = VkVideoChatClient(
        httpClient = httpClient,
        webSocketFactory = webSocketFactory,
        ioDispatcher = ioDispatcher,
        baseUrl = baseUrl,
    )

    override val platform: Platform = Platform.VK_VIDEO

    override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> = runCatching {
        val safeLimit = limit.coerceIn(1, MAX_LIMIT)
        val topBody = executeGet("$baseUrl/catalog/public_video_streams/top/?limit=$safeLimit")
        val parsedTop = VkVideoParser.parseTopStreams(topBody)
        if (parsedTop.isNotEmpty()) {
            parsedTop
        } else {
            val activeBody = executeGet("$baseUrl/catalog/public_video_streams/active/?limit=$safeLimit")
            VkVideoParser.parseTopStreams(activeBody)
        }
    }

    override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> = runCatching {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@runCatching emptyList()
        }
        val encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8.name())
        val safeLimit = limit.coerceIn(1, MAX_LIMIT)
        val body = executeGet("$baseUrl/search/public_video_stream/blog/?search_query=$encoded&limit=$safeLimit")
        VkVideoParser.parseSearchChannels(body)
    }

    override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> = runCatching {
        if (channelIds.isEmpty()) return@runCatching emptyList()
        coroutineScope {
            channelIds.distinct().map { slug ->
                async(ioDispatcher) {
                    runCatching {
                        val body = executeGet("$baseUrl/blog/$slug/public_video_stream")
                        VkVideoParser.parseBlogStreamInfo(slug, body)
                    }.getOrNull()
                }
            }.awaitAll().filterNotNull()
        }
    }

    override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> = runCatching {
        val slug = channel.slug.ifBlank { channel.id }
        val body = executeGet("$baseUrl/blog/$slug/public_video_stream")
        val sources = VkVideoParser.parsePlaybackSources(slug, body)
        if (sources.isEmpty()) {
            throw IOException("Канал ${channel.displayName} сейчас не в эфире или HLS-поток недоступен")
        }
        sources
    }

    override fun observeChat(channel: Channel): Flow<ChatMessage> =
        chatClient.observeChat(channel)

    private suspend fun executeGet(url: String): String = withContext(ioDispatcher) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Referer", "https://live.vkvideo.ru/")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("VK Видео Live API HTTP ${response.code} for $url")
            }
            body
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.live.vkvideo.ru/v1"
        private const val MAX_LIMIT = 50
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Android TV) AppleWebKit/537.36 StreamHubTV/0.1"
    }
}
