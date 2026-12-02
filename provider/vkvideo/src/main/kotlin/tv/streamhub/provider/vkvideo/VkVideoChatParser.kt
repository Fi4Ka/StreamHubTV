package tv.streamhub.provider.vkvideo

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import tv.streamhub.core.domain.model.ChatBadge
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.network.NetworkClientFactory

internal object VkVideoChatParser {
    private val json: Json = NetworkClientFactory.defaultJson
    private val blockMapper = VkChatMessageMapper(json)

    /**
     * High-contrast 16-color palette (indices 0..15) tuned for `#0E1117` dark TV chat backgrounds.
     */
    private val darkTvAuthorPalette = longArrayOf(
        0xFF63B3ED, // 0: Sky Blue
        0xFFF687B3, // 1: Flamingo Pink
        0xFF68D391, // 2: Mint Green
        0xFFF6AD55, // 3: Warm Amber
        0xFFB794F4, // 4: Soft Violet
        0xFF4FD1C5, // 5: Teal Cyan
        0xFFFC8181, // 6: Coral Red
        0xFFFBD38D, // 7: Golden Sand
        0xFF76E4F7, // 8: Ice Cyan
        0xFFD6BCFA, // 9: Lavender
        0xFF9AE6B4, // 10: Light Emerald
        0xFFFBB6CE, // 11: Rose Pink
        0xFF90CDF4, // 12: Cornflower Blue
        0xFFFAF089, // 13: Lemon Yellow
        0xFFFEB2B2, // 14: Salmon
        0xFF81E6D9, // 15: Aquamarine
    )

    fun parseWsToken(rawJson: String): String? = runCatching {
        val dto = json.decodeFromString<VkWsConnectResponse>(rawJson)
        dto.token.ifBlank { dto.data?.token.orEmpty() }.trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun parseWsChatChannel(rawJson: String): String? = runCatching {
        val dto = json.decodeFromString<VkStreamChatMetaDto>(rawJson)
        if (!dto.error.isNullOrBlank()) null else dto.wsChatChannel.trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun parseChatHistory(channelId: String, rawJson: String): List<ChatMessage> {
        val response = json.decodeFromString<VkChatHistoryResponse>(rawJson)
        return response.data
            .filter { !it.isDeleted && it.id > 0L }
            .sortedWith(compareBy<VkChatMessageDto> { it.createdAt }.thenBy { it.id })
            .mapNotNull { blockMapper.mapMessageDto(channelId, it, ::authorColorForIndex) }
    }

    fun isServerPing(line: String): Boolean = line.trim() == "{}"

    fun isConnectAck(line: String): Boolean = runCatching {
        val envelope = json.decodeFromString<CentrifugoEnvelopeDto>(line)
        envelope.id == 1 && (envelope.connect != null || envelope.result != null)
    }.getOrDefault(false)

    fun parseCentrifugoFrameMessages(channelId: String, rawFrame: String): List<ChatMessage> =
        rawFrame.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "{}" }
            .mapNotNull { line -> parseSingleFrameLine(channelId, line) }
            .toList()

    fun authorColorForIndex(nickColor: Int): Long {
        val index = nickColor.mod(darkTvAuthorPalette.size)
        return darkTvAuthorPalette[index]
    }

    private fun parseSingleFrameLine(channelId: String, line: String): ChatMessage? = runCatching {
        val envelope = json.decodeFromString<CentrifugoEnvelopeDto>(line)
        val payloadElement = extractPublicationPayload(envelope) ?: return@runCatching null
        val messageDto = decodeMessageFromPayload(payloadElement) ?: return@runCatching null
        if (messageDto.isDeleted || messageDto.id <= 0L) {
            null
        } else {
            blockMapper.mapMessageDto(channelId, messageDto, ::authorColorForIndex)
        }
    }.getOrNull()

    private fun extractPublicationPayload(envelope: CentrifugoEnvelopeDto): JsonElement? {
        val pushData = envelope.push?.pub?.data ?: envelope.push?.data
        if (pushData != null) return pushData

        val resultData = envelope.result?.data ?: return null
        val nestedData = (resultData as? JsonObject)?.get("data")
        return if (nestedData is JsonObject && ("type" in nestedData || "author" in nestedData)) {
            nestedData
        } else {
            resultData
        }
    }

    private fun decodeMessageFromPayload(element: JsonElement): VkChatMessageDto? {
        val obj = element as? JsonObject ?: return null
        if ("author" in obj && "id" in obj) {
            return json.decodeFromJsonElement<VkChatMessageDto>(obj)
        }
        val eventPayload = json.decodeFromJsonElement<CentrifugoEventPayloadDto>(obj)
        val isChatMessage = eventPayload.type.isBlank() ||
            eventPayload.type == "message" ||
            eventPayload.type == "chat_message"
        return if (isChatMessage) eventPayload.data else null
    }
}

private class VkChatMessageMapper(private val json: Json) {
    fun mapMessageDto(
        channelId: String,
        dto: VkChatMessageDto,
        colorResolver: (Int) -> Long,
    ): ChatMessage? {
        val parsedBlocks = buildTextAndEmotes(dto.data)
        if (parsedBlocks.first.isBlank() && parsedBlocks.second.isEmpty()) {
            return null
        }

        val author = dto.author
        val authorName = author?.displayName
            ?.ifBlank { author.nick }
            ?.ifBlank { author.name }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "Зритель"

        val epochMs = if (dto.createdAt in 1 until EPOCH_SECONDS_THRESHOLD) {
            dto.createdAt * MILLIS_PER_SECOND
        } else {
            dto.createdAt
        }

        return ChatMessage(
            id = dto.id.toString(),
            platform = Platform.VK_VIDEO,
            channelId = channelId,
            authorName = authorName,
            authorColorHex = colorResolver(author?.nickColor ?: 0),
            badges = mapBadges(author),
            text = parsedBlocks.first,
            emotes = parsedBlocks.second,
            timestampEpochMs = epochMs,
        )
    }

    private fun buildTextAndEmotes(blocks: List<VkChatBlockDto>): Pair<String, List<Emote>> {
        val builder = StringBuilder()
        val nativeEmotes = LinkedHashMap<String, Emote>()

        blocks.forEach { block ->
            when (block.type) {
                "text" -> appendTextBlock(builder, block)
                "smile" -> appendSmileBlock(builder, nativeEmotes, block)
                "mention" -> appendMentionOrLink(builder, extractMentionText(block))
                "link" -> appendMentionOrLink(builder, extractLinkText(block))
            }
        }

        return builder.toString().trim() to nativeEmotes.values.toList()
    }

    private fun appendTextBlock(builder: StringBuilder, block: VkChatBlockDto) {
        if (block.modificator == "BLOCK_END" && block.content.isBlank()) return
        val unwrapped = unwrapVkTextContent(block.content)
        if (unwrapped.isNotEmpty()) {
            builder.append(unwrapped)
        }
    }

    private fun appendSmileBlock(
        builder: StringBuilder,
        nativeEmotes: MutableMap<String, Emote>,
        block: VkChatBlockDto,
    ) {
        val rawName = block.name.trim()
        if (rawName.isEmpty()) return
        val code = if (rawName.startsWith(":") && rawName.endsWith(":")) rawName else ":$rawName:"
        val imageUrl = block.mediumUrl.ifBlank { block.smallUrl }.ifBlank { block.largeUrl }.trim()

        if (builder.isNotEmpty() && !builder.endsWith(' ')) {
            builder.append(' ')
        }
        builder.append(code)
        builder.append(' ')

        if (imageUrl.isNotEmpty()) {
            val emoteId = block.id.ifBlank { rawName }
            nativeEmotes[code] = Emote(
                id = emoteId,
                code = code,
                provider = EmoteProvider.NATIVE,
                imageUrl = imageUrl,
                isAnimated = block.isAnimated,
            )
        }
    }

    private fun appendMentionOrLink(builder: StringBuilder, text: String) {
        if (text.isBlank()) return
        if (builder.isNotEmpty() && !builder.endsWith(' ')) {
            builder.append(' ')
        }
        builder.append(text.trim())
    }

    private fun extractMentionText(block: VkChatBlockDto): String {
        val name = block.displayName.ifBlank { block.nick }.ifBlank { unwrapVkTextContent(block.content) }.trim()
        return when {
            name.isEmpty() -> ""
            name.startsWith("@") -> name
            else -> "@$name"
        }
    }

    private fun extractLinkText(block: VkChatBlockDto): String =
        block.url.ifBlank { unwrapVkTextContent(block.content) }.ifBlank { block.displayName }.trim()

    private fun unwrapVkTextContent(rawContent: String): String {
        val trimmed = rawContent.trim()
        if (!trimmed.startsWith("[")) return rawContent
        return runCatching {
            val array = json.parseToJsonElement(trimmed) as? JsonArray
            array?.firstOrNull()?.jsonPrimitive?.content ?: rawContent
        }.getOrDefault(rawContent)
    }

    private fun mapBadges(author: VkChatAuthorDto?): List<ChatBadge> {
        if (author == null) return emptyList()
        val combined = author.roles + author.badges
        val seen = LinkedHashMap<String, ChatBadge>()
        combined.forEach { dto ->
            val imageUrl = dto.smallUrl.ifBlank { dto.mediumUrl }.ifBlank { dto.largeUrl }.trim()
            val title = dto.name.ifBlank { dto.title }.trim()
            val id = dto.id.ifBlank { title }.trim()
            if (id.isNotEmpty() && imageUrl.isNotEmpty()) {
                seen.putIfAbsent(
                    id,
                    ChatBadge(
                        id = id,
                        title = title.ifBlank { id },
                        imageUrl = imageUrl,
                    ),
                )
            }
        }
        return seen.values.toList()
    }

    companion object {
        private const val EPOCH_SECONDS_THRESHOLD = 10_000_000_000L
        private const val MILLIS_PER_SECOND = 1_000L
    }
}
