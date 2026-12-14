package tv.streamhub.provider.vkvideo

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.network.NetworkClientFactory

internal object VkVideoParser {
    private val json: Json = NetworkClientFactory.defaultJson

    private val streamTypePriority = listOf(
        "live_hls",
        "hls",
        "live_ondemand_hls",
        "live_cmaf",
        "live_dash",
        "dash",
        "ultra_hd",
        "quad_hd",
        "full_hd",
        "live_playback_hls",
        "live_playback_dash",
    )

    fun parseTopStreams(rawJson: String): List<StreamInfo> {
        val response = json.decodeFromString<VkTopStreamsResponse>(rawJson)
        return response.data.streamBlogs.mapNotNull(::mapVkEntryToStreamInfo)
    }

    fun parseCategoryStreams(rawJson: String, fallbackCategoryName: String = ""): List<StreamInfo> {
        val fromStreamBlogs = runCatching { parseTopStreams(rawJson) }.getOrDefault(emptyList())
        val baseList = if (fromStreamBlogs.isNotEmpty()) {
            fromStreamBlogs
        } else {
            val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
            val arr = extractVkStreamEntriesArray(root) ?: return emptyList()
            arr.mapNotNull { el ->
                runCatching {
                    json.decodeFromJsonElement(VkStreamBlogEntry.serializer(), el)
                }.getOrNull()?.let(::mapVkEntryToStreamInfo)
            }
        }
        if (fallbackCategoryName.isBlank()) return baseList
        return baseList.map { info ->
            if (info.categoryName.isBlank()) info.copy(categoryName = fallbackCategoryName) else info
        }
    }

    fun extractCategoryIdsFromRawStreams(rawJson: String): Map<String, String> {
        val entries = runCatching {
            json.decodeFromString<VkTopStreamsResponse>(rawJson).data.streamBlogs
        }.getOrDefault(emptyList())
        val map = LinkedHashMap<String, String>()
        entries.forEach { entry ->
            val cat = entry.stream?.category ?: return@forEach
            val id = cat.id.trim()
            val title = cat.title.trim()
            if (id.isNotEmpty() && title.isNotEmpty()) {
                map[StreamCategoryMatcher.canonicalKey(title)] = id
                map[title.lowercase(Locale.ROOT)] = id
            }
        }
        return map
    }

    fun parseCategoriesCatalog(rawJson: String): List<CategoryInfo> {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        val array = extractVkCategoriesArray(root) ?: return emptyList()
        return array.mapNotNull { el -> (el as? JsonObject)?.let(::mapVkCategoryObject) }
    }

    fun aggregateCategoriesFromTopStreams(rawJsons: List<String>): List<CategoryInfo> {
        val seenChannels = HashSet<String>()
        val accMap = LinkedHashMap<String, MutableVkCategoryAcc>()
        rawJsons.forEach { raw ->
            val entries = runCatching {
                json.decodeFromString<VkTopStreamsResponse>(raw).data.streamBlogs
            }.getOrDefault(emptyList())
            entries.forEach { entry ->
                accumulateVkStreamCategory(entry, seenChannels, accMap)
            }
        }
        return accMap.values
            .sortedByDescending { it.viewerCount }
            .map { acc ->
                CategoryInfo(
                    id = acc.id,
                    name = acc.name,
                    displayName = StreamCategoryMatcher.displayLabel(acc.name),
                    coverUrl = acc.coverUrl,
                    viewerCount = acc.viewerCount,
                    platforms = setOf(Platform.VK_VIDEO),
                )
            }
    }

    fun parseSearchChannels(rawJson: String): List<Channel> {
        val response = json.decodeFromString<VkSearchBlogsResponse>(rawJson)
        return response.data.searchBlogs.mapNotNull(::mapVkEntryToChannel)
    }

    fun parseBlogStreamInfo(blogUrl: String, rawJson: String): StreamInfo? {
        val response = json.decodeFromString<VkBlogStreamResponse>(rawJson)
        if (!response.error.isNullOrBlank() || !response.isOnline) {
            return null
        }

        val displayName = response.user?.bestName()?.ifBlank { blogUrl } ?: blogUrl
        val channel = Channel(
            id = blogUrl,
            platform = Platform.VK_VIDEO,
            slug = blogUrl,
            displayName = displayName,
            avatarUrl = response.user?.avatarUrl?.takeIf { it.isNotBlank() },
            previewImageUrl = response.previewUrl.takeIf { it.isNotBlank() },
            isLive = true,
        )

        return StreamInfo(
            channel = channel,
            title = response.title.ifBlank { displayName },
            categoryName = response.category?.title.orEmpty(),
            viewerCount = response.count?.viewers ?: 0,
            thumbnailUrl = response.previewUrl.takeIf { it.isNotBlank() },
            startedAtEpochMs = response.startTime.takeIf { it > 0L }?.times(1000L),
            language = "ru",
        )
    }

    fun parsePlaybackSources(blogUrl: String, rawJson: String): List<PlaybackSource> {
        val response = json.decodeFromString<VkBlogStreamResponse>(rawJson)
        if (!response.error.isNullOrBlank() || !response.isOnline) {
            return emptyList()
        }

        val headers = mapOf(
            "Referer" to "https://live.vkvideo.ru/$blogUrl",
            "Origin" to "https://live.vkvideo.ru",
        )

        val candidates = response.data
            .flatMap { it.playerUrls }
            .map { dto -> dto.copy(type = dto.type.trim().lowercase(Locale.ROOT)) }
            .filter { it.url.isNotBlank() && it.type in streamTypePriority }
            .distinctBy { it.url }

        return candidates
            .sortedBy { streamTypePriority.indexOf(it.type) }
            .map { dto ->
                val protocol = resolveVkStreamProtocol(dto.type, dto.url)
                val isLowLatency = dto.type == "live_ondemand_hls" || dto.type == "live_cmaf"
                PlaybackSource(
                    url = dto.url,
                    protocol = protocol,
                    qualityLabel = mapVkStreamQualityLabel(dto.type),
                    headers = headers,
                    isLowLatency = isLowLatency,
                )
            }
    }
}

private data class MutableVkCategoryAcc(
    val id: String,
    val name: String,
    var coverUrl: String?,
    var viewerCount: Int,
    var topStreamViewers: Int,
)

private val VK_DASH_TYPES = setOf("live_dash", "dash", "live_playback_dash")
private val VK_HLS_TYPES = setOf("live_hls", "hls", "live_ondemand_hls", "live_cmaf", "live_playback_hls")

private fun mapVkStreamQualityLabel(type: String): String = when (type) {
    "live_hls", "hls" -> "Auto (HLS)"
    "live_ondemand_hls", "live_cmaf" -> "Auto (Low Latency HLS)"
    "live_dash", "dash" -> "Auto (DASH)"
    "ultra_hd" -> "4K (Direct)"
    "quad_hd" -> "2K (Direct)"
    "full_hd" -> "1080p (Direct)"
    "live_playback_hls" -> "DVR (HLS)"
    "live_playback_dash" -> "DVR (DASH)"
    else -> type
}

private fun resolveVkStreamProtocol(type: String, url: String): StreamProtocol {
    val cleanPath = url.substringBefore('?').lowercase(Locale.ROOT)
    return when {
        type in VK_DASH_TYPES -> StreamProtocol.DASH
        type in VK_HLS_TYPES -> StreamProtocol.HLS
        cleanPath.endsWith(".m3u8") || url.contains(".m3u8", ignoreCase = true) -> StreamProtocol.HLS
        cleanPath.endsWith(".mpd") || cleanPath.endsWith(".manifest") ||
            url.contains(".mpd", ignoreCase = true) -> StreamProtocol.DASH
        else -> StreamProtocol.MP4
    }
}

private fun extractVkCategoriesArray(root: JsonElement): JsonArray? = when (root) {
    is JsonArray -> root
    is JsonObject -> extractVkCategoriesFromObject(root)
    else -> null
}

private fun extractVkCategoriesFromObject(root: JsonObject): JsonArray? {
    val dataEl = root["data"]
    return when (dataEl) {
        is JsonArray -> dataEl
        is JsonObject ->
            (dataEl["categories"] as? JsonArray)
                ?: (dataEl["searchCategories"] as? JsonArray)
                ?: (dataEl["items"] as? JsonArray)
                ?: (dataEl["publicVideoStreamCategories"] as? JsonArray)
        else -> (root["categories"] as? JsonArray) ?: (root["items"] as? JsonArray)
    }
}

private fun extractVkStreamEntriesArray(root: JsonElement): JsonArray? = when (root) {
    is JsonArray -> root
    is JsonObject -> {
        val dataObj = root["data"] as? JsonObject
        (dataObj?.get("streamBlogs") as? JsonArray)
            ?: (dataObj?.get("streams") as? JsonArray)
            ?: (dataObj?.get("items") as? JsonArray)
            ?: (root["streamBlogs"] as? JsonArray)
    }
    else -> null
}

private fun mapVkCategoryObject(obj: JsonObject): CategoryInfo? {
    val catObj = (obj["category"] as? JsonObject) ?: obj
    val title = (catObj.optStr("title") ?: catObj.optStr("name"))?.trim().orEmpty()
    if (title.isEmpty()) return null
    val canonical = StreamCategoryMatcher.canonicalKey(title)
    val id = catObj.optStr("id")?.trim()?.takeIf { it.isNotEmpty() } ?: canonical
    val cover = listOfNotNull(
        catObj.optStr("coverUrl"),
        catObj.optStr("iconUrl"),
        obj.optStr("coverUrl"),
    ).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }
    val viewers = extractVkCategoryViewers(obj, catObj)
    return CategoryInfo(
        id = id,
        name = title,
        displayName = StreamCategoryMatcher.displayLabel(title),
        coverUrl = cover,
        viewerCount = viewers,
        platforms = setOf(Platform.VK_VIDEO),
    )
}

private fun extractVkCategoryViewers(outer: JsonObject, catObj: JsonObject): Int = (
    outer.optInt("viewers")
        ?: (outer["count"] as? JsonObject)?.optInt("viewers")
        ?: (catObj["count"] as? JsonObject)?.optInt("viewers")
        ?: catObj.optInt("viewers")
        ?: 0
    ).coerceAtLeast(0)

private fun accumulateVkStreamCategory(
    entry: VkStreamBlogEntry,
    seenChannels: MutableSet<String>,
    accMap: MutableMap<String, MutableVkCategoryAcc>,
) {
    val slug = entry.blog.blogUrl.trim().lowercase(Locale.ROOT)
    val stream = entry.stream?.takeIf { it.isOnline } ?: return
    val rawTitle = stream.category?.title?.trim().orEmpty()
    if (slug.isEmpty() || rawTitle.isEmpty() || !seenChannels.add(slug)) return

    val key = StreamCategoryMatcher.canonicalKey(rawTitle)
    val viewers = (stream.count?.viewers ?: 0).coerceAtLeast(0)
    val categoryCover = stream.category?.coverUrl?.trim()?.takeIf { it.isNotEmpty() }
    val fallbackPreview = stream.previewUrl.trim().takeIf { it.isNotEmpty() }
        ?: entry.blog.coverUrl.trim().takeIf { it.isNotEmpty() }
    val existing = accMap[key]
    if (existing == null) {
        accMap[key] = MutableVkCategoryAcc(
            id = stream.category?.id?.trim()?.takeIf { it.isNotEmpty() } ?: key,
            name = rawTitle,
            coverUrl = categoryCover ?: fallbackPreview,
            viewerCount = viewers,
            topStreamViewers = viewers,
        )
        return
    }
    existing.viewerCount += viewers
    if (categoryCover != null) {
        existing.coverUrl = categoryCover
    } else if (existing.coverUrl == null || viewers > existing.topStreamViewers) {
        existing.coverUrl = existing.coverUrl ?: fallbackPreview
        existing.topStreamViewers = maxOf(existing.topStreamViewers, viewers)
    }
}

private fun mapVkEntryToChannel(entry: VkStreamBlogEntry): Channel? {
    val slug = entry.blog.blogUrl.trim()
    if (slug.isBlank()) return null

    val displayName = entry.blog.owner?.bestName()?.ifBlank { entry.blog.title }
        ?.ifBlank { slug } ?: slug

    val liveStream = entry.stream?.takeIf { it.isOnline }
    val previewUrl = entry.stream?.previewUrl?.takeIf { it.isNotBlank() }
        ?: entry.blog.coverUrl.takeIf { it.isNotBlank() }

    return Channel(
        id = slug,
        platform = Platform.VK_VIDEO,
        slug = slug,
        displayName = displayName,
        avatarUrl = entry.blog.owner?.avatarUrl?.takeIf { it.isNotBlank() },
        previewImageUrl = previewUrl,
        isLive = liveStream != null,
        liveTitle = liveStream?.title?.trim()?.takeIf { it.isNotEmpty() },
        liveCategoryName = liveStream?.category?.title?.trim()?.takeIf { it.isNotEmpty() },
        liveViewerCount = liveStream?.let { (it.count?.viewers ?: 0).coerceAtLeast(0) },
    )
}

private fun mapVkEntryToStreamInfo(entry: VkStreamBlogEntry): StreamInfo? {
    val channel = mapVkEntryToChannel(entry) ?: return null
    val stream = entry.stream ?: return null
    if (!stream.isOnline) return null

    val thumbnail = stream.previewUrl.takeIf { it.isNotBlank() }
        ?: entry.blog.coverUrl.takeIf { it.isNotBlank() }

    return StreamInfo(
        channel = channel.copy(isLive = true),
        title = stream.title.ifBlank { channel.displayName },
        categoryName = stream.category?.title.orEmpty(),
        viewerCount = stream.count?.viewers ?: 0,
        thumbnailUrl = thumbnail,
        startedAtEpochMs = stream.startTime.takeIf { it > 0L }?.times(1000L),
        language = "ru",
    )
}

private fun VkOwnerDto.bestName(): String =
    displayName.ifBlank { nick }.ifBlank { name }.trim()

private fun JsonObject.optStr(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.optInt(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
