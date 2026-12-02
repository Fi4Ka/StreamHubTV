package tv.streamhub.provider.vkvideo

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.provider.StreamPlatformProvider

/**
 * VK Видео Live platform provider scaffold.
 * Catalog, HLS/DASH extraction, and Centrifugo chat are implemented in Phases 1 and 2.
 */
class VkVideoLiveProvider : StreamPlatformProvider {
    override val platform: Platform = Platform.VK_VIDEO

    override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> =
        Result.success(emptyList())

    override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> =
        Result.success(emptyList())

    override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> =
        Result.success(emptyList())

    override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> =
        Result.failure(UnsupportedOperationException("VK Видео Live HLS resolver is scheduled for Phase 1"))

    override fun observeChat(channel: Channel): Flow<ChatMessage> = emptyFlow()
}
