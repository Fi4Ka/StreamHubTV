package tv.streamhub.provider.twitch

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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.VodChatChunk
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.domain.provider.CatalogFilterCapableProvider
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.network.NetworkClientFactory
import java.io.IOException
import kotlin.random.Random

class TwitchProvider(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val gqlUrl: String = DEFAULT_GQL_URL,
    private val usherBaseUrl: String = DEFAULT_USHER_BASE_URL,
    webSocketFactory: WebSocket.Factory = httpClient,
    private val authTokenProvider: suspend () -> PlatformAuthToken? = { null },
) : StreamPlatformProvider, CatalogFilterCapableProvider {

    private val chatClient = TwitchIrcChatClient(webSocketFactory = webSocketFactory)

    override val platform: Platform = Platform.TWITCH

    override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> =
        getFilteredStreams(limit = limit, language = null, category = null)

    override suspend fun getFilteredStreams(
        limit: Int,
        language: String?,
        category: String?,
    ): Result<List<StreamInfo>> = runCatching {
        val safeLimit = limit.coerceIn(1, MAX_GQL_LIMIT)
        val rawResponse = executeGqlPost(
            TwitchQueries.buildTopStreamsBody(limit = safeLimit, language = language, category = category),
        )
        TwitchParsers.parseTopStreams(rawResponse, defaultLanguage = language.orEmpty())
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> = runCatching {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@runCatching emptyList()
        val safeLimit = limit.coerceIn(1, MAX_GQL_LIMIT)
        val rawResponse = executeGqlPost(TwitchQueries.buildSearchBody(trimmed))
        TwitchParsers.parseSearchChannels(rawResponse, safeLimit)
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> = runCatching {
        val normalizedLogins = channelIds
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (normalizedLogins.isEmpty()) return@runCatching emptyList()

        val batches = normalizedLogins.chunked(GQL_BATCH_CHUNK_SIZE)
        val semaphore = Semaphore(MAX_CONCURRENT_CHANNEL_CHECKS)
        coroutineScope {
            batches.map { batch ->
                async(ioDispatcher) {
                    semaphore.withPermit {
                        fetchChannelLiveStreamsBatch(batch)
                    }
                }
            }.awaitAll().flatten()
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> = runCatching {
        val login = channel.slug.ifBlank { channel.id }.trim().lowercase()
        if (login.isEmpty()) {
            throw IOException("Не указан логин канала Twitch")
        }
        val requestBody = TwitchQueries.buildPlaybackTokenBody(login)
        val savedOAuth = resolveGqlCompatibleOAuthToken()
        val authedToken = savedOAuth?.let { oauth ->
            runCatching {
                TwitchParsers.parsePlaybackAccessToken(executeGqlPost(requestBody, oauthToken = oauth))
            }.getOrNull()
        }
        val token = authedToken
            ?: TwitchParsers.parsePlaybackAccessToken(executeGqlPost(requestBody))
            ?: throw IOException("Канал ${channel.displayName} сейчас не в эфире или токен потока недоступен")

        val masterUrl = TwitchParsers.buildUsherMasterPlaylistUrl(
            login = login,
            token = token,
            randomNonce = Random.nextInt(100_000, 1_000_000),
            usherBaseUrl = usherBaseUrl,
        )
        listOf(TwitchParsers.buildPlaybackSource(masterUrl))
    }.onFailure { if (it is CancellationException) throw it }

    override fun observeChat(channel: Channel): Flow<ChatMessage> =
        chatClient.observeChat(channel)

    override suspend fun sendChatMessage(
        channel: Channel,
        text: String,
        authToken: PlatformAuthToken,
    ): Result<Unit> = chatClient.sendChatMessage(
        channel = channel,
        text = text,
        authToken = authToken,
    )

    override suspend fun getChannelVods(channel: Channel, limit: Int): Result<List<VodInfo>> = runCatching {
        val login = channel.slug.ifBlank { channel.id }.trim().lowercase()
        if (login.isEmpty()) return@runCatching emptyList()
        val raw = executeGqlPost(TwitchVodAndClipExtractor.buildChannelVodsBody(login, limit.coerceIn(1, 30)))
        TwitchVodAndClipExtractor.parseChannelVods(channel, raw)
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun resolveVodSources(vod: VodInfo): Result<List<PlaybackSource>> = runCatching {
        val vodId = vod.id.trim()
        if (vodId.isEmpty()) throw IOException("Не указан ID записи Twitch")
        val body = TwitchVodAndClipExtractor.buildVodPlaybackTokenBody(vodId)
        val savedOAuth = resolveGqlCompatibleOAuthToken()
        val authedSource = savedOAuth?.let { oauth ->
            runCatching {
                TwitchVodAndClipExtractor.parseVodPlaybackSource(
                    vodId = vodId,
                    rawJson = executeGqlPost(body, oauthToken = oauth),
                    randomNonce = Random.nextInt(100_000, 1_000_000),
                    usherBaseUrl = usherBaseUrl,
                )
            }.getOrNull()
        }
        val source = authedSource ?: TwitchVodAndClipExtractor.parseVodPlaybackSource(
            vodId = vodId,
            rawJson = executeGqlPost(body),
            randomNonce = Random.nextInt(100_000, 1_000_000),
            usherBaseUrl = usherBaseUrl,
        ) ?: throw IOException("Не удалось получить HLS-поток для записи Twitch #$vodId")
        listOf(source)
    }.onFailure { if (it is CancellationException) throw it }

    private suspend fun resolveGqlCompatibleOAuthToken(): String? {
        val stored = runCatching { authTokenProvider() }.getOrNull() ?: return null
        val clientId = stored.clientId.trim()
        val compatible = clientId.isEmpty() || clientId.equals(PUBLIC_WEB_CLIENT_ID, ignoreCase = true)
        if (!compatible) return null
        return stored.token.trim()
            .removePrefix("oauth:")
            .removePrefix("Bearer ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    override suspend fun fetchVodChatChunk(
        vod: VodInfo,
        offsetSeconds: Long,
        cursor: String?,
    ): Result<VodChatChunk> = runCatching {
        val raw = executeGqlPost(
            TwitchVodAndClipExtractor.buildVodChatChunkBody(vod.id.trim(), offsetSeconds, cursor),
        )
        TwitchVodAndClipExtractor.parseVodChatChunk(vod, raw)
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getChannelClips(channel: Channel, limit: Int): Result<List<ClipInfo>> = runCatching {
        val login = channel.slug.ifBlank { channel.id }.trim().lowercase()
        if (login.isEmpty()) return@runCatching emptyList()
        val raw = executeGqlPost(TwitchVodAndClipExtractor.buildChannelClipsBody(login, limit.coerceIn(1, 30)))
        TwitchVodAndClipExtractor.parseChannelClips(channel, raw)
    }.onFailure { if (it is CancellationException) throw it }

    private suspend fun fetchChannelLiveStreamsBatch(logins: List<String>): List<StreamInfo> =
        runCatching {
            val raw = executeGqlPost(TwitchQueries.buildUserStreamBatchBody(logins))
            TwitchParsers.parseUserLiveStreamsBatch(raw)
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

    private suspend fun executeGqlPost(
        jsonBody: String,
        oauthToken: String? = null,
    ): String = withContext(ioDispatcher) {
        val requestBuilder = Request.Builder()
            .url(gqlUrl)
            .header("Client-ID", PUBLIC_WEB_CLIENT_ID)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.twitch.tv")
            .header("Referer", "https://www.twitch.tv/")
            .header("User-Agent", USER_AGENT)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
        if (!oauthToken.isNullOrBlank()) {
            requestBuilder.header("Authorization", "OAuth $oauthToken")
        }
        val request = requestBuilder.build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Twitch GQL HTTP ${response.code}")
            }
            body
        }
    }

    companion object {
        const val DEFAULT_GQL_URL = "https://gql.twitch.tv/gql"
        const val DEFAULT_USHER_BASE_URL = "https://usher.ttvnw.net"
        const val PUBLIC_WEB_CLIENT_ID = "kimne78kx3ncx6brgo4mv6wki5h1ko"
        internal const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Android TV) AppleWebKit/537.36 StreamHubTV/1.2.2"

        private const val MAX_GQL_LIMIT = 100
        private const val GQL_BATCH_CHUNK_SIZE = 25
        private const val MAX_CONCURRENT_CHANNEL_CHECKS = 5
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
