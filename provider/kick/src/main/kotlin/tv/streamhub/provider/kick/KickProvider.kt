package tv.streamhub.provider.kick

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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

class KickProvider(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val baseUrl: String = DEFAULT_BASE_URL,
    webSocketFactory: WebSocket.Factory = httpClient,
) : StreamPlatformProvider {

    private val chatClient = KickPusherChatClient(
        httpClient = httpClient,
        webSocketFactory = webSocketFactory,
        ioDispatcher = ioDispatcher,
        baseUrl = baseUrl,
    )

    override val platform: Platform = Platform.KICK

    override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> = runCatching {
        val safeLimit = limit.coerceIn(1, MAX_CATALOG_LIMIT)
        coroutineScope {
            val ruDeferred = async(ioDispatcher) {
                fetchCatalogResult("$baseUrl/stream/featured-livestreams/ru")
            }
            val enDeferred = async(ioDispatcher) {
                fetchCatalogResult("$baseUrl/stream/livestreams/en?limit=$safeLimit&sort=desc")
            }
            val ruResult = ruDeferred.await()
            val enResult = enDeferred.await()

            if (ruResult.isFailure && enResult.isFailure) {
                throw ruResult.exceptionOrNull() ?: IOException("Kick catalog unavailable")
            }

            KickParsers.mergeAndDeduplicateStreams(
                featuredRu = ruResult.getOrDefault(emptyList()),
                topEn = enResult.getOrDefault(emptyList()),
                limit = safeLimit,
            )
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> = runCatching {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@runCatching emptyList()
        val safeLimit = limit.coerceIn(1, MAX_CATALOG_LIMIT)
        val normalizedSlug = trimmed.lowercase().replace(' ', '-')

        coroutineScope {
            val directDeferred = async(ioDispatcher) {
                if (VALID_SLUG_REGEX.matches(normalizedSlug)) {
                    val encoded = URLEncoder.encode(normalizedSlug, UTF_8_NAME)
                    fetchChannelDetailOrNull("$baseUrl/api/v2/channels/$encoded")
                        ?.let(KickParsers::mapDetailToChannel)
                } else {
                    null
                }
            }
            val catalogDeferred = async(ioDispatcher) {
                val ru = fetchCatalogResult("$baseUrl/stream/featured-livestreams/ru").getOrDefault(emptyList())
                val en = fetchCatalogResult("$baseUrl/stream/livestreams/en?limit=$SEARCH_CATALOG_SAMPLE&sort=desc")
                    .getOrDefault(emptyList())
                KickParsers.mergeAndDeduplicateStreams(ru, en, SEARCH_CATALOG_SAMPLE * 2)
                    .filter { KickParsers.matchesSearchQuery(it, trimmed) }
                    .map { it.channel }
            }

            val merged = LinkedHashMap<String, Channel>()
            directDeferred.await()?.let { direct -> merged[direct.canonicalId] = direct }
            catalogDeferred.await().forEach { ch ->
                if (ch.canonicalId !in merged) {
                    merged[ch.canonicalId] = ch
                }
            }
            merged.values.take(safeLimit)
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> = runCatching {
        val slugs = channelIds
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (slugs.isEmpty()) return@runCatching emptyList()

        val semaphore = Semaphore(MAX_CONCURRENT_CHANNEL_CHECKS)
        coroutineScope {
            slugs.map { slug ->
                async(ioDispatcher) {
                    semaphore.withPermit {
                        val encoded = URLEncoder.encode(slug, UTF_8_NAME)
                        fetchChannelDetailOrNull("$baseUrl/api/v2/channels/$encoded")
                            ?.let(KickParsers::mapDetailToLiveStreamInfo)
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> = runCatching {
        val slug = channel.slug.ifBlank { channel.id }.trim().lowercase()
        if (slug.isEmpty()) {
            throw IOException("Не указан slug канала Kick")
        }
        val encoded = URLEncoder.encode(slug, UTF_8_NAME)
        val raw = executeGet("$baseUrl/api/v2/channels/$encoded")
        val sources = KickParsers.parsePlaybackSources(raw)
        if (sources.isEmpty()) {
            throw IOException("Канал ${channel.displayName} сейчас не в эфире или HLS-поток Kick недоступен")
        }
        sources
    }.onFailure { if (it is CancellationException) throw it }

    override fun observeChat(channel: Channel): Flow<ChatMessage> =
        chatClient.observeChat(channel)

    private suspend fun fetchCatalogResult(url: String): Result<List<StreamInfo>> =
        runCatching {
            val raw = executeGet(url)
            KickParsers.parseLivestreamCatalog(raw)
        }.onFailure { if (it is CancellationException) throw it }

    private suspend fun fetchChannelDetailOrNull(url: String): KickChannelDetailDto? =
        runCatching {
            val raw = executeGet(url)
            KickParsers.parseChannelDetail(raw)
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    private suspend fun executeGet(url: String): String = withContext(ioDispatcher) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Kick API HTTP ${response.code} for $url")
            }
            body
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://kick.com"
        internal const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Android TV) StreamHubTV/0.4"

        private const val UTF_8_NAME = "UTF-8"
        private const val MAX_CATALOG_LIMIT = 50
        private const val SEARCH_CATALOG_SAMPLE = 50
        private const val MAX_CONCURRENT_CHANNEL_CHECKS = 5
        private val VALID_SLUG_REGEX = Regex("^[a-z0-9_-]{2,50}$")
    }
}
