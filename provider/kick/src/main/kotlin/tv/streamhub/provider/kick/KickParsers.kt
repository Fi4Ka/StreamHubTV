package tv.streamhub.provider.kick

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatBadge
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.network.NetworkClientFactory

internal data class KickChannelChatMeta(
    val channelId: Long,
    val chatroomId: Long,
)

internal data class ParsedKickSubcategories(
    val categories: List<CategoryInfo>,
    val hasNextPageHint: Boolean?,
)

internal object KickParsers {
    private val json: Json = NetworkClientFactory.defaultJson

    fun parseLivestreamCatalog(rawJson: String, defaultLanguage: String = ""): List<StreamInfo> {
        val root = json.parseToJsonElement(rawJson)
        val items: List<KickLivestreamItemDto> = when (root) {
            is JsonArray -> json.decodeFromJsonElement<List<KickLivestreamItemDto>>(root)
            is JsonObject -> json.decodeFromJsonElement<KickLivestreamsEnvelopeDto>(root).data
            else -> emptyList()
        }
        return items.filter { it.isLive }.mapNotNull { mapCatalogItemToStreamInfo(it, defaultLanguage) }
    }

    fun parseSubcategories(rawJson: String): ParsedKickSubcategories {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull()
            ?: return ParsedKickSubcategories(emptyList(), null)
        val (itemsArray, hasNextHint) = extractKickSubcategoriesEnvelope(root)
        val parsed = itemsArray?.mapNotNull { el ->
            (el as? JsonObject)?.let(::mapKickSubcategoryObject)
        }.orEmpty()
        return ParsedKickSubcategories(categories = parsed, hasNextPageHint = hasNextHint)
    }

    fun aggregateCategoriesFromStreams(streams: List<StreamInfo>): List<CategoryInfo> {
        val acc = LinkedHashMap<String, MutableKickCategoryAcc>()
        streams.forEach { stream -> accumulateKickCategory(stream, acc) }
        return acc.values
            .sortedByDescending { it.viewerCount }
            .map { item ->
                CategoryInfo(
                    id = item.key,
                    name = item.name,
                    displayName = StreamCategoryMatcher.displayLabel(item.name),
                    coverUrl = item.coverUrl,
                    viewerCount = item.viewerCount,
                    platforms = setOf(Platform.KICK),
                )
            }
    }

    fun mergeAndDeduplicateStreams(
        featuredRu: List<StreamInfo>,
        topEn: List<StreamInfo>,
        limit: Int,
    ): List<StreamInfo> {
        val merged = LinkedHashMap<String, StreamInfo>()
        (featuredRu + topEn).forEach { info ->
            val key = info.channel.canonicalId
            if (key.isNotEmpty() && key !in merged) {
                merged[key] = info
            }
        }
        return merged.values.take(limit.coerceAtLeast(1))
    }

    fun parseChannelDetail(rawJson: String): KickChannelDetailDto? = runCatching {
        val dto = json.decodeFromString<KickChannelDetailDto>(rawJson)
        dto.takeIf { it.slug.isNotBlank() || it.id > 0L }
    }.getOrNull()

    fun mapDetailToChannel(dto: KickChannelDetailDto): Channel? {
        val slug = dto.slug.trim().lowercase()
        if (slug.isEmpty()) return null
        val liveStream = dto.livestream?.takeIf { it.isLive }
        return Channel(
            id = slug,
            platform = Platform.KICK,
            slug = slug,
            displayName = dto.user?.username?.trim()?.takeIf { it.isNotEmpty() } ?: dto.slug.trim(),
            avatarUrl = dto.user?.profilePic?.trim()?.takeIf { it.isNotEmpty() },
            previewImageUrl = extractKickThumbnailUrl(dto.livestream?.thumbnail),
            isLive = liveStream != null,
            externalUserId = dto.userId?.takeIf { it > 0L }?.toString(),
            liveTitle = liveStream?.sessionTitle?.trim()?.takeIf { it.isNotEmpty() },
            liveCategoryName = liveStream?.categories?.firstOrNull()?.name?.trim()?.takeIf { it.isNotEmpty() },
            liveViewerCount = liveStream?.viewerCount?.coerceAtLeast(0),
        )
    }

    fun mapDetailToLiveStreamInfo(dto: KickChannelDetailDto): StreamInfo? {
        val livestream = dto.livestream?.takeIf { it.isLive } ?: return null
        val channel = mapDetailToChannel(dto)?.copy(isLive = true) ?: return null
        return StreamInfo(
            channel = channel,
            title = livestream.sessionTitle.ifBlank { channel.displayName },
            categoryName = livestream.categories.firstOrNull()?.name.orEmpty(),
            viewerCount = livestream.viewerCount,
            thumbnailUrl = extractKickThumbnailUrl(livestream.thumbnail),
            startedAtEpochMs = parseKickTimestampMs(livestream.startTime)
                ?: parseKickTimestampMs(livestream.createdAt),
        )
    }

    fun parsePlaybackSources(rawJson: String): List<PlaybackSource> {
        val detail = parseChannelDetail(rawJson) ?: return emptyList()
        val playbackUrl = detail.playbackUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val isOnline = detail.livestream == null || detail.livestream.isLive
        if (!isOnline) return emptyList()

        return listOf(
            PlaybackSource(
                url = playbackUrl,
                protocol = StreamProtocol.HLS,
                qualityLabel = "Auto (HLS)",
                headers = mapOf(
                    "Referer" to "https://kick.com/",
                    "Origin" to "https://kick.com",
                ),
            ),
        )
    }

    fun parseChannelChatMeta(rawJson: String): KickChannelChatMeta? {
        val detail = parseChannelDetail(rawJson) ?: return null
        val channelId = detail.id
        val chatroomId = detail.chatroom?.id ?: 0L
        return if (channelId > 0L && chatroomId > 0L) {
            KickChannelChatMeta(channelId = channelId, chatroomId = chatroomId)
        } else {
            null
        }
    }

    fun matchesSearchQuery(stream: StreamInfo, query: String): Boolean {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return false
        return stream.channel.slug.lowercase().contains(needle) ||
            stream.channel.displayName.lowercase().contains(needle) ||
            stream.title.lowercase().contains(needle) ||
            stream.categoryName.lowercase().contains(needle)
    }
}

private data class MutableKickCategoryAcc(
    val key: String,
    val name: String,
    var coverUrl: String?,
    var viewerCount: Int,
    var topStreamViewers: Int,
)

private fun extractKickSubcategoriesEnvelope(root: JsonElement): Pair<JsonArray?, Boolean?> = when (root) {
    is JsonArray -> root to null
    is JsonObject -> {
        val arr = (root["data"] as? JsonArray)
            ?: (root["subcategories"] as? JsonArray)
            ?: (root["categories"] as? JsonArray)
        arr to resolveKickNextPageHint(root)
    }
    else -> null to null
}

private fun resolveKickNextPageHint(root: JsonObject): Boolean? {
    val nextPageUrl = (root["next_page_url"] as? JsonPrimitive)?.contentOrNull
    val currentPage = (root["current_page"] as? JsonPrimitive)?.intOrNull
    val lastPage = (root["last_page"] as? JsonPrimitive)?.intOrNull
    return when {
        root.containsKey("next_page_url") -> !nextPageUrl.isNullOrBlank()
        currentPage != null && lastPage != null -> currentPage < lastPage
        else -> null
    }
}

private fun mapKickSubcategoryObject(obj: JsonObject): CategoryInfo? {
    val rawName = (obj.optString("name") ?: obj.optString("title"))?.trim().orEmpty()
    if (rawName.isEmpty()) return null
    val canonical = StreamCategoryMatcher.canonicalKey(rawName)
    val id = listOfNotNull(obj.optString("id"), obj.optString("slug"))
        .firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }
        ?: canonical
    val cover = extractKickThumbnailUrl(obj["banner"])
        ?: extractKickThumbnailUrl(obj["icon"])
        ?: listOfNotNull(obj.optString("banner_url"), obj.optString("src"))
            .firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }
    val viewers = (obj.optIntVal("viewers") ?: obj.optIntVal("viewer_count") ?: 0).coerceAtLeast(0)
    return CategoryInfo(
        id = id,
        name = rawName,
        displayName = StreamCategoryMatcher.displayLabel(rawName),
        coverUrl = cover,
        viewerCount = viewers,
        platforms = setOf(Platform.KICK),
    )
}

private fun accumulateKickCategory(
    stream: StreamInfo,
    acc: MutableMap<String, MutableKickCategoryAcc>,
) {
    val rawName = stream.categoryName.trim()
    if (rawName.isEmpty()) return
    val key = StreamCategoryMatcher.canonicalKey(rawName)
    val viewers = stream.viewerCount.coerceAtLeast(0)
    val existing = acc[key]
    if (existing == null) {
        acc[key] = MutableKickCategoryAcc(
            key = key,
            name = rawName,
            coverUrl = stream.thumbnailUrl,
            viewerCount = viewers,
            topStreamViewers = viewers,
        )
        return
    }
    existing.viewerCount += viewers
    val hasBetterThumb = stream.thumbnailUrl != null && viewers > existing.topStreamViewers
    if (existing.coverUrl == null || hasBetterThumb) {
        existing.coverUrl = stream.thumbnailUrl ?: existing.coverUrl
        existing.topStreamViewers = maxOf(existing.topStreamViewers, viewers)
    }
}

private fun mapCatalogItemToStreamInfo(
    item: KickLivestreamItemDto,
    defaultLanguage: String = "",
): StreamInfo? {
    val channelDto = item.channel
    val slug = channelDto?.slug?.ifBlank { item.slug }?.trim()?.lowercase().orEmpty()
    if (slug.isEmpty()) return null

    val displayName = channelDto?.user?.username?.trim()?.takeIf { it.isNotEmpty() } ?: slug
    val thumbnailUrl = extractKickThumbnailUrl(item.thumbnail)
    val categoryName = item.categories.firstOrNull()?.name?.trim().orEmpty()
    val channel = Channel(
        id = slug,
        platform = Platform.KICK,
        slug = slug,
        displayName = displayName,
        avatarUrl = channelDto?.user?.profilePic?.trim()?.takeIf { it.isNotEmpty() },
        previewImageUrl = thumbnailUrl,
        isLive = true,
        externalUserId = channelDto?.userId?.takeIf { it > 0L }?.toString(),
        liveTitle = item.sessionTitle.trim().takeIf { it.isNotEmpty() },
        liveCategoryName = categoryName.takeIf { it.isNotEmpty() },
        liveViewerCount = item.viewerCount.coerceAtLeast(0),
    )
    return StreamInfo(
        channel = channel,
        title = item.sessionTitle.ifBlank { displayName },
        categoryName = categoryName,
        viewerCount = item.viewerCount,
        thumbnailUrl = thumbnailUrl,
        startedAtEpochMs = parseKickTimestampMs(item.startTime)
            ?: parseKickTimestampMs(item.createdAt),
        language = normalizeKickLanguage(item.language, defaultLanguage),
    )
}

private fun normalizeKickLanguage(raw: String, fallback: String): String =
    when (raw.trim().lowercase(Locale.ROOT)) {
        "ru", "russian" -> "ru"
        "en", "english" -> "en"
        "" -> fallback.trim().lowercase(Locale.ROOT)
        else -> raw.trim().lowercase(Locale.ROOT).take(2)
    }

private fun JsonObject.optString(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.optIntVal(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private val KICK_FRACTIONAL_SECONDS_REGEX = Regex("\\.\\d+(?=Z$)")
private val KICK_UTC_OFFSET_REGEX = Regex("[+-]00:?00$")

internal fun extractKickThumbnailUrl(element: JsonElement?): String? = when (element) {
    is JsonPrimitive -> element.contentOrNull?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
    is JsonObject -> listOf("url", "src", "responsive", "srcset")
        .firstNotNullOfOrNull { key ->
            (element[key] as? JsonPrimitive)?.contentOrNull
                ?.trim()
                ?.substringBefore(',')
                ?.trim()
                ?.substringBefore(' ')
                ?.takeIf { it.isNotEmpty() }
        }
    else -> null
}

private val kickIsoUtcFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
}

internal fun parseKickTimestampMs(raw: String?): Long? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching {
        val normalized = trimmed
            .replace(' ', 'T')
            .replace(KICK_UTC_OFFSET_REGEX, "Z")
            .let { if (it.endsWith("Z")) it else "${it}Z" }
            .replace(KICK_FRACTIONAL_SECONDS_REGEX, "")
        kickIsoUtcFormat.get()?.parse(normalized)?.time
    }.getOrNull()
}

internal object KickChatParser {
    private val json: Json = NetworkClientFactory.defaultJson
    private val kickEmoteRegex = Regex("\\[emote:(\\d+):([^\\]]+)\\]")
    private val fallbackPalette = longArrayOf(
        0xFF53FC18,
        0xFF63B3ED,
        0xFFF687B3,
        0xFFF6AD55,
        0xFFB794F4,
        0xFF4FD1C5,
        0xFFFC8181,
        0xFFFBD38D,
    )

    const val PUSHER_PONG_FRAME = """{"event":"pusher:pong","data":{}}"""

    fun buildSubscribeFrame(chatroomId: Long): String = json.encodeToString(
        KickPusherSubscribeFrameDto(
            event = "pusher:subscribe",
            data = KickPusherSubscribeDataDto(
                auth = "",
                channel = "chatrooms.$chatroomId.v2",
            ),
        ),
    )

    fun parseChatHistory(
        channelId: String,
        rawJson: String,
        fallbackTimestampMs: Long = System.currentTimeMillis(),
    ): List<ChatMessage> {
        val envelope = json.decodeFromString<KickChatHistoryEnvelopeDto>(rawJson)
        val rawMessages = envelope.data?.messages.orEmpty()
        return rawMessages
            .mapIndexedNotNull { index, dto ->
                mapKickChatMessage(
                    channelId = channelId,
                    dto = dto,
                    fallbackTimestampMs = fallbackTimestampMs + index,
                )
            }
            .sortedBy { it.timestampEpochMs }
    }

    fun parsePusherEventName(rawFrame: String): String? = runCatching {
        json.decodeFromString<KickPusherFrameDto>(rawFrame).event
    }.getOrNull()

    fun parsePusherChatMessage(
        channelId: String,
        rawFrame: String,
        fallbackTimestampMs: Long = System.currentTimeMillis(),
    ): ChatMessage? = runCatching {
        val frame = json.decodeFromString<KickPusherFrameDto>(rawFrame)
        if (!frame.event.endsWith("ChatMessageEvent")) return@runCatching null

        val dataElement = frame.data ?: return@runCatching null
        val dto = when (dataElement) {
            is JsonPrimitive -> {
                val nestedJson = dataElement.contentOrNull ?: return@runCatching null
                json.decodeFromString<KickChatMessageDto>(nestedJson)
            }
            is JsonObject -> json.decodeFromJsonElement<KickChatMessageDto>(dataElement)
            else -> return@runCatching null
        }
        mapKickChatMessage(channelId = channelId, dto = dto, fallbackTimestampMs = fallbackTimestampMs)
    }.getOrNull()

    internal fun extractTextAndKickEmotes(rawContent: String): Pair<String, List<Emote>> {
        if (rawContent.isEmpty()) return "" to emptyList()
        val matches = kickEmoteRegex.findAll(rawContent).toList()
        if (matches.isEmpty()) return rawContent.trim() to emptyList()

        val textBuilder = StringBuilder(rawContent.length)
        val emotes = LinkedHashMap<String, Emote>()
        var cursor = 0

        matches.forEach { match ->
            if (match.range.first > cursor) {
                textBuilder.append(rawContent, cursor, match.range.first)
            }
            val emoteId = match.groupValues[1].trim()
            val emoteName = match.groupValues[2].trim()
            if (emoteId.isNotEmpty() && emoteName.isNotEmpty()) {
                if (textBuilder.isNotEmpty() && !textBuilder[textBuilder.length - 1].isWhitespace()) {
                    textBuilder.append(' ')
                }
                textBuilder.append(emoteName)
                val afterIdx = match.range.last + 1
                if (afterIdx < rawContent.length && !rawContent[afterIdx].isWhitespace()) {
                    textBuilder.append(' ')
                }
                if (emoteName !in emotes) {
                    emotes[emoteName] = Emote(
                        id = emoteId,
                        code = emoteName,
                        provider = EmoteProvider.NATIVE,
                        imageUrl = "https://files.kick.com/emotes/$emoteId/fullsize",
                    )
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < rawContent.length) {
            textBuilder.append(rawContent, cursor, rawContent.length)
        }
        return textBuilder.toString().trim() to emotes.values.toList()
    }

    private fun mapKickChatMessage(
        channelId: String,
        dto: KickChatMessageDto,
        fallbackTimestampMs: Long,
    ): ChatMessage? {
        val (text, emotes) = extractTextAndKickEmotes(dto.content)
        if (text.isEmpty() && emotes.isEmpty()) return null

        val authorName = dto.sender?.username?.trim()?.takeIf { it.isNotEmpty() } ?: "KickViewer"
        val timestampMs = parseKickTimestampMs(dto.createdAt) ?: fallbackTimestampMs
        val id = dto.id.trim().ifEmpty {
            "kick_${timestampMs}_${authorName.hashCode()}_${text.hashCode()}"
        }

        return ChatMessage(
            id = id,
            platform = Platform.KICK,
            channelId = channelId,
            authorName = authorName,
            authorColorHex = parseHexColor(dto.sender?.identity?.color) ?: fallbackColor(authorName),
            badges = mapKickRoleBadges(dto.sender?.identity?.badges.orEmpty()),
            text = text,
            emotes = emotes,
            timestampEpochMs = timestampMs,
        )
    }

    private fun parseHexColor(rawColor: String?): Long? {
        val cleaned = rawColor?.trim()?.removePrefix("#") ?: return null
        if (cleaned.length != HEX_RGB_LENGTH) return null
        val rgb = cleaned.toLongOrNull(radix = 16) ?: return null
        return 0xFF000000L or rgb
    }

    private fun fallbackColor(name: String): Long {
        val idx = name.hashCode().mod(fallbackPalette.size)
        return fallbackPalette[idx]
    }

    private const val HEX_RGB_LENGTH = 6
}

private val KICK_ROLE_BADGE_MAP: Map<String, Pair<String, String>> = mapOf(
    "broadcaster" to ("broadcaster" to "STR"),
    "moderator" to ("moderator" to "MOD"),
    "vip" to ("vip" to "VIP"),
    "og" to ("vip" to "OG"),
    "founder" to ("subscriber" to "SUB"),
    "subscriber" to ("subscriber" to "SUB"),
)

private fun mapKickRoleBadges(rawBadges: List<KickChatBadgeDto>): List<ChatBadge> {
    if (rawBadges.isEmpty()) return emptyList()
    val seen = LinkedHashSet<String>()
    return rawBadges.mapNotNull { badge ->
        val mapped = KICK_ROLE_BADGE_MAP[badge.type.trim().lowercase(Locale.ROOT)] ?: return@mapNotNull null
        if (seen.add(mapped.first)) {
            ChatBadge(id = mapped.first, title = mapped.second, imageUrl = "")
        } else {
            null
        }
    }
}
