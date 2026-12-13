package tv.streamhub.core.domain.provider

import kotlinx.coroutines.flow.Flow
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.CategoryPage
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamPage
import tv.streamhub.core.domain.model.VodChatChunk
import tv.streamhub.core.domain.model.VodInfo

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

    suspend fun getChannelVods(
        channel: Channel,
        limit: Int = 16,
    ): Result<List<VodInfo>> = Result.success(emptyList())

    suspend fun resolveVodSources(vod: VodInfo): Result<List<PlaybackSource>> = Result.failure(
        UnsupportedOperationException("Воспроизведение VOD не поддерживается для ${platform.displayName}"),
    )

    suspend fun fetchVodChatChunk(
        vod: VodInfo,
        offsetSeconds: Long,
        cursor: String? = null,
    ): Result<VodChatChunk> = Result.success(VodChatChunk(emptyList()))

    suspend fun getChannelClips(
        channel: Channel,
        limit: Int = 16,
    ): Result<List<ClipInfo>> = Result.success(emptyList())
}

/**
 * Optional provider capability for native server-side filtering by broadcast language (ISO code,
 * e.g. `"ru"` / `"en"`) and/or game category name (returns a full row of streams instead of
 * slicing only the global top-N list).
 */
interface CatalogFilterCapableProvider {
    suspend fun getFilteredStreams(
        limit: Int = 24,
        language: String? = null,
        category: String? = null,
    ): Result<List<StreamInfo>>
}

/**
 * Optional provider capability for remote-friendly category catalog browsing and cursor-based
 * stream pagination without requiring text search.
 */
interface CatalogBrowseCapableProvider {
    suspend fun getTopCategories(
        limit: Int = 25,
        cursor: String? = null,
    ): Result<CategoryPage>

    suspend fun getStreamsPage(
        limit: Int = 30,
        language: String? = null,
        category: String? = null,
        cursor: String? = null,
    ): Result<StreamPage>
}
