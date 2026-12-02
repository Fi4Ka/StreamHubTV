package tv.streamhub.provider.kick

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.provider.StreamPlatformProvider

/**
 * Kick platform provider scaffold.
 * Public/official API catalog and Pusher WebSocket chat are implemented in Phase 4.
 */
class KickProvider : StreamPlatformProvider {
    override val platform: Platform = Platform.KICK

    override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> =
        Result.success(emptyList())

    override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> =
        Result.success(emptyList())

    override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> =
        Result.success(emptyList())

    override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> =
        Result.failure(UnsupportedOperationException("Kick stream resolver is scheduled for Phase 4"))

    override fun observeChat(channel: Channel): Flow<ChatMessage> = emptyFlow()
}
