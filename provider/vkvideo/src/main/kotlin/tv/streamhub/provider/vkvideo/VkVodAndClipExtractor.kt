package tv.streamhub.provider.vkvideo

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.network.NetworkClientFactory

internal object VkVodAndClipExtractor {
    private val json: Json = NetworkClientFactory.defaultJson
    private val dateFormatter = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }

    fun parseChannelVods(channel: Channel, rawJson: String, limit: Int): List<VodInfo> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val dataObj = root.obj("data") ?: root
        val list = dataObj.arr("records") ?: dataObj.arr("items") ?: dataObj.arr("videos") ?: return emptyList()
        return list.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            VodInfo(
                id = id,
                platform = Platform.VK_VIDEO,
                channel = channel,
                title = obj.str("title").orEmpty().ifBlank { "Запись VK Видео Live" },
                categoryName = obj.obj("category")?.str("title").orEmpty(),
                thumbnailUrl = obj.str("previewUrl") ?: obj.str("thumbnailUrl"),
                durationSec = obj.long("duration") ?: 0L,
                viewCount = obj.int("views") ?: obj.obj("count")?.int("views") ?: obj.int("count") ?: 0,
                createdAtLabel = formatVkCreatedAt(obj),
                playbackUrlHint = extractPreferredVkMediaUrl(obj),
            )
        }.take(limit)
    }

    fun parseVodDetailPlaybackUrl(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val dataObj = root.obj("data") ?: root
        val record = dataObj.obj("record") ?: dataObj
        return extractPreferredVkMediaUrl(record)
    }

    fun parseChannelClips(channel: Channel, rawJson: String, limit: Int): List<ClipInfo> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val dataObj = root.obj("data") ?: root
        val list = dataObj.arr("clips") ?: dataObj.arr("items") ?: return emptyList()
        return list.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val playbackUrl = extractPreferredVkMediaUrl(obj) ?: return@mapNotNull null
            ClipInfo(
                id = id,
                platform = Platform.VK_VIDEO,
                channel = channel,
                title = obj.str("title").orEmpty().ifBlank { "Клип VK Видео Live" },
                creatorName = obj.obj("author")?.str("displayName").orEmpty(),
                thumbnailUrl = obj.str("previewUrl") ?: obj.str("thumbnailUrl"),
                durationSec = obj.int("duration") ?: 0,
                viewCount = obj.int("views") ?: obj.obj("count")?.int("views") ?: 0,
                createdAtLabel = formatVkCreatedAt(obj),
                playbackUrl = playbackUrl,
            )
        }.take(limit)
    }

    fun buildVodPlaybackSources(url: String?): List<PlaybackSource> {
        val cleanUrl = url?.takeIf { it.startsWith("https://") } ?: return emptyList()
        val protocol = when {
            cleanUrl.contains(".m3u8", ignoreCase = true) -> StreamProtocol.HLS
            cleanUrl.contains(".mpd", ignoreCase = true) -> StreamProtocol.DASH
            else -> StreamProtocol.MP4
        }
        return listOf(
            PlaybackSource(
                url = cleanUrl,
                protocol = protocol,
                qualityLabel = "VK Видео Live VOD",
                headers = mapOf("Referer" to "https://live.vkvideo.ru/", "Origin" to "https://live.vkvideo.ru"),
                isLowLatency = false,
            ),
        )
    }

    fun buildVodPlaybackSources(vod: VodInfo): List<PlaybackSource> =
        buildVodPlaybackSources(vod.playbackUrlHint)

    private fun formatVkCreatedAt(obj: JsonObject): String {
        val epoch = obj.long("createdAt")
        if (epoch != null && epoch > 0L) {
            val epochMs = if (epoch < 10_000_000_000L) epoch * 1_000L else epoch
            return dateFormatter.get()?.format(Date(epochMs)).orEmpty()
        }
        return obj.str("createdAt").orEmpty().take(10)
    }
}

private val DIRECT_VOD_TIER_PRIORITY = listOf(
    "ultra_hd",
    "quad_hd",
    "full_hd",
    "high",
)

private fun extractPreferredVkMediaUrl(obj: JsonObject): String? {
    val playerUrls = extractVkPlayerUrlsArray(obj)
    val chosenFromArray = playerUrls?.let(::pickPreferredVkUrl)
    return chosenFromArray ?: obj.str("url")?.takeIf { it.startsWith("https://") }
}

private fun extractVkPlayerUrlsArray(obj: JsonObject): JsonArray? =
    obj.arr("data")?.firstNotNullOfOrNull { item ->
        val itemObj = item as? JsonObject
        itemObj?.arr("sharedPlayerUrls") ?: itemObj?.arr("playerUrls")
    } ?: obj.arr("sharedPlayerUrls") ?: obj.arr("playerUrls")

private fun pickPreferredVkUrl(playerUrls: JsonArray): String? {
    val urls = playerUrls.mapNotNull { entry ->
        val e = entry as? JsonObject
        val url = e?.str("url")?.takeIf { it.startsWith("https://") }
        if (e != null && url != null) e.str("type").orEmpty() to url else null
    }
    val adaptive = urls.firstOrNull { (t, u) ->
        t.contains("hls", ignoreCase = true) || u.contains(".m3u8", ignoreCase = true)
    } ?: urls.firstOrNull { (t, u) ->
        t.contains("dash", ignoreCase = true) || u.contains(".mpd", ignoreCase = true)
    }
    val tiered = DIRECT_VOD_TIER_PRIORITY.firstNotNullOfOrNull { tier ->
        urls.firstOrNull { (t, _) -> t.contains(tier, ignoreCase = true) }
    }
    val fallbackMp4 = urls.firstOrNull { (_, u) -> u.contains(".mp4", ignoreCase = true) }
    return (adaptive ?: tiered ?: fallbackMp4 ?: urls.firstOrNull())?.second
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
