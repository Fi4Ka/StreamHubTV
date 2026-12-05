package tv.streamhub.provider.kick

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.network.NetworkClientFactory

internal object KickVodAndClipExtractor {
    private val json: Json = NetworkClientFactory.defaultJson

    fun parseChannelVods(channel: Channel, rawJson: String, limit: Int): List<VodInfo> {
        val array = runCatching { json.parseToJsonElement(rawJson).jsonArray }.getOrNull() ?: return emptyList()
        return array.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val source = obj.str("source")?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            val id = obj.str("id") ?: obj.obj("video")?.str("uuid") ?: return@mapNotNull null
            val durationMs = obj.long("duration") ?: 0L
            val durationSec = if (durationMs > 86_400L) durationMs / 1_000L else durationMs
            val category = obj.arr("categories")?.firstOrNull()?.let { (it as? JsonObject)?.str("name") }.orEmpty()
            VodInfo(
                id = id,
                platform = Platform.KICK,
                channel = channel,
                title = obj.str("session_title").orEmpty().ifBlank { "Запись Kick" },
                categoryName = category,
                thumbnailUrl = obj.obj("thumbnail")?.str("src") ?: obj.str("thumbnail"),
                durationSec = durationSec.coerceAtLeast(0L),
                viewCount = obj.int("views") ?: 0,
                createdAtLabel = obj.str("created_at").orEmpty().take(10),
                playbackUrlHint = source,
            )
        }.take(limit)
    }

    fun parseChannelClips(channel: Channel, rawJson: String, limit: Int): List<ClipInfo> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val clips = root.arr("clips") ?: return emptyList()
        return clips.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id") ?: return@mapNotNull null
            val clipUrl = (obj.str("clip_url") ?: obj.str("video_url"))
                ?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            ClipInfo(
                id = id,
                platform = Platform.KICK,
                channel = channel,
                title = obj.str("title").orEmpty().ifBlank { "Клип Kick" },
                creatorName = obj.obj("creator")?.str("username").orEmpty(),
                thumbnailUrl = obj.str("thumbnail_url"),
                durationSec = obj.int("duration") ?: 0,
                viewCount = obj.int("views") ?: obj.int("view_count") ?: 0,
                createdAtLabel = obj.str("created_at").orEmpty().take(10),
                playbackUrl = clipUrl,
            )
        }.take(limit)
    }

    fun buildVodPlaybackSources(vod: VodInfo): List<PlaybackSource> {
        val url = vod.playbackUrlHint?.takeIf { it.startsWith("https://") } ?: return emptyList()
        val protocol = if (url.contains(".mp4", ignoreCase = true)) StreamProtocol.MP4 else StreamProtocol.HLS
        return listOf(
            PlaybackSource(
                url = url,
                protocol = protocol,
                qualityLabel = "Kick VOD",
                headers = mapOf("Referer" to "https://kick.com/", "Origin" to "https://kick.com"),
                isLowLatency = false,
            ),
        )
    }
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
