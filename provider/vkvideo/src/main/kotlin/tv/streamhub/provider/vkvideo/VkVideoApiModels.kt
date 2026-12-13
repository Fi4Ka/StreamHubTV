package tv.streamhub.provider.vkvideo

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class VkTopStreamsResponse(
    val data: VkTopStreamsData = VkTopStreamsData(),
)

@Serializable
internal data class VkTopStreamsData(
    val streamBlogs: List<VkStreamBlogEntry> = emptyList(),
)

@Serializable
internal data class VkSearchBlogsResponse(
    val data: VkSearchBlogsData = VkSearchBlogsData(),
)

@Serializable
internal data class VkSearchBlogsData(
    val searchBlogs: List<VkStreamBlogEntry> = emptyList(),
)

@Serializable
internal data class VkStreamBlogEntry(
    val blog: VkBlogDto = VkBlogDto(),
    val stream: VkStreamDto? = null,
)

@Serializable
internal data class VkBlogDto(
    val blogUrl: String = "",
    val title: String = "",
    val coverUrl: String = "",
    val owner: VkOwnerDto? = null,
)

@Serializable
internal data class VkOwnerDto(
    val id: Long = 0L,
    val displayName: String = "",
    val nick: String = "",
    val name: String = "",
    val avatarUrl: String = "",
)

@Serializable
internal data class VkCategoryDto(
    val id: String = "",
    val title: String = "",
    val coverUrl: String = "",
)

@Serializable
internal data class VkCountDto(
    val viewers: Int = 0,
)

@Serializable
internal data class VkStreamDto(
    val id: String = "",
    val title: String = "",
    val isOnline: Boolean = false,
    val previewUrl: String = "",
    val startTime: Long = 0L,
    val category: VkCategoryDto? = null,
    val count: VkCountDto? = null,
    val data: List<VkPlayerDataDto> = emptyList(),
)

@Serializable
internal data class VkBlogStreamResponse(
    val id: String = "",
    val title: String = "",
    val isOnline: Boolean = false,
    val previewUrl: String = "",
    val startTime: Long = 0L,
    val category: VkCategoryDto? = null,
    val count: VkCountDto? = null,
    val user: VkOwnerDto? = null,
    val data: List<VkPlayerDataDto> = emptyList(),
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)

@Serializable
internal data class VkPlayerDataDto(
    val vid: String = "",
    val playerUrls: List<VkPlayerUrlDto> = emptyList(),
)

@Serializable
internal data class VkPlayerUrlDto(
    val type: String = "",
    val url: String = "",
)

@Serializable
internal data class VkOutgoingChatBlockDto(
    val type: String,
    val content: String,
)

@Serializable
internal data class VkChatSendErrorDto(
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
)
