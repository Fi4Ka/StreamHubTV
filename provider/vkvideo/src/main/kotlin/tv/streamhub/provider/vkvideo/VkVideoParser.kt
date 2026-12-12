package tv.streamhub.provider.vkvideo

import kotlinx.serialization.json.Json
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.network.NetworkClientFactory

internal object VkVideoParser {
    private val json: Json = NetworkClientFactory.defaultJson

    private val streamTypePriority = listOf(
        "live_hls",
        "live_ondemand_hls",
        "live_cmaf",
        "live_dash",
        "live_playback_hls",
        "live_playback_dash",
    )

    fun parseTopStreams(rawJson: String): List<StreamInfo> {
        val response = json.decodeFromString<VkTopStreamsResponse>(rawJson)
        return response.data.streamBlogs.mapNotNull { entry ->
            mapEntryToStreamInfo(entry)
        }
    }

    fun parseSearchChannels(rawJson: String): List<Channel> {
        val response = json.decodeFromString<VkSearchBlogsResponse>(rawJson)
        return response.data.searchBlogs.mapNotNull { entry ->
            mapEntryToChannel(entry)
        }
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
            .filter { it.url.isNotBlank() && it.type in streamTypePriority }
            .distinctBy { it.url }

        return candidates
            .sortedBy { streamTypePriority.indexOf(it.type) }
            .map { dto ->
                val isDash = dto.type.contains("dash", ignoreCase = true)
                val isLowLatency = dto.type == "live_ondemand_hls" || dto.type == "live_cmaf"
                val label = when (dto.type) {
                    "live_hls" -> "Auto (HLS)"
                    "live_ondemand_hls", "live_cmaf" -> "Auto (Low Latency HLS)"
                    "live_dash" -> "Auto (DASH)"
                    "live_playback_hls" -> "DVR (HLS)"
                    "live_playback_dash" -> "DVR (DASH)"
                    else -> dto.type
                }
                PlaybackSource(
                    url = dto.url,
                    protocol = if (isDash) StreamProtocol.DASH else StreamProtocol.HLS,
                    qualityLabel = label,
                    headers = headers,
                    isLowLatency = isLowLatency,
                )
            }
    }

    private fun mapEntryToChannel(entry: VkStreamBlogEntry): Channel? {
        val slug = entry.blog.blogUrl.trim()
        if (slug.isBlank()) return null

        val displayName = entry.blog.owner?.bestName()?.ifBlank { entry.blog.title }
            ?.ifBlank { slug } ?: slug

        val previewUrl = entry.stream?.previewUrl?.takeIf { it.isNotBlank() }
            ?: entry.blog.coverUrl.takeIf { it.isNotBlank() }

        return Channel(
            id = slug,
            platform = Platform.VK_VIDEO,
            slug = slug,
            displayName = displayName,
            avatarUrl = entry.blog.owner?.avatarUrl?.takeIf { it.isNotBlank() },
            previewImageUrl = previewUrl,
            isLive = entry.stream?.isOnline == true,
        )
    }

    private fun mapEntryToStreamInfo(entry: VkStreamBlogEntry): StreamInfo? {
        val channel = mapEntryToChannel(entry) ?: return null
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
}
