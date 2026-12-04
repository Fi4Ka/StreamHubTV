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
    val width: Int = 0,
    val height: Int = 0,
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
    val width: Int = 0,
    val height: Int = 0,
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
private const val MIN_EMOTE_ASPECT_RATIO = 0.5f
private const val MAX_EMOTE_ASPECT_RATIO = 3.5f

private fun mapSevenTvEmote(dto: SevenTvActiveEmoteDto): Emote? {
    val code = dto.name.ifBlank { dto.data?.name.orEmpty() }.trim()
    val id = dto.id.ifBlank { dto.data?.id.orEmpty() }.trim()
    if (code.isEmpty() || id.isEmpty()) return null

    val host = dto.data?.host
    val files = host?.files.orEmpty()
    val baseHostUrl = normalizeHttpsUrl(host?.url.orEmpty()).trimEnd('/')
        .ifBlank { "https://cdn.7tv.app/emote/$id" }
    val selectedFile = selectSevenTvFile(files)
    val fileName = selectedFile?.name?.takeIf { it.isNotBlank() } ?: "2x.webp"
    val staticFile = selectSevenTvStaticFile(files)
    val staticUrl = staticFile?.name?.takeIf { it.isNotBlank() }?.let { "$baseHostUrl/$it" }
    val aspectRatio = computeAspectRatio(selectedFile?.width ?: 0, selectedFile?.height ?: 0)
    val isZeroWidth = (dto.flags and SEVENTV_ACTIVE_ZERO_WIDTH_FLAG) != 0 ||
        ((dto.data?.flags ?: 0) and SEVENTV_DATA_ZERO_WIDTH_FLAG) != 0

    return Emote(
        id = id,
        code = code,
        provider = EmoteProvider.SEVENTV,
        imageUrl = "$baseHostUrl/$fileName",
        isAnimated = dto.data?.animated == true,
        isZeroWidth = isZeroWidth,
        aspectRatio = aspectRatio,
        staticImageUrl = staticUrl,
    )
}

private fun selectSevenTvFile(files: List<SevenTvFileDto>): SevenTvFileDto? {
    if (files.isEmpty()) return null
    val valid = files.filter { it.name.isNotBlank() }
    return valid.firstOrNull { it.name == "2x.webp" }
        ?: valid.firstOrNull { it.name == "1x.webp" }
        ?: valid.firstOrNull {
            it.format.equals("WEBP", ignoreCase = true) ||
                it.format.equals("PNG", ignoreCase = true)
        }
        ?: valid.firstOrNull()
}

private fun selectSevenTvStaticFile(files: List<SevenTvFileDto>): SevenTvFileDto? {
    if (files.isEmpty()) return null
    val valid = files.filter { it.name.isNotBlank() }
    return valid.firstOrNull { it.name == "2x_static.webp" }
        ?: valid.firstOrNull { it.name == "1x_static.webp" }
        ?: valid.firstOrNull { it.name == "2x.png" }
}

private fun mapBttvEmote(dto: BttvEmoteDto): Emote? {
    val id = dto.id.trim()
    val code = dto.code.trim()
    if (id.isEmpty() || code.isEmpty()) return null
    val animated = dto.animated || dto.imageType.equals("gif", ignoreCase = true)
    val primaryUrl = "https://cdn.betterttv.net/emote/$id/2x.webp"
    return Emote(
        id = id,
        code = code,
        provider = EmoteProvider.BTTV,
        imageUrl = primaryUrl,
        isAnimated = animated,
        isZeroWidth = dto.modifier,
        staticImageUrl = if (animated) "https://cdn.betterttv.net/emote/$id/static/2x.webp" else primaryUrl,
    )
}

private fun mapFfzEmote(dto: FfzEmoticonDto): Emote? {
    val code = dto.name.trim()
    if (dto.id <= 0L || code.isEmpty()) return null

    val animatedRaw = dto.animated["2"] ?: dto.animated["1"] ?: dto.animated["4"]
    val staticRaw = dto.urls["2"] ?: dto.urls["1"] ?: dto.urls["4"]
    val chosenRaw = animatedRaw?.takeIf { it.isNotBlank() } ?: staticRaw?.takeIf { it.isNotBlank() }
        ?: return null
    val safeUrl = normalizeHttpsUrl(chosenRaw).takeIf { it.isNotEmpty() } ?: return null
    val safeStaticUrl = staticRaw?.takeIf { it.isNotBlank() }
        ?.let(::normalizeHttpsUrl)
        ?.takeIf { it.isNotEmpty() }

    return Emote(
        id = dto.id.toString(),
        code = code,
        provider = EmoteProvider.FFZ,
        imageUrl = safeUrl,
        isAnimated = !animatedRaw.isNullOrBlank(),
        isZeroWidth = dto.modifier,
        aspectRatio = computeAspectRatio(dto.width, dto.height),
        staticImageUrl = safeStaticUrl,
    )
}

private fun computeAspectRatio(width: Int, height: Int): Float =
    if (width > 0 && height > 0) {
        (width.toFloat() / height.toFloat()).coerceIn(MIN_EMOTE_ASPECT_RATIO, MAX_EMOTE_ASPECT_RATIO)
    } else {
        1f
    }

private fun normalizeHttpsUrl(raw: String): String {
    val trimmed = raw.trim()
    return when {
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        else -> ""
    }
}
