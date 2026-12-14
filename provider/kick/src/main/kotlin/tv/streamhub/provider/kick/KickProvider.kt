package tv.streamhub.provider.kick

import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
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
import kotlinx.serialization.encodeToString
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import tv.streamhub.core.domain.model.CategoryPage
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamPage
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.domain.provider.CatalogBrowseCapableProvider
import tv.streamhub.core.domain.provider.CatalogFilterCapableProvider
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.network.AppVersionConstants
import tv.streamhub.core.network.NetworkClientFactory
import tv.streamhub.core.network.ensureJsonPayload
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

internal object KickChatSendCodec {
    const val MAX_CHAT_MESSAGE_LENGTH = 500
    private val json = NetworkClientFactory.defaultJson
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun sanitizeChatText(raw: String): String =
        raw.replace("\r", " ")
            .replace("\n", " ")
            .replace("\u0000", "")
            .trim()

    fun sanitizeBearerToken(raw: String): String {
        val stripped = raw
            .replace("\r", "")
            .replace("\n", "")
            .replace("\u0000", "")
            .trim()
        val withoutPrefix = if (stripped.startsWith("Bearer ", ignoreCase = true)) {
            stripped.substring("Bearer ".length).trim()
        } else {
            stripped
        }
        return if (WHITESPACE_REGEX.containsMatchIn(withoutPrefix)) "" else withoutPrefix
    }

    fun buildSendChatPayload(broadcasterUserId: Long, sanitizedText: String): String =
        json.encodeToString(
            KickSendChatRequestDto(
                broadcasterUserId = broadcasterUserId,
                content = sanitizedText,
                type = "user",
            ),
        )
}

class KickProvider(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val officialApiBaseUrl: String = DEFAULT_OFFICIAL_API_BASE_URL,
    webSocketFactory: WebSocket.Factory = httpClient,
    private val authTokenProvider: suspend () -> PlatformAuthToken? = { null },
) : StreamPlatformProvider, CatalogFilterCapableProvider, CatalogBrowseCapableProvider {

    private data class CachedChannelPayload(
        val rawJson: String,
        val fetchedAtMs: Long,
    )

    private val channelCacheLock = Any()
    private val channelCache = LinkedHashMap<String, CachedChannelPayload>(
        MAX_CHANNEL_CACHE_ENTRIES + 1,
        0.75f,
        true,
    )

    private val chatClient = KickPusherChatClient(
        httpClient = httpClient,
        webSocketFactory = webSocketFactory,
        ioDispatcher = ioDispatcher,
        baseUrl = baseUrl,
    )

    override val platform: Platform = Platform.KICK

    override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> =
        getFilteredStreams(limit = limit, language = null, category = null)

    override suspend fun getFilteredStreams(
        limit: Int,
        language: String?,
        category: String?,
    ): Result<List<StreamInfo>> =
        getStreamsPage(limit = limit, language = language, category = category, cursor = null)
            .map { it.streams }

    override suspend fun getTopCategories(
        limit: Int,
        cursor: String?,
    ): Result<CategoryPage> = runCatching {
        val safeLimit = limit.coerceIn(1, MAX_CATALOG_LIMIT)
        val pageNum = cursor?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val pageParam = if (pageNum > 1 || !cursor.isNullOrBlank()) "&page=$pageNum" else ""
        val directParsed = runCatching {
            val raw = executeGet("${baseUrl.trimEnd('/')}/api/v1/subcategories?limit=$safeLimit$pageParam")
            KickParsers.parseSubcategories(raw)
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

        if (directParsed != null && directParsed.categories.isNotEmpty()) {
            val slice = directParsed.categories.take(safeLimit)
            val hasNext = directParsed.hasNextPageHint ?: (directParsed.categories.size >= safeLimit)
            CategoryPage(
                categories = slice,
                nextCursor = if (hasNext) (pageNum + 1).toString() else null,
            )
        } else {
            val catalogStreams = fetchKickCatalogByLanguage(
                normalizedLang = null,
                fetchLimit = MAX_CATALOG_LIMIT,
                pageNum = 1,
                explicitPage = false,
            )
            val allAggregated = KickParsers.aggregateCategoriesFromStreams(catalogStreams)
            val offset = (pageNum - 1) * safeLimit
            val slice = allAggregated.drop(offset).take(safeLimit)
            val hasMore = offset + slice.size < allAggregated.size
            CategoryPage(
                categories = slice,
                nextCursor = if (hasMore && slice.isNotEmpty()) (pageNum + 1).toString() else null,
            )
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getStreamsPage(
        limit: Int,
        language: String?,
        category: String?,
        cursor: String?,
    ): Result<StreamPage> = runCatching {
        val safeLimit = limit.coerceIn(1, MAX_CATALOG_LIMIT)
        val pageNum = cursor?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val explicitPage = !cursor.isNullOrBlank()
        val fetchLimit = if (category.isNullOrBlank()) safeLimit else MAX_CATALOG_LIMIT
        val normalizedLang = language?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val merged = fetchKickCatalogByLanguage(
            normalizedLang = normalizedLang,
            fetchLimit = fetchLimit,
            pageNum = pageNum,
            explicitPage = explicitPage,
        )
        val filtered = if (category.isNullOrBlank()) {
            merged
        } else {
            merged.filter { StreamCategoryMatcher.matches(it.categoryName, category) }
                .sortedByDescending { it.viewerCount }
        }
        val pageStreams = filtered.take(safeLimit)
        val hasMore = if (category.isNullOrBlank()) {
            pageStreams.size >= safeLimit
        } else {
            pageStreams.size >= safeLimit || (merged.size >= fetchLimit && pageStreams.isNotEmpty())
        }
        StreamPage(
            streams = pageStreams,
            nextCursor = if (hasMore) (pageNum + 1).toString() else null,
        )
    }.onFailure { if (it is CancellationException) throw it }

    private suspend fun fetchKickCatalogByLanguage(
        normalizedLang: String?,
        fetchLimit: Int,
        pageNum: Int = 1,
        explicitPage: Boolean = false,
    ): List<StreamInfo> = coroutineScope {
        val cleanBase = baseUrl.trimEnd('/')
        val pageQuery = if (pageNum > 1 || explicitPage) "&page=$pageNum" else ""
        val enUrl = "$cleanBase/stream/livestreams/en?limit=$fetchLimit&sort=desc$pageQuery"
        val ruUrl = "$cleanBase/stream/livestreams/ru?limit=$fetchLimit&sort=desc$pageQuery"
        val primaryDeferred = async(ioDispatcher) {
            when {
                normalizedLang == "en" -> fetchCatalogResult(::executeGet, enUrl, "en")
                pageNum > 1 -> fetchCatalogResult(::executeGet, ruUrl, "ru")
                else -> fetchCatalogResult(::executeGet, "$cleanBase/stream/featured-livestreams/ru", "ru")
            }
        }
        val secondaryDeferred = async(ioDispatcher) {
            when {
                normalizedLang == "ru" && pageNum == 1 -> fetchCatalogResult(::executeGet, ruUrl, "ru")
                normalizedLang == "ru" || normalizedLang == "en" -> Result.success(emptyList())
                else -> fetchCatalogResult(::executeGet, enUrl, "en")
            }
        }
        val primary = primaryDeferred.await()
        val secondary = secondaryDeferred.await()
        if (primary.isFailure && secondary.isFailure) {
            throw primary.exceptionOrNull() ?: IOException("Kick catalog unavailable")
        }
        KickParsers.mergeAndDeduplicateStreams(
            featuredRu = primary.getOrDefault(emptyList()),
            topEn = secondary.getOrDefault(emptyList()),
            limit = MAX_CATALOG_LIMIT * 2,
        )
    }

    override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> = runCatching {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@runCatching emptyList()
        val safeLimit = limit.coerceIn(1, MAX_CATALOG_LIMIT)
        val normalizedSlug = trimmed.lowercase(Locale.ROOT).replace(' ', '-')
        val encodedQuery = URLEncoder.encode(trimmed, UTF_8_NAME)
        val cleanBase = baseUrl.trimEnd('/')

        coroutineScope {
            val directDeferred = async(ioDispatcher) {
                if (VALID_SLUG_REGEX.matches(normalizedSlug)) {
                    val encoded = URLEncoder.encode(normalizedSlug, UTF_8_NAME)
                    fetchChannelDetailOrNull("$cleanBase/api/v2/channels/$encoded")
                        ?.let(KickParsers::mapDetailToChannel)
                } else {
                    null
                }
            }
            val searchApiDeferred = async(ioDispatcher) {
                runCatching {
                    KickSearchParser.parseSearchChannels(
                        executeGet("$cleanBase/api/search?searched_word=$encodedQuery"),
                    )
                }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            }
            val catalogDeferred = async(ioDispatcher) {
                val ruUrl = "$cleanBase/stream/featured-livestreams/ru"
                val enUrl = "$cleanBase/stream/livestreams/en?limit=$SEARCH_CATALOG_SAMPLE&sort=desc"
                val ru = fetchCatalogResult(::executeGet, ruUrl).getOrDefault(emptyList())
                val en = fetchCatalogResult(::executeGet, enUrl).getOrDefault(emptyList())
                KickParsers.mergeAndDeduplicateStreams(ru, en, SEARCH_CATALOG_SAMPLE * 2)
                    .filter { KickParsers.matchesSearchQuery(it, trimmed) }
                    .map { it.channel }
            }
            KickSearchParser.mergeSearchResults(
                direct = directDeferred.await(),
                searchApi = searchApiDeferred.await(),
                catalog = catalogDeferred.await(),
                limit = safeLimit,
            )
        }
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun getFollowedChannels(
        accessToken: String? = null,
        limit: Int = KickOAuthClient.MAX_FOLLOWS_IMPORT,
    ): Result<List<FavoriteChannel>> = runCatching {
        val rawToken = accessToken?.takeIf { it.isNotBlank() }
            ?: authTokenProvider()?.token
            ?: throw IOException("Не выполнен вход в Kick OAuth")
        KickOAuthClient(
            httpClient = httpClient,
            ioDispatcher = ioDispatcher,
            apiBaseUrl = officialApiBaseUrl,
            webBaseUrl = baseUrl,
        ).fetchFollowedChannels(rawToken, limit).getOrThrow()
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> = runCatching {
        val slugs = channelIds
            .map { it.trim().lowercase(Locale.ROOT) }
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
        val slug = channel.slug.ifBlank { channel.id }.trim().lowercase(Locale.ROOT)
        if (slug.isEmpty()) {
            throw IOException("Не указан slug канала Kick")
        }
        val raw = fetchChannelRawCached(slug)
        val sources = KickParsers.parsePlaybackSources(raw)
        if (sources.isEmpty()) {
            throw IOException("Канал ${channel.displayName} сейчас не в эфире или HLS-поток Kick недоступен")
        }
        sources
    }.onFailure { if (it is CancellationException) throw it }

    override fun observeChat(channel: Channel): Flow<ChatMessage> =
        chatClient.observeChat(channel)

    override suspend fun sendChatMessage(
        channel: Channel,
        text: String,
        authToken: PlatformAuthToken,
    ): Result<Unit> = runCatching {
        val sanitizedText = KickChatSendCodec.sanitizeChatText(text)
        require(sanitizedText.isNotEmpty()) { "Сообщение не может быть пустым" }
        require(sanitizedText.length <= KickChatSendCodec.MAX_CHAT_MESSAGE_LENGTH) {
            "Сообщение превышает лимит ${KickChatSendCodec.MAX_CHAT_MESSAGE_LENGTH} символов"
        }

        val cleanToken = KickChatSendCodec.sanitizeBearerToken(authToken.token)
        require(cleanToken.isNotEmpty()) { "Не указан OAuth-токен Kick" }

        val broadcasterUserId = resolveBroadcasterUserId(channel)
        val payloadJson = KickChatSendCodec.buildSendChatPayload(broadcasterUserId, sanitizedText)
        executeOfficialChatPost(
            url = "${officialApiBaseUrl.trimEnd('/')}/public/v1/chat",
            bearerToken = cleanToken,
            jsonBody = payloadJson,
        )
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getChannelVods(channel: Channel, limit: Int): Result<List<VodInfo>> = runCatching {
        val slug = channel.slug.ifBlank { channel.id }.trim().lowercase(Locale.ROOT)
        if (slug.isEmpty()) return@runCatching emptyList()
        val encoded = URLEncoder.encode(slug, UTF_8_NAME)
        val raw = executeGet("${baseUrl.trimEnd('/')}/api/v2/channels/$encoded/videos")
        KickVodAndClipExtractor.parseChannelVods(channel, raw, limit.coerceIn(1, 30))
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun resolveVodSources(vod: VodInfo): Result<List<PlaybackSource>> = runCatching {
        val sources = KickVodAndClipExtractor.buildVodPlaybackSources(vod)
        if (sources.isEmpty()) throw IOException("Поток записи Kick недоступен")
        sources
    }

    override suspend fun getChannelClips(channel: Channel, limit: Int): Result<List<ClipInfo>> = runCatching {
        val slug = channel.slug.ifBlank { channel.id }.trim().lowercase(Locale.ROOT)
        if (slug.isEmpty()) return@runCatching emptyList()
        val encoded = URLEncoder.encode(slug, UTF_8_NAME)
        val raw = executeGet("${baseUrl.trimEnd('/')}/api/v2/channels/$encoded/clips?cursor=0&sort=view&time=month")
        KickVodAndClipExtractor.parseChannelClips(channel, raw, limit.coerceIn(1, 30))
    }.onFailure { if (it is CancellationException) throw it }

    private suspend fun resolveBroadcasterUserId(channel: Channel): Long {
        val directId = channel.externalUserId?.trim()?.toLongOrNull()?.takeIf { it > 0L }
        if (directId != null) return directId

        val slug = channel.slug.ifBlank { channel.id }.trim().lowercase(Locale.ROOT)
        if (slug.isEmpty()) {
            throw IOException("Не указан slug канала Kick")
        }
        val encoded = URLEncoder.encode(slug, UTF_8_NAME)
        val detail = fetchChannelDetailOrNull("${baseUrl.trimEnd('/')}/api/v2/channels/$encoded")
        return detail?.userId?.takeIf { it > 0L }
            ?: throw IOException("Не удалось определить broadcaster_user_id для канала Kick (${channel.displayName})")
    }

    private suspend fun executeOfficialChatPost(
        url: String,
        bearerToken: String,
        jsonBody: String,
    ): Unit = withContext(ioDispatcher) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $bearerToken")
            .header("User-Agent", USER_AGENT)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).executeAsync().use { response ->
            val body = response.body?.readBoundedUtf8().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(mapKickChatHttpError(response.code))
            }
            if (body.isNotBlank()) {
                ensureJsonPayload(body, "Kick Chat API")
            }
        }
    }

    private suspend fun fetchChannelRawCached(slug: String): String {
        val normalized = slug.trim().lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        val cached = synchronized(channelCacheLock) { channelCache[normalized] }
        if (cached != null && now - cached.fetchedAtMs < CHANNEL_CACHE_TTL_MS) {
            return cached.rawJson
        }
        val encoded = URLEncoder.encode(normalized, UTF_8_NAME)
        val raw = executeGet("${baseUrl.trimEnd('/')}/api/v2/channels/$encoded")
        synchronized(channelCacheLock) {
            val expiredKeys = channelCache.entries
                .filter { now - it.value.fetchedAtMs >= CHANNEL_CACHE_TTL_MS }
                .map { it.key }
            expiredKeys.forEach { channelCache.remove(it) }
            if (channelCache.size >= MAX_CHANNEL_CACHE_ENTRIES) {
                channelCache.keys.firstOrNull()?.let { channelCache.remove(it) }
            }
            channelCache[normalized] = CachedChannelPayload(rawJson = raw, fetchedAtMs = now)
        }
        return raw
    }

    private suspend fun fetchChannelDetailOrNull(url: String): KickChannelDetailDto? =
        runCatching {
            val slug = url.substringAfter("/api/v2/channels/", missingDelimiterValue = "")
                .substringBefore('?')
            val raw = if (slug.isNotEmpty()) fetchChannelRawCached(slug) else executeGet(url)
            KickParsers.parseChannelDetail(raw)
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()

    private suspend fun executeGet(url: String): String = withContext(ioDispatcher) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).executeAsync().use { response ->
            val body = response.body?.readBoundedUtf8().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Kick API HTTP ${response.code} for $url")
            }
            ensureJsonPayload(body, "Kick API")
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://kick.com"
        const val DEFAULT_OFFICIAL_API_BASE_URL = "https://api.kick.com"
        internal const val USER_AGENT = AppVersionConstants.USER_AGENT

        private const val UTF_8_NAME = "UTF-8"
        private const val MAX_CATALOG_LIMIT = 50
        private const val SEARCH_CATALOG_SAMPLE = 50
        private const val MAX_CONCURRENT_CHANNEL_CHECKS = 5
        private const val CHANNEL_CACHE_TTL_MS = 45_000L
        private const val MAX_CHANNEL_CACHE_ENTRIES = 32
        private val VALID_SLUG_REGEX = Regex("^[a-z0-9_-]{2,50}$")
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private suspend fun fetchCatalogResult(
    fetchRaw: suspend (String) -> String,
    url: String,
    defaultLanguage: String = "",
): Result<List<StreamInfo>> = runCatching {
    KickParsers.parseLivestreamCatalog(fetchRaw(url), defaultLanguage)
}.onFailure { if (it is CancellationException) throw it }

private fun mapKickChatHttpError(code: Int): String = when (code) {
    401 -> "Ошибка авторизации Kick API (401): проверьте OAuth-токен"
    403 -> "Доступ к отправке сообщений в чат Kick запрещён (403): проверьте права chat:write"
    429 -> "Слишком частая отправка сообщений в чат Kick (429)"
    else -> "Не удалось отправить сообщение в чат Kick (HTTP $code)"
}
