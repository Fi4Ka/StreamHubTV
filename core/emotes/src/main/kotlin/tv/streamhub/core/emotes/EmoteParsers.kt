package tv.streamhub.core.emotes

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.network.NetworkClientFactory

@Serializable
internal data class SevenTvEmoteSetDto(
    val id: String = "",
    val emotes: List<SevenTvActiveEmoteDto> = emptyList(),
)

@Serializable
internal data class SevenTvUserResponseDto(
    @SerialName("emote_set") val emoteSet: SevenTvEmoteSetDto? = null,
    val emotes: List<SevenTvActiveEmoteDto> = emptyList(),
)

@Serializable
internal data class SevenTvActiveEmoteDto(
    val id: String = "",
    val name: String = "",
    val flags: Int = 0,
    val data: SevenTvEmoteDataDto? = null,
)

@Serializable
internal data class SevenTvEmoteDataDto(
    val id: String = "",
    val name: String = "",
    val flags: Int = 0,
    val animated: Boolean = false,
    val host: SevenTvHostDto? = null,
)

@Serializable
internal data class SevenTvHostDto(
    val url: String = "",
    val files: List<SevenTvFileDto> = emptyList(),
)

@Serializable
internal data class SevenTvFileDto(
    val name: String = "",
    val format: String = "",
)

@Serializable
internal data class BttvEmoteDto(
    val id: String = "",
    val code: String = "",
    val imageType: String = "webp",
    val animated: Boolean = false,
    val modifier: Boolean = false,
)

@Serializable
internal data class BttvChannelResponseDto(
    val channelEmotes: List<BttvEmoteDto> = emptyList(),
    val sharedEmotes: List<BttvEmoteDto> = emptyList(),
)

@Serializable
internal data class FfzGlobalResponseDto(
    @SerialName("default_sets") val defaultSets: List<Int> = emptyList(),
    val sets: Map<String, FfzEmoteSetDto> = emptyMap(),
)

@Serializable
internal data class FfzRoomResponseDto(
    val room: FfzRoomDto? = null,
    val sets: Map<String, FfzEmoteSetDto> = emptyMap(),
)

@Serializable
internal data class FfzRoomDto(
    @SerialName("set") val setId: Int = 0,
)

@Serializable
internal data class FfzEmoteSetDto(
    val emoticons: List<FfzEmoticonDto> = emptyList(),
)

@Serializable
internal data class FfzEmoticonDto(
    val id: Long = 0L,
    val name: String = "",
    val modifier: Boolean = false,
    val urls: Map<String, String> = emptyMap(),
    val animated: Map<String, String> = emptyMap(),
)

object EmoteParsers {
    private val json: Json = NetworkClientFactory.defaultJson

    fun parseSevenTvGlobalSet(rawJson: String): List<Emote> {
        val dto = json.decodeFromString<SevenTvEmoteSetDto>(rawJson)
        return dto.emotes.mapNotNull(::mapSevenTvEmote)
    }

    fun parseSevenTvChannelEmotes(rawJson: String): List<Emote> {
        val dto = json.decodeFromString<SevenTvUserResponseDto>(rawJson)
        val items = dto.emoteSet?.emotes?.ifEmpty { dto.emotes } ?: dto.emotes
        return items.mapNotNull(::mapSevenTvEmote)
    }

    fun parseBttvGlobalEmotes(rawJson: String): List<Emote> {
        val items = json.decodeFromString<List<BttvEmoteDto>>(rawJson)
        return items.mapNotNull(::mapBttvEmote)
    }

    fun parseBttvChannelEmotes(rawJson: String): List<Emote> {
        val dto = json.decodeFromString<BttvChannelResponseDto>(rawJson)
        return (dto.sharedEmotes + dto.channelEmotes).mapNotNull(::mapBttvEmote)
    }

    fun parseFfzGlobalEmotes(rawJson: String): List<Emote> {
        val dto = json.decodeFromString<FfzGlobalResponseDto>(rawJson)
        val setsToRead = if (dto.defaultSets.isNotEmpty()) {
            dto.defaultSets.mapNotNull { setId -> dto.sets[setId.toString()] }
        } else {
            dto.sets.values.toList()
        }
        return setsToRead.flatMap { it.emoticons }.mapNotNull(::mapFfzEmote)
    }

    fun parseFfzRoomEmotes(rawJson: String): List<Emote> {
        val dto = json.decodeFromString<FfzRoomResponseDto>(rawJson)
        val roomSetKey = dto.room?.setId?.takeIf { it != 0 }?.toString()
        val setsToRead = if (roomSetKey != null && dto.sets.containsKey(roomSetKey)) {
            listOfNotNull(dto.sets[roomSetKey])
        } else {
            dto.sets.values.toList()
        }
        return setsToRead.flatMap { it.emoticons }.mapNotNull(::mapFfzEmote)
    }
}

private const val SEVENTV_ACTIVE_ZERO_WIDTH_FLAG = 1
private const val SEVENTV_DATA_ZERO_WIDTH_FLAG = 256

private fun mapSevenTvEmote(dto: SevenTvActiveEmoteDto): Emote? {
    val code = dto.name.ifBlank { dto.data?.name.orEmpty() }.trim()
    val id = dto.id.ifBlank { dto.data?.id.orEmpty() }.trim()
    if (code.isEmpty() || id.isEmpty()) return null

    val host = dto.data?.host
    val baseHostUrl = normalizeHttpsUrl(host?.url.orEmpty()).trimEnd('/')
        .ifBlank { "https://cdn.7tv.app/emote/$id" }
    val fileName = selectSevenTvFileName(host?.files.orEmpty())
    val isZeroWidth = (dto.flags and SEVENTV_ACTIVE_ZERO_WIDTH_FLAG) != 0 ||
        ((dto.data?.flags ?: 0) and SEVENTV_DATA_ZERO_WIDTH_FLAG) != 0

    return Emote(
        id = id,
        code = code,
        provider = EmoteProvider.SEVENTV,
        imageUrl = "$baseHostUrl/$fileName",
        isAnimated = dto.data?.animated == true,
        isZeroWidth = isZeroWidth,
    )
}

private fun selectSevenTvFileName(files: List<SevenTvFileDto>): String {
    if (files.isEmpty()) return "2x.webp"
    val names = files.map { it.name }.filter { it.isNotBlank() }
    return when {
        "2x.webp" in names -> "2x.webp"
        "1x.webp" in names -> "1x.webp"
        else -> files.firstOrNull {
            it.format.equals("WEBP", ignoreCase = true) ||
                it.format.equals("PNG", ignoreCase = true)
        }?.name?.takeIf { it.isNotBlank() } ?: names.firstOrNull() ?: "2x.webp"
    }
}

private fun mapBttvEmote(dto: BttvEmoteDto): Emote? {
    val id = dto.id.trim()
    val code = dto.code.trim()
    if (id.isEmpty() || code.isEmpty()) return null
    return Emote(
        id = id,
        code = code,
        provider = EmoteProvider.BTTV,
        imageUrl = "https://cdn.betterttv.net/emote/$id/2x.webp",
        isAnimated = dto.animated || dto.imageType.equals("gif", ignoreCase = true),
        isZeroWidth = dto.modifier,
    )
}

private fun mapFfzEmote(dto: FfzEmoticonDto): Emote? {
    val code = dto.name.trim()
    if (dto.id <= 0L || code.isEmpty()) return null

    val animatedRaw = dto.animated["2"] ?: dto.animated["1"] ?: dto.animated["4"]
    val staticRaw = dto.urls["2"] ?: dto.urls["1"] ?: dto.urls["4"]
    val chosenRaw = animatedRaw?.takeIf { it.isNotBlank() } ?: staticRaw?.takeIf { it.isNotBlank() }
        ?: return null

    return Emote(
        id = dto.id.toString(),
        code = code,
        provider = EmoteProvider.FFZ,
        imageUrl = normalizeHttpsUrl(chosenRaw),
        isAnimated = !animatedRaw.isNullOrBlank(),
        isZeroWidth = dto.modifier,
    )
}

private fun normalizeHttpsUrl(raw: String): String {
    val trimmed = raw.trim()
    return when {
        trimmed.startsWith("//") -> "https:$trimmed"
        else -> trimmed
    }
}
