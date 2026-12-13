package tv.streamhub.provider.vkvideo

import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import tv.streamhub.core.domain.model.CategoryPage
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.ClipInfo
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

internal object VkChatSendCodec {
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

    fun buildChatBlocksPayload(sanitizedText: String): String {
        val innerTuple = buildJsonArray {
            add(JsonPrimitive(sanitizedText))
            add(JsonPrimitive("unstyled"))
            add(JsonArray(emptyList()))
        }
        val encodedTuple = json.encodeToString(JsonArray.serializer(), innerTuple)
        return json.encodeToString(
            listOf(
                VkOutgoingChatBlockDto(
                    type = "text",
                    content = encodedTuple,
                ),
            ),
        )
    }

    fun extractBodyErrorOrNull(rawBody: String): String? {
        val trimmed = rawBody.trim()
        if (!trimmed.startsWith("{")) return null
        val dto = runCatching { json.decodeFromString<VkChatSendErrorDto>(trimmed) }.getOrNull()
        val code = dto?.error?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val desc = dto.errorDescription?.trim()?.takeIf { it.isNotEmpty() }
        return desc ?: "Ошибка чата VK Видео Live: $code"
    }
}

class VkVideoLiveProvider(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val baseUrl: String = DEFAULT_BASE_URL,
    webSocketFactory: WebSocket.Factory = httpClient,
) : StreamPlatformProvider, CatalogFilterCapableProvider, CatalogBrowseCapableProvider {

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
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getFilteredStreams(
        limit: Int,
        language: String?,
        category: String?,
    ): Result<List<StreamInfo>> {
        val normalizedLang = language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (normalizedLang != null && normalizedLang != "ru") {
            return Result.success(emptyList())
        }
        if (category.isNullOrBlank()) {
            return getTopStreams(limit)
        }
        return getStreamsPage(limit = limit, language = language, category = category, cursor = null)
            .map { it.streams }
    }

    override suspend fun getTopCategories(
        limit: Int,
        cursor: String?,
    ): Result<CategoryPage> = runCatching {
        val safeLimit = limit.coerceIn(1, MAX_LIMIT)
        val offset = cursor?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val offsetParam = if (offset > 0 || !cursor.isNullOrBlank()) "&offset=$offset" else ""
        val directCategories = runCatching {
            val raw = executeGet(
                "${baseUrl.trimEnd('/')}/catalog/public_video_streams/categories/?limit=$safeLimit$offsetParam",
            )
            VkVideoParser.parseCategoriesCatalog(raw)
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())

        if (directCategories.isNotEmpty()) {
            val page = directCategories.take(safeLimit)
            val nextCursor = if (directCategories.size >= safeLimit) (offset + page.size).toString() else null
            CategoryPage(categories = page, nextCursor = nextCursor)
        } else {
            val (topRaw, activeRaw) = coroutineScope {
                val topDef = async(ioDispatcher) {
                    runCatching {
                        executeGet("${baseUrl.trimEnd('/')}/catalog/public_video_streams/top/?limit=$MAX_LIMIT")
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                }
                val activeDef = async(ioDispatcher) {
                    runCatching {
                        executeGet("${baseUrl.trimEnd('/')}/catalog/public_video_streams/active/?limit=$MAX_LIMIT")
                    }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                }
                topDef.await() to activeDef.await()
            }
            if (topRaw == null && activeRaw == null) {
                throw IOException("Не удалось загрузить каталог категорий VK Видео Live")
            }
            val allAggregated = VkVideoParser.aggregateCategoriesFromTopStreams(
                listOfNotNull(topRaw, activeRaw),
            )
            val page = allAggregated.drop(offset).take(safeLimit)
            val hasMore = offset + page.size < allAggregated.size
            val nextCursor = if (hasMore && page.isNotEmpty()) (offset + page.size).toString() else null
            CategoryPage(categories = page, nextCursor = nextCursor)
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getStreamsPage(
        limit: Int,
        language: String?,
        category: String?,
        cursor: String?,
    ): Result<StreamPage> {
        val normalizedLang = language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (normalizedLang != null && normalizedLang != "ru") {
            return Result.success(StreamPage(emptyList(), null))
        }
        return runCatching {
            val safeLimit = limit.coerceIn(1, MAX_LIMIT)
            val offset = cursor?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val offsetParam = if (offset > 0 || !cursor.isNullOrBlank()) "&offset=$offset" else ""

            val page = if (category.isNullOrBlank()) {
                val topBody = executeGet(
                    "${baseUrl.trimEnd('/')}/catalog/public_video_streams/top/?limit=$safeLimit$offsetParam",
                )
                val parsedTop = VkVideoParser.parseTopStreams(topBody)
                if (parsedTop.isNotEmpty()) {
                    parsedTop.take(safeLimit)
                } else {
                    val activeBody = executeGet(
                        "${baseUrl.trimEnd('/')}/catalog/public_video_streams/active/?limit=$safeLimit$offsetParam",
                    )
                    VkVideoParser.parseTopStreams(activeBody).take(safeLimit)
                }
            } else {
                fetchCategoryStreamsSlice(category = category, safeLimit = safeLimit, offsetParam = offsetParam)
            }
            val nextCursor = if (page.size >= safeLimit) (offset + page.size).toString() else null
            StreamPage(streams = page, nextCursor = nextCursor)
        }.onFailure { if (it is CancellationException) throw it }
    }

    private suspend fun fetchCategoryStreamsSlice(
        category: String,
        safeLimit: Int,
        offsetParam: String,
    ): List<StreamInfo> = coroutineScope {
        val topDeferred = async(ioDispatcher) {
            runCatching {
                val topUrl = "${baseUrl.trimEnd('/')}/catalog/public_video_streams/top/?limit=$MAX_LIMIT$offsetParam"
                VkVideoParser.parseTopStreams(executeGet(topUrl))
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        }
        val activeDeferred = async(ioDispatcher) {
            runCatching {
                VkVideoParser.parseTopStreams(
                    executeGet(
                        "${baseUrl.trimEnd('/')}/catalog/public_video_streams/active/?limit=$MAX_LIMIT$offsetParam",
                    ),
                )
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        }
        val merged = LinkedHashMap<String, StreamInfo>()
        (topDeferred.await() + activeDeferred.await()).forEach { stream ->
            val key = stream.channel.canonicalId
            if (key !in merged) {
                merged[key] = stream
            }
        }
        merged.values
            .filter { StreamCategoryMatcher.matches(it.categoryName, category) }
            .sortedByDescending { it.viewerCount }
            .take(safeLimit)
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
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> = runCatching {
        val uniqueSlugs = channelIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueSlugs.isEmpty()) return@runCatching emptyList()
        val semaphore = Semaphore(MAX_CONCURRENT_CHANNEL_CHECKS)
        coroutineScope {
            uniqueSlugs.map { slug ->
                async(ioDispatcher) {
                    semaphore.withPermit {
                        val encodedSlug = encodeSlugPath(slug)
                        runCatching {
                            val body = executeGet("$baseUrl/blog/$encodedSlug/public_video_stream")
                            VkVideoParser.parseBlogStreamInfo(slug, body)
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> = runCatching {
        val slug = channel.slug.ifBlank { channel.id }.trim()
        val encodedSlug = encodeSlugPath(slug)
        val body = executeGet("$baseUrl/blog/$encodedSlug/public_video_stream")
        val sources = VkVideoParser.parsePlaybackSources(slug, body)
        if (sources.isEmpty()) {
            throw IOException("Канал ${channel.displayName} сейчас не в эфире или HLS-поток недоступен")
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
        val slug = channel.slug.ifBlank { channel.id }
            .replace("\r", "")
            .replace("\n", "")
            .trim()
        require(slug.isNotEmpty()) { "Не указан канал VK Видео Live" }

        val sanitizedText = VkChatSendCodec.sanitizeChatText(text)
        require(sanitizedText.isNotEmpty()) { "Сообщение не может быть пустым" }
        require(sanitizedText.length <= VkChatSendCodec.MAX_CHAT_MESSAGE_LENGTH) {
            "Сообщение превышает лимит ${VkChatSendCodec.MAX_CHAT_MESSAGE_LENGTH} символов"
        }

        val cleanToken = VkChatSendCodec.sanitizeBearerToken(authToken.token)
        require(cleanToken.isNotEmpty()) { "Не указан токен авторизации VK Видео Live" }

        val encodedSlug = encodeSlugPath(slug)
        val payloadJson = VkChatSendCodec.buildChatBlocksPayload(sanitizedText)
        executeChatPost(
            url = "${baseUrl.trimEnd('/')}/blog/$encodedSlug/public_video_stream/chat",
            refererSlug = encodedSlug,
            bearerToken = cleanToken,
            jsonBody = payloadJson,
        )
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getChannelVods(channel: Channel, limit: Int): Result<List<VodInfo>> = runCatching {
        val slug = channel.slug.ifBlank { channel.id }.trim()
        if (slug.isEmpty()) return@runCatching emptyList()
        val encoded = encodeSlugPath(slug)
        val safeLimit = limit.coerceIn(1, 30)
        val raw = executeGet("${baseUrl.trimEnd('/')}/blog/$encoded/public_video_stream/record/?limit=$safeLimit")
        VkVodAndClipExtractor.parseChannelVods(channel, raw, safeLimit)
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun resolveVodSources(vod: VodInfo): Result<List<PlaybackSource>> = runCatching {
        val direct = VkVodAndClipExtractor.buildVodPlaybackSources(vod)
        if (direct.isNotEmpty()) return@runCatching direct
        val slug = vod.channel.slug.ifBlank { vod.channel.id }.trim()
        val vodId = vod.id.trim()
        if (slug.isEmpty() || vodId.isEmpty()) {
            throw IOException("Поток записи VK Видео Live недоступен")
        }
        val encodedSlug = encodeSlugPath(slug)
        val encodedVodId = encodeSlugPath(vodId)
        val detailRaw = executeGet(
            "${baseUrl.trimEnd('/')}/blog/$encodedSlug/public_video_stream/record/$encodedVodId",
        )
        val resolvedUrl = VkVodAndClipExtractor.parseVodDetailPlaybackUrl(detailRaw)
        val sources = VkVodAndClipExtractor.buildVodPlaybackSources(resolvedUrl)
        if (sources.isEmpty()) throw IOException("Поток записи VK Видео Live недоступен")
        sources
    }.onFailure { if (it is CancellationException) throw it }

    override suspend fun getChannelClips(channel: Channel, limit: Int): Result<List<ClipInfo>> = runCatching {
        val slug = channel.slug.ifBlank { channel.id }.trim()
        if (slug.isEmpty()) return@runCatching emptyList()
        val encoded = encodeSlugPath(slug)
        val safeLimit = limit.coerceIn(1, 30)
        val raw = runCatching {
            executeGet("${baseUrl.trimEnd('/')}/blog/$encoded/public_video_stream/clip/?limit=$safeLimit")
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            if (err.message?.contains("HTTP 404") == true) return@runCatching emptyList()
            throw err
        }
        VkVodAndClipExtractor.parseChannelClips(channel, raw, safeLimit)
    }.onFailure { if (it is CancellationException) throw it }

    private fun encodeSlugPath(slug: String): String =
        URLEncoder.encode(slug, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private suspend fun executeGet(url: String): String = withContext(ioDispatcher) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Referer", "https://live.vkvideo.ru/")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).executeAsync().use { response ->
            val body = response.body?.readBoundedUtf8().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("VK Видео Live API HTTP ${response.code} for $url")
            }
            ensureJsonPayload(body, "VK Видео Live API")
        }
    }

    private suspend fun executeChatPost(
        url: String,
        refererSlug: String,
        bearerToken: String,
        jsonBody: String,
    ): Unit = withContext(ioDispatcher) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $bearerToken")
            .header("Origin", "https://live.vkvideo.ru")
            .header("Referer", "https://live.vkvideo.ru/$refererSlug")
            .header("User-Agent", USER_AGENT)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).executeAsync().use { response ->
            val body = response.body?.readBoundedUtf8().orEmpty()
            if (!response.isSuccessful) {
                throw IOException(mapVkChatHttpError(response.code))
            }
            if (body.isNotBlank()) {
                ensureJsonPayload(body, "VK Видео Live Chat")
            }
            val bodyError = VkChatSendCodec.extractBodyErrorOrNull(body)
            if (bodyError != null) {
                throw IOException(bodyError)
            }
        }
    }

    private fun mapVkChatHttpError(code: Int): String = when (code) {
        401 -> "Ошибка авторизации VK Видео Live (401): проверьте токен"
        403 -> "Доступ к отправке сообщений в чат VK Видео Live запрещён (403)"
        429 -> "Слишком частая отправка сообщений в чат VK Видео Live (429)"
        else -> "Не удалось отправить сообщение в чат VK Видео Live (HTTP $code)"
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.live.vkvideo.ru/v1"
        private const val MAX_LIMIT = 50
        private const val MAX_CONCURRENT_CHANNEL_CHECKS = 5
        internal const val USER_AGENT = AppVersionConstants.USER_AGENT
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
