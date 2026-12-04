package tv.streamhub.core.domain.provider

import kotlinx.coroutines.flow.Flow
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamInfo

/**
 * Isolated platform extractor contract inspired by NewPipeExtractor.
 * Every streaming platform (:provider:vkvideo, :provider:twitch, :provider:kick)
 * implements this interface without leaking platform-specific types into UI or player modules.
 */
interface StreamPlatformProvider {
    val platform: Platform

    suspend fun getTopStreams(limit: Int = 24): Result<List<StreamInfo>>

    suspend fun searchChannels(query: String, limit: Int = 20): Result<List<Channel>>

    suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>>

    suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>>

    fun observeChat(channel: Channel): Flow<ChatMessage>

    suspend fun sendChatMessage(
        channel: Channel,
        text: String,
        authToken: PlatformAuthToken,
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("Отправка сообщений не поддерживается для ${platform.displayName}"),
    )
}
