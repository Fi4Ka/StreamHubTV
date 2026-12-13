package tv.streamhub.provider.twitch

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
internal data class TwitchGqlRequest(
    val query: String,
    val variables: Map<String, JsonElement> = emptyMap(),
)

@Serializable
internal data class TwitchGqlErrorDto(
    val message: String = "",
)

@Serializable
internal data class TwitchPageInfoDto(
    val hasNextPage: Boolean = false,
)

@Serializable
internal data class TwitchTopStreamsResponse(
    val data: TwitchTopStreamsData? = null,
    val errors: List<TwitchGqlErrorDto> = emptyList(),
)

@Serializable
internal data class TwitchTopStreamsData(
    val streams: TwitchStreamConnectionDto? = null,
    val game: TwitchGameWithStreamsDto? = null,
)

@Serializable
internal data class TwitchGameWithStreamsDto(
    val name: String = "",
    val streams: TwitchStreamConnectionDto? = null,
)

@Serializable
internal data class TwitchStreamConnectionDto(
    val edges: List<TwitchStreamEdgeDto> = emptyList(),
    val pageInfo: TwitchPageInfoDto? = null,
)

@Serializable
internal data class TwitchStreamEdgeDto(
    val cursor: String? = null,
    val node: TwitchStreamNodeDto? = null,
)

@Serializable
internal data class TwitchStreamNodeDto(
    val id: String = "",
    val title: String = "",
    val viewersCount: Int = 0,
    val broadcasterLanguage: String = "",
    val previewImageURL: String = "",
    val createdAt: String? = null,
    val game: TwitchGameDto? = null,
    val broadcaster: TwitchUserDto? = null,
)

@Serializable
internal data class TwitchGameDto(
    val name: String = "",
)

@Serializable
internal data class TwitchTopCategoriesResponse(
    val data: TwitchTopCategoriesData? = null,
    val errors: List<TwitchGqlErrorDto> = emptyList(),
)

@Serializable
internal data class TwitchTopCategoriesData(
    val games: TwitchGameConnectionDto? = null,
)

@Serializable
internal data class TwitchGameConnectionDto(
    val edges: List<TwitchGameEdgeDto> = emptyList(),
    val pageInfo: TwitchPageInfoDto? = null,
)

@Serializable
internal data class TwitchGameEdgeDto(
    val cursor: String? = null,
    val node: TwitchGameCatalogNodeDto? = null,
)

@Serializable
internal data class TwitchGameCatalogNodeDto(
    val id: String = "",
    val name: String = "",
    val displayName: String = "",
    val viewersCount: Int = 0,
    val boxArtURL: String = "",
)

@Serializable
internal data class TwitchBroadcastSettingsDto(
    val language: String = "",
)

@Serializable
internal data class TwitchUserDto(
    val id: String = "",
    val login: String = "",
    val displayName: String = "",
    val profileImageURL: String = "",
    val broadcastSettings: TwitchBroadcastSettingsDto? = null,
    val stream: TwitchUserStreamDto? = null,
)

@Serializable
internal data class TwitchUserStreamDto(
    val id: String = "",
    val title: String = "",
    val viewersCount: Int = 0,
    val previewImageURL: String = "",
    val createdAt: String? = null,
    val game: TwitchGameDto? = null,
)

@Serializable
internal data class TwitchSearchResponse(
    val data: TwitchSearchData? = null,
    val errors: List<TwitchGqlErrorDto> = emptyList(),
)

@Serializable
internal data class TwitchSearchData(
    val searchFor: TwitchSearchForDto? = null,
)

@Serializable
internal data class TwitchSearchForDto(
    val channels: TwitchSearchChannelListDto? = null,
)

@Serializable
internal data class TwitchSearchChannelListDto(
    val items: List<TwitchUserDto> = emptyList(),
)

@Serializable
internal data class TwitchUserResponse(
    val data: TwitchUserLookupData? = null,
    val errors: List<TwitchGqlErrorDto> = emptyList(),
)

@Serializable
internal data class TwitchUserLookupData(
    val user: TwitchUserDto? = null,
)

@Serializable
internal data class TwitchPlaybackTokenResponse(
    val data: TwitchPlaybackTokenData? = null,
    val errors: List<TwitchGqlErrorDto> = emptyList(),
)

@Serializable
internal data class TwitchPlaybackTokenData(
    val streamPlaybackAccessToken: TwitchPlaybackAccessTokenDto? = null,
)

@Serializable
internal data class TwitchPlaybackAccessTokenDto(
    val value: String = "",
    val signature: String = "",
)

internal data class TwitchPlaybackTokenMeta(
    val hideAds: Boolean = false,
    val subscriber: Boolean = false,
)
