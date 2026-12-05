package tv.streamhub.provider.vkvideo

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

    fun parseChannelVods(channel: Channel, rawJson: String, limit: Int): List<VodInfo> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val dataObj = root.obj("data") ?: root
        val list = dataObj.arr("records") ?: dataObj.arr("items") ?: dataObj.arr("videos") ?: return emptyList()
        return list.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id") ?: return@mapNotNull null
            val playbackUrl = extractPreferredVkMediaUrl(obj) ?: return@mapNotNull null
            VodInfo(
                id = id,
                platform = Platform.VK_VIDEO,
                channel = channel,
                title = obj.str("title").orEmpty().ifBlank { "Запись VK Видео Live" },
                categoryName = obj.obj("category")?.str("title").orEmpty(),
                thumbnailUrl = obj.str("previewUrl") ?: obj.str("thumbnailUrl"),
                durationSec = obj.long("duration") ?: 0L,
                viewCount = obj.int("views") ?: obj.int("count") ?: 0,
                createdAtLabel = obj.str("createdAt").orEmpty().take(10),
                playbackUrlHint = playbackUrl,
            )
        }.take(limit)
    }

    fun parseChannelClips(channel: Channel, rawJson: String, limit: Int): List<ClipInfo> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val dataObj = root.obj("data") ?: root
        val list = dataObj.arr("clips") ?: dataObj.arr("items") ?: return emptyList()
        return list.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id") ?: return@mapNotNull null
            val playbackUrl = extractPreferredVkMediaUrl(obj) ?: return@mapNotNull null
            ClipInfo(
                id = id,
                platform = Platform.VK_VIDEO,
                channel = channel,
                title = obj.str("title").orEmpty().ifBlank { "Клип VK Видео Live" },
                creatorName = obj.obj("author")?.str("displayName").orEmpty(),
                thumbnailUrl = obj.str("previewUrl") ?: obj.str("thumbnailUrl"),
                durationSec = obj.int("duration") ?: 0,
                viewCount = obj.int("views") ?: 0,
                createdAtLabel = obj.str("createdAt").orEmpty().take(10),
                playbackUrl = playbackUrl,
            )
        }.take(limit)
    }

    fun buildVodPlaybackSources(vod: VodInfo): List<PlaybackSource> {
        val url = vod.playbackUrlHint?.takeIf { it.startsWith("https://") } ?: return emptyList()
        val protocol = when {
            url.contains(".m3u8", ignoreCase = true) -> StreamProtocol.HLS
            url.contains(".mpd", ignoreCase = true) -> StreamProtocol.DASH
            else -> StreamProtocol.MP4
        }
        return listOf(
            PlaybackSource(
                url = url,
                protocol = protocol,
                qualityLabel = "VK Видео Live VOD",
                headers = mapOf("Referer" to "https://live.vkvideo.ru/", "Origin" to "https://live.vkvideo.ru"),
                isLowLatency = false,
            ),
        )
    }
}

private fun extractPreferredVkMediaUrl(obj: JsonObject): String? {
    val dataArr = obj.arr("data")
    val playerUrls = dataArr?.firstNotNullOfOrNull { item ->
        (item as? JsonObject)?.arr("playerUrls")
    } ?: obj.arr("playerUrls")
    if (playerUrls != null) {
        val urls = playerUrls.mapNotNull { entry ->
            val e = entry as? JsonObject ?: return@mapNotNull null
            val type = e.str("type").orEmpty()
            val url = e.str("url")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            type to url
        }
        val hls = urls.firstOrNull { (t, u) -> t.contains("hls", ignoreCase = true) || u.contains(".m3u8") }
        if (hls != null) return hls.second
        val mp4 = urls.firstOrNull { (t, u) -> t.contains("high", ignoreCase = true) || u.contains(".mp4") }
        if (mp4 != null) return mp4.second
        urls.firstOrNull()?.let { return it.second }
    }
    return obj.str("url")?.takeIf { it.startsWith("https://") }
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
