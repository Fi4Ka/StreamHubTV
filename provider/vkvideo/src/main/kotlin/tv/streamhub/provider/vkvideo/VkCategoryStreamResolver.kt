package tv.streamhub.provider.vkvideo

import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo

internal class VkCategoryStreamResolver(
    private val baseUrl: String,
    private val ioDispatcher: CoroutineDispatcher,
    private val maxLimit: Int,
    private val fetchBody: suspend (String) -> String,
) {
    private val categoryIdCache = ConcurrentHashMap<String, String>()

    fun rememberRawStreamsCategories(rawJson: String) {
        rememberCategoryIds(VkVideoParser.extractCategoryIdsFromRawStreams(rawJson))
    }

    fun rememberCategories(categories: List<CategoryInfo>) {
        categories.forEach { cat ->
            val id = cat.id.trim()
            val name = cat.name.trim()
            if (name.isNotEmpty() && VK_SERVER_CATEGORY_ID_REGEX.matches(id)) {
                rememberCategoryIds(
                    mapOf(
                        StreamCategoryMatcher.canonicalKey(name) to id,
                        name.lowercase(Locale.ROOT) to id,
                    ),
                )
            }
        }
    }

    suspend fun loadAggregatedFallbackCategories(): List<CategoryInfo> {
        val cleanBase = baseUrl.trimEnd('/')
        val (topRaw, activeRaw) = coroutineScope {
            val topDef = async(ioDispatcher) {
                fetchOptionalBody("$cleanBase/catalog/public_video_streams/top/?limit=$maxLimit")
            }
            val activeDef = async(ioDispatcher) {
                fetchOptionalBody("$cleanBase/catalog/public_video_streams/active/?limit=$maxLimit")
            }
            topDef.await() to activeDef.await()
        }
        if (topRaw == null && activeRaw == null) {
            throw IOException("Не удалось загрузить каталог категорий VK Видео Live")
        }
        val payloads = listOfNotNull(topRaw, activeRaw)
        payloads.forEach(::rememberRawStreamsCategories)
        return VkVideoParser.aggregateCategoriesFromTopStreams(payloads)
    }

    private suspend fun fetchOptionalBody(url: String): String? =
        runCatching { fetchBody(url) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrNull()

    suspend fun fetchCategoryStreamsSlice(
        category: String,
        safeLimit: Int,
        offsetParam: String,
    ): List<StreamInfo> {
        val serverStreams = fetchServerCategoryStreamsOrNull(category, safeLimit, offsetParam)
        if (!serverStreams.isNullOrEmpty()) {
            return serverStreams.take(safeLimit)
        }
        return fetchFallbackMergedCategoryStreams(category, safeLimit, offsetParam)
    }

    private suspend fun fetchFallbackMergedCategoryStreams(
        category: String,
        safeLimit: Int,
        offsetParam: String,
    ): List<StreamInfo> = coroutineScope {
        val cleanBase = baseUrl.trimEnd('/')
        val topDeferred = async(ioDispatcher) {
            runCatching {
                val raw = fetchBody("$cleanBase/catalog/public_video_streams/top/?limit=$maxLimit$offsetParam")
                rememberRawStreamsCategories(raw)
                VkVideoParser.parseTopStreams(raw)
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        }
        val activeDeferred = async(ioDispatcher) {
            runCatching {
                val raw = fetchBody("$cleanBase/catalog/public_video_streams/active/?limit=$maxLimit$offsetParam")
                rememberRawStreamsCategories(raw)
                VkVideoParser.parseTopStreams(raw)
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

    private suspend fun fetchServerCategoryStreamsOrNull(
        category: String,
        safeLimit: Int,
        offsetParam: String,
    ): List<StreamInfo>? {
        val cleanBase = baseUrl.trimEnd('/')
        val categoryId = resolveServerCategoryId(category) ?: return null
        val encodedId = URLEncoder.encode(categoryId, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val candidateUrls = listOf(
            "$cleanBase/catalog/public_video_streams/category/$encodedId/?limit=$safeLimit$offsetParam",
            "$cleanBase/catalog/public_video_streams/top/?category_id=$encodedId&limit=$safeLimit$offsetParam",
        )
        for (url in candidateUrls) {
            val matched = runCatching {
                val raw = fetchBody(url)
                rememberRawStreamsCategories(raw)
                VkVideoParser.parseCategoryStreams(raw, fallbackCategoryName = category)
                    .filter { StreamCategoryMatcher.matches(it.categoryName, category) }
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            if (matched.isNotEmpty()) {
                return matched
            }
        }
        return null
    }

    private suspend fun resolveServerCategoryId(category: String): String? {
        val trimmed = category.trim()
        if (trimmed.isEmpty()) return null
        val canonical = StreamCategoryMatcher.canonicalKey(trimmed)
        val cached = categoryIdCache[canonical] ?: categoryIdCache[trimmed.lowercase(Locale.ROOT)]
        return when {
            !cached.isNullOrBlank() -> cached
            VK_UUID_CATEGORY_REGEX.matches(trimmed) -> trimmed
            else -> searchServerCategoryId(trimmed)
        }
    }

    private suspend fun searchServerCategoryId(trimmed: String): String? {
        val cleanBase = baseUrl.trimEnd('/')
        val queries = listOf(trimmed, StreamCategoryMatcher.displayLabel(trimmed)).distinct()
        var foundId: String? = null
        for (query in queries) {
            if (foundId != null) break
            val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
            val discovered = runCatching {
                val raw = fetchBody("$cleanBase/search/public_video_stream/category/?search_query=$encoded&limit=10")
                VkVideoParser.parseCategoriesCatalog(raw)
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
            rememberCategories(discovered)
            foundId = discovered.firstOrNull { cat ->
                VK_SERVER_CATEGORY_ID_REGEX.matches(cat.id) && StreamCategoryMatcher.matches(cat.name, trimmed)
            }?.id
        }
        return foundId
    }

    private fun rememberCategoryIds(entries: Map<String, String>) {
        if (entries.isEmpty()) return
        if (categoryIdCache.size > MAX_CACHED_CATEGORIES) {
            categoryIdCache.clear()
        }
        entries.forEach { (key, id) ->
            if (key.isNotBlank() && VK_SERVER_CATEGORY_ID_REGEX.matches(id)) {
                categoryIdCache[key] = id
            }
        }
    }

    companion object {
        private const val MAX_CACHED_CATEGORIES = 256
        private val VK_SERVER_CATEGORY_ID_REGEX = Regex("^[A-Za-z0-9_-]{2,64}$")
        private val VK_UUID_CATEGORY_REGEX =
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
    }
}
