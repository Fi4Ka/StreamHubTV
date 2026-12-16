package tv.streamhub.provider.twitch

import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.CategoryPage
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatBadge
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamPage
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.network.NetworkClientFactory

internal object TwitchQueries {
    private val json: Json = NetworkClientFactory.defaultJson

    private const val STREAM_NODE_FIELDS = """
        id title viewersCount createdAt
        previewImageURL(width: 640, height: 360)
        game { name }
        broadcaster { id login displayName profileImageURL(width: 70) broadcastSettings { language } }
    """

    private const val TOP_STREAMS_GQL = """
        query(${'$'}limit: Int!, ${'$'}cursor: Cursor) {
          streams(
            first: ${'$'}limit,
            after: ${'$'}cursor,
            options: { recommendationsContext: { platform: "web" }, sort: VIEWER_COUNT }
          ) {
            edges { cursor node { $STREAM_NODE_FIELDS } }
            pageInfo { hasNextPage }
          }
        }
    """

    private const val TOP_STREAMS_LANG_GQL = """
        query(${'$'}limit: Int!, ${'$'}langs: [Language!], ${'$'}cursor: Cursor) {
          streams(first: ${'$'}limit, after: ${'$'}cursor, options: { languages: ${'$'}langs, sort: VIEWER_COUNT }) {
            edges { cursor node { $STREAM_NODE_FIELDS } }
            pageInfo { hasNextPage }
          }
        }
    """

    private const val GAME_STREAMS_GQL = """
        query(${'$'}game: String!, ${'$'}limit: Int!, ${'$'}cursor: Cursor) {
          game(name: ${'$'}game) {
            name
            streams(first: ${'$'}limit, after: ${'$'}cursor, options: { sort: VIEWER_COUNT }) {
              edges { cursor node { $STREAM_NODE_FIELDS } }
              pageInfo { hasNextPage }
            }
          }
        }
    """

    private const val GAME_STREAMS_LANG_GQL = """
        query(${'$'}game: String!, ${'$'}limit: Int!, ${'$'}langs: [String!], ${'$'}cursor: Cursor) {
          game(name: ${'$'}game) {
            name
            streams(first: ${'$'}limit, after: ${'$'}cursor, options: { languages: ${'$'}langs, sort: VIEWER_COUNT }) {
              edges { cursor node { $STREAM_NODE_FIELDS } }
              pageInfo { hasNextPage }
            }
          }
        }
    """

    private const val TOP_CATEGORIES_GQL = """
        query(${'$'}limit: Int!, ${'$'}cursor: Cursor) {
          games(first: ${'$'}limit, after: ${'$'}cursor, options: { sort: VIEWER_COUNT }) {
            edges {
              cursor
              node {
                id name displayName viewersCount
                boxArtURL(width: 285, height: 380)
              }
            }
            pageInfo { hasNextPage }
          }
        }
    """

    private const val SEARCH_CHANNELS_GQL = """
        query(${'$'}q: String!) {
          searchFor(userQuery: ${'$'}q, platform: "web") {
            channels {
              items {
                id login displayName profileImageURL(width: 70)
                stream { id title viewersCount createdAt previewImageURL(width: 640, height: 360) game { name } }
              }
            }
          }
        }
    """

    private const val USER_LIVE_STREAM_GQL = """
        query(${'$'}login: String!) {
          user(login: ${'$'}login) {
            id login displayName profileImageURL(width: 70) broadcastSettings { language }
            stream {
              id title viewersCount createdAt
              previewImageURL(width: 640, height: 360)
              game { name }
            }
          }
        }
    """

    private const val PLAYBACK_TOKEN_GQL = """
        query(${'$'}login: String!) {
          streamPlaybackAccessToken(
            channelName: ${'$'}login,
            params: { platform: "web", playerBackend: "mediaplayer", playerType: "site" }
          ) { value signature }
        }
    """

    fun buildTopStreamsBody(
        limit: Int,
        language: String? = null,
        category: String? = null,
        cursor: String? = null,
    ): String {
        val langUpper = language?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val gameName = category?.trim()?.takeIf { it.isNotEmpty() }?.let(::normalizeTwitchGameName)
        val cleanCursor = cursor?.trim()?.takeIf { it.isNotEmpty() }
        val query = when {
            gameName != null && langUpper != null -> GAME_STREAMS_LANG_GQL
            gameName != null -> GAME_STREAMS_GQL
            langUpper != null -> TOP_STREAMS_LANG_GQL
            else -> TOP_STREAMS_GQL
        }.trimIndent()
        val vars = LinkedHashMap<String, JsonElement>()
        if (gameName != null) vars["game"] = JsonPrimitive(gameName)
        vars["limit"] = JsonPrimitive(limit)
        if (langUpper != null) vars["langs"] = JsonArray(listOf(JsonPrimitive(langUpper)))
        if (cleanCursor != null) vars["cursor"] = JsonPrimitive(cleanCursor)
        return json.encodeToString(TwitchGqlRequest(query = query, variables = vars))
    }

    fun buildTopCategoriesBody(
        limit: Int,
        cursor: String? = null,
    ): String {
        val cleanCursor = cursor?.trim()?.takeIf { it.isNotEmpty() }
        val vars = LinkedHashMap<String, JsonElement>()
        vars["limit"] = JsonPrimitive(limit)
        if (cleanCursor != null) vars["cursor"] = JsonPrimitive(cleanCursor)
        return json.encodeToString(
            TwitchGqlRequest(
                query = TOP_CATEGORIES_GQL.trimIndent(),
                variables = vars,
            ),
        )
    }

    private fun normalizeTwitchGameName(raw: String): String = when (raw.lowercase(Locale.ROOT)) {
        "counter-strike 2", "cs2", "cs 2" -> "Counter-Strike"
        "gta 5", "gta v", "gta rp" -> "Grand Theft Auto V"
        "общение", "irl" -> "Just Chatting"
        "мир танков" -> "World of Tanks"
        "побег из таркова" -> "Escape from Tarkov"
        "дота 2" -> "Dota 2"
        "майнкрафт" -> "Minecraft"
        else -> raw
    }

    fun buildSearchBody(query: String): String = json.encodeToString(
        TwitchGqlRequest(
            query = SEARCH_CHANNELS_GQL.trimIndent(),
            variables = mapOf("q" to JsonPrimitive(query)),
        ),
    )

    fun buildUserStreamBatchBody(logins: List<String>): String = json.encodeToString(
        logins.map { login ->
            TwitchGqlRequest(
                query = USER_LIVE_STREAM_GQL.trimIndent(),
                variables = mapOf("login" to JsonPrimitive(login)),
            )
        },
    )

    fun buildUserStreamBody(login: String): String = json.encodeToString(
        TwitchGqlRequest(
            query = USER_LIVE_STREAM_GQL.trimIndent(),
            variables = mapOf("login" to JsonPrimitive(login)),
        ),
    )

    fun buildPlaybackTokenBody(login: String): String = json.encodeToString(
        TwitchGqlRequest(
            query = PLAYBACK_TOKEN_GQL.trimIndent(),
            variables = mapOf("login" to JsonPrimitive(login)),
        ),
    )
}

internal object TwitchParsers {
    private val json: Json = NetworkClientFactory.defaultJson
    const val DEFAULT_SUPPORTED_CODECS = "h265,h264"

    fun parseTopStreams(rawJson: String, defaultLanguage: String = ""): List<StreamInfo> =
        parseStreamsPage(rawJson, defaultLanguage).streams

    fun parseStreamsPage(rawJson: String, defaultLanguage: String = ""): StreamPage {
        val response = json.decodeFromString<TwitchTopStreamsResponse>(rawJson)
        if (response.data == null && response.errors.isNotEmpty()) {
            throw IOException(response.errors.first().message.ifBlank { "Twitch GQL error" })
        }
        val connection = response.data?.game?.streams ?: response.data?.streams
        val edges = connection?.edges.orEmpty()
        val fallbackLang = defaultLanguage.trim().lowercase(Locale.ROOT)
        val streams = edges.mapNotNull { edge -> mapStreamNode(edge.node, fallbackLang) }
        val lastCursor = edges.lastOrNull { !it.cursor.isNullOrBlank() }?.cursor?.trim()
        val nextCursor = if (connection?.pageInfo?.hasNextPage == true) lastCursor else null
        return StreamPage(streams = streams, nextCursor = nextCursor)
    }

    fun parseTopCategories(rawJson: String): CategoryPage {
        val response = json.decodeFromString<TwitchTopCategoriesResponse>(rawJson)
        if (response.data == null && response.errors.isNotEmpty()) {
            throw IOException(response.errors.first().message.ifBlank { "Twitch GQL categories error" })
        }
        val connection = response.data?.games
        val edges = connection?.edges.orEmpty()
        val categories = edges.mapNotNull { edge ->
            val node = edge.node ?: return@mapNotNull null
            val rawName = node.name.trim()
            if (rawName.isEmpty()) return@mapNotNull null
            val display = node.displayName.trim().ifEmpty { StreamCategoryMatcher.displayLabel(rawName) }
            val cover = node.boxArtURL.trim()
                .replace("{width}", "285")
                .replace("{height}", "380")
                .takeIf { it.isNotEmpty() }
            CategoryInfo(
                id = node.id.trim().ifEmpty { StreamCategoryMatcher.canonicalKey(rawName) },
                name = rawName,
                displayName = display,
                coverUrl = cover,
                viewerCount = node.viewersCount.coerceAtLeast(0),
                platforms = setOf(Platform.TWITCH),
            )
        }
        val lastCursor = edges.lastOrNull { !it.cursor.isNullOrBlank() }?.cursor?.trim()
        val nextCursor = if (connection?.pageInfo?.hasNextPage == true) lastCursor else null
        return CategoryPage(categories = categories, nextCursor = nextCursor)
    }

    fun parseSearchChannels(rawJson: String, limit: Int): List<Channel> {
        val response = json.decodeFromString<TwitchSearchResponse>(rawJson)
        if (response.data == null && response.errors.isNotEmpty()) {
            throw IOException(response.errors.first().message.ifBlank { "Twitch GQL search error" })
        }
        val items = response.data?.searchFor?.channels?.items.orEmpty()
        return items.mapNotNull(::mapUserToChannel).take(limit.coerceAtLeast(1))
    }

    fun parseUserLiveStreamsBatch(rawJson: String): List<StreamInfo> {
        val trimmed = rawJson.trim()
        return if (trimmed.startsWith("[")) {
            json.decodeFromString<List<TwitchUserResponse>>(trimmed)
                .mapNotNull(::mapTwitchUserResponseToLiveStream)
        } else {
            listOfNotNull(mapTwitchUserResponseToLiveStream(json.decodeFromString<TwitchUserResponse>(trimmed)))
        }
    }

    fun parsePlaybackAccessToken(rawJson: String): TwitchPlaybackAccessTokenDto? {
        val response = json.decodeFromString<TwitchPlaybackTokenResponse>(rawJson)
        val token = response.data?.streamPlaybackAccessToken ?: return null
        return token.takeIf { it.value.isNotBlank() && it.signature.isNotBlank() }
    }

    fun parsePlaybackTokenMeta(rawTokenValue: String): TwitchPlaybackTokenMeta {
        val obj = runCatching { json.parseToJsonElement(rawTokenValue).jsonObject }.getOrNull()
            ?: return TwitchPlaybackTokenMeta()
        val hideAds = (obj["hide_ads"] as? JsonPrimitive)?.booleanOrNull ?: false
        val subscriber = (obj["subscriber"] as? JsonPrimitive)?.booleanOrNull ?: false
        return TwitchPlaybackTokenMeta(
            hideAds = hideAds,
            subscriber = subscriber,
        )
    }

    fun resolvePlaybackAuthStatusNote(
        isAuthenticatedToken: Boolean,
        tokenMeta: TwitchPlaybackTokenMeta,
        hasIncompatibleCustomClientId: Boolean,
    ): String? = when {
        isAuthenticatedToken && tokenMeta.hideAds ->
            "Поток авторизован • Turbo/Подписка (без рекламы)"
        isAuthenticatedToken ->
            "Поток авторизован • реклама Twitch активна"
        hasIncompatibleCustomClientId ->
            "Кастомный Client-ID: чат и подписки работают, видео в анонимном режиме"
        else -> null
    }

    fun buildUsherMasterPlaylistUrl(
        login: String,
        token: TwitchPlaybackAccessTokenDto,
        randomNonce: Int,
        usherBaseUrl: String = TwitchProvider.DEFAULT_USHER_BASE_URL,
        supportedCodecs: String = DEFAULT_SUPPORTED_CODECS,
        playSessionId: String = DEFAULT_PLAY_SESSION_ID,
    ): String {
        val normalizedLogin = URLEncoder.encode(login.trim().lowercase(), UTF_8_NAME)
        val encodedSig = URLEncoder.encode(token.signature, UTF_8_NAME)
        val encodedToken = URLEncoder.encode(token.value, UTF_8_NAME)
        val cleanCodecs = supportedCodecs.trim().ifEmpty { DEFAULT_SUPPORTED_CODECS }
        val encodedCodecs = URLEncoder.encode(cleanCodecs, UTF_8_NAME).replace("%2C", ",")
        val cleanSession = playSessionId.trim().ifEmpty { DEFAULT_PLAY_SESSION_ID }
        val safeBase = usherBaseUrl.trimEnd('/')
        return "$safeBase/api/channel/hls/$normalizedLogin.m3u8" +
            "?allow_source=true&allow_audio_only=true&fast_bread=true" +
            "&reassignments_supported=true&playlist_include_framerate=true" +
            "&cdm=wv&acmb=e30%3D&play_session_id=$cleanSession" +
            "&supported_codecs=$encodedCodecs&platform=web" +
            "&p=$randomNonce&player_backend=mediaplayer&sig=$encodedSig&token=$encodedToken"
    }

    private const val DEFAULT_PLAY_SESSION_ID = "00000000000000000000000000000000"

    fun buildPlaybackSource(
        masterPlaylistUrl: String,
        authStatusNote: String? = null,
    ): PlaybackSource = PlaybackSource(
        url = masterPlaylistUrl,
        protocol = StreamProtocol.HLS,
        qualityLabel = "Auto (HLS)",
        headers = mapOf(
            "Referer" to "https://www.twitch.tv/",
            "Origin" to "https://www.twitch.tv",
        ),
        isLowLatency = true,
        authStatusNote = authStatusNote,
    )

    private const val UTF_8_NAME = "UTF-8"
}

private val TWITCH_FRACTIONAL_SECONDS_REGEX = Regex("\\.\\d+Z$")

private val twitchIsoUtcFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
}

private fun mapStreamNode(node: TwitchStreamNodeDto?, fallbackLanguage: String = ""): StreamInfo? {
    val broadcaster = node?.broadcaster ?: return null
    val channel = mapUserToChannel(broadcaster)?.copy(isLive = true) ?: return null
    val resolvedLanguage = broadcaster.broadcastSettings?.language?.trim()?.lowercase(Locale.ROOT)
        ?.takeIf { it.isNotEmpty() }
        ?: node.broadcasterLanguage.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
        ?: fallbackLanguage
    return StreamInfo(
        channel = channel,
        title = node.title.ifBlank { channel.displayName },
        categoryName = node.game?.name.orEmpty(),
        viewerCount = node.viewersCount,
        thumbnailUrl = node.previewImageURL.takeIf { it.isNotBlank() },
        startedAtEpochMs = parseIsoTimestampMs(node.createdAt),
        language = resolvedLanguage,
    )
}

internal fun mapUserToChannel(user: TwitchUserDto): Channel? {
    val login = user.login.trim().lowercase()
    if (login.isEmpty()) return null
    val liveStream = user.stream
    return Channel(
        id = login,
        platform = Platform.TWITCH,
        slug = login,
        displayName = user.displayName.trim().ifBlank { login },
        avatarUrl = user.profileImageURL.trim().takeIf { it.isNotEmpty() },
        previewImageUrl = liveStream?.previewImageURL?.trim()?.takeIf { it.isNotEmpty() },
        isLive = liveStream != null,
        externalUserId = user.id.trim().takeIf { it.isNotEmpty() },
        liveTitle = liveStream?.title?.trim()?.takeIf { it.isNotEmpty() },
        liveCategoryName = liveStream?.game?.name?.trim()?.takeIf { it.isNotEmpty() },
        liveViewerCount = liveStream?.viewersCount?.coerceAtLeast(0),
    )
}

internal fun parseIsoTimestampMs(rawIso: String?): Long? {
    val trimmed = rawIso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching {
        val normalized = trimmed.replace(TWITCH_FRACTIONAL_SECONDS_REGEX, "Z")
        twitchIsoUtcFormat.get()?.parse(normalized)?.time
    }.getOrNull()
}

private fun buildTwitchRaidNotice(
    channelId: String,
    id: String,
    tags: Map<String, String>,
    timestampMs: Long,
): ChatMessage? {
    val targetSlug = tags["msg-param-login"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        ?: return null
    val targetDisplay = tags["msg-param-displayName"]?.trim()?.takeIf { it.isNotEmpty() } ?: targetSlug
    val viewers = tags["msg-param-viewerCount"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
    val viewersSuffix = if (viewers > 0) " ($viewers зр.)" else ""
    return ChatMessage(
        id = id,
        platform = Platform.TWITCH,
        channelId = channelId,
        authorName = targetDisplay,
        authorColorHex = 0xFF9146FF,
        text = "🚀 Рейд: $targetDisplay$viewersSuffix",
        timestampEpochMs = timestampMs,
        isSystemHighlight = true,
        raidTargetSlug = targetSlug,
        raidTargetDisplayName = targetDisplay,
        raidViewerCount = viewers,
    )
}

private fun buildTwitchAnnouncementNotice(
    channelId: String,
    id: String,
    tags: Map<String, String>,
    remainder: String,
    timestampMs: Long,
    colorHex: Long,
    badges: List<ChatBadge>,
): ChatMessage? {
    val body = remainder.substringAfter(" USERNOTICE ", "").substringAfter(" :", "").trim()
    if (body.isEmpty()) return null
    val author = tags["display-name"]?.trim()?.takeIf { it.isNotEmpty() } ?: "Анонс"
    return ChatMessage(
        id = id,
        platform = Platform.TWITCH,
        channelId = channelId,
        authorName = author,
        authorColorHex = colorHex,
        badges = badges,
        text = body,
        timestampEpochMs = timestampMs,
        isSystemHighlight = true,
    )
}

private fun mapTwitchUserResponseToLiveStream(response: TwitchUserResponse): StreamInfo? {
    val user = response.data?.user ?: return null
    val stream = user.stream ?: return null
    val channel = mapUserToChannel(user)?.copy(isLive = true) ?: return null
    return StreamInfo(
        channel = channel,
        title = stream.title.ifBlank { channel.displayName },
        categoryName = stream.game?.name.orEmpty(),
        viewerCount = stream.viewersCount,
        thumbnailUrl = stream.previewImageURL.takeIf { it.isNotBlank() },
        startedAtEpochMs = parseIsoTimestampMs(stream.createdAt),
        language = user.broadcastSettings?.language?.trim()?.lowercase(Locale.ROOT).orEmpty(),
    )
}

internal object TwitchIrcParser {
    private val fallbackPalette = longArrayOf(
        0xFF9146FF,
        0xFF63B3ED,
        0xFF68D391,
        0xFFF6AD55,
        0xFFF687B3,
        0xFF4FD1C5,
        0xFFFC8181,
        0xFFFBD38D,
    )

    fun isPing(line: String): Boolean = line.startsWith("PING")

    fun buildPongReply(pingLine: String): String {
        val payload = pingLine.removePrefix("PING").trim().removePrefix(":").trim()
        return if (payload.isNotEmpty()) "PONG :$payload" else "PONG :tmi.twitch.tv"
    }

    fun unescapeTagValue(raw: String): String {
        if ('\\' !in raw) return raw
        val builder = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val escaped = raw[i + 1]) {
                    ':' -> builder.append(';')
                    's' -> builder.append(' ')
                    '\\' -> builder.append('\\')
                    'r' -> builder.append('\r')
                    'n' -> builder.append('\n')
                    else -> builder.append(escaped)
                }
                i += 2
            } else if (ch != '\\') {
                builder.append(ch)
                i += 1
            } else {
                i += 1
            }
        }
        return builder.toString()
    }

    fun parsePrivMsg(
        channelId: String,
        rawLine: String,
        fallbackTimestampMs: Long = System.currentTimeMillis(),
    ): ChatMessage? {
        val cleaned = rawLine.trimEnd('\r', '\n')
        val (tags, remainder) = splitTagsSection(cleaned)
        val (prefixNick, commandAndTrailing) = splitPrefixNick(remainder)
        val rawBody = extractPrivMsgBody(commandAndTrailing) ?: return null
        val isAction = rawBody.startsWith(IRC_ACTION_PREFIX) && rawBody.endsWith(IRC_ACTION_SUFFIX)
        val unwrappedBody = unwrapActionText(rawBody)
        val text = unwrappedBody.trim()
        if (text.isEmpty()) return null

        val authorName = tags["display-name"]?.takeIf { it.isNotBlank() }
            ?: prefixNick.ifBlank { "TwitchViewer" }
        val timestampMs = tags["tmi-sent-ts"]?.toLongOrNull() ?: fallbackTimestampMs
        val msgId = tags["id"]?.takeIf { it.isNotBlank() }
            ?: "ttv_${timestampMs}_${authorName.hashCode()}_${text.hashCode()}"
        val replyAuthor = tags["reply-parent-display-name"]?.trim()?.takeIf { it.isNotEmpty() }
        val replyText = tags["reply-parent-msg-body"]?.trim()?.takeIf { it.isNotEmpty() }

        return ChatMessage(
            id = msgId,
            platform = Platform.TWITCH,
            channelId = channelId,
            authorName = authorName,
            authorColorHex = parseHexColor(tags["color"]) ?: fallbackColor(authorName),
            badges = parseTwitchRoleBadges(tags["badges"]),
            text = text,
            emotes = extractNativeEmotes(tags["emotes"], unwrappedBody),
            timestampEpochMs = timestampMs,
            isAction = isAction,
            replyParentAuthor = replyAuthor,
            replyParentText = replyText,
        )
    }

    fun parseUserNotice(
        channelId: String,
        rawLine: String,
        fallbackTimestampMs: Long = System.currentTimeMillis(),
    ): ChatMessage? {
        val cleaned = rawLine.trimEnd('\r', '\n')
        val (tags, remainder) = splitTagsSection(cleaned)
        if (!remainder.contains(" USERNOTICE ")) return null
        val msgIdTag = tags["msg-id"]?.lowercase(Locale.ROOT) ?: return null
        val timestampMs = tags["tmi-sent-ts"]?.toLongOrNull() ?: fallbackTimestampMs
        val id = tags["id"]?.takeIf { it.isNotBlank() } ?: "ttv_un_${timestampMs}_${msgIdTag.hashCode()}"
        return when (msgIdTag) {
            "raid" -> buildTwitchRaidNotice(channelId, id, tags, timestampMs)
            "announcement" -> buildTwitchAnnouncementNotice(
                channelId = channelId,
                id = id,
                tags = tags,
                remainder = remainder,
                timestampMs = timestampMs,
                colorHex = parseHexColor(tags["color"]) ?: 0xFF4C9AFF,
                badges = parseTwitchRoleBadges(tags["badges"]),
            )
            else -> null
        }
    }

    private fun splitTagsSection(line: String): Pair<Map<String, String>, String> {
        if (!line.startsWith('@')) return emptyMap<String, String>() to line
        val spaceIdx = line.indexOf(' ')
        if (spaceIdx <= 1) return emptyMap<String, String>() to line
        val rawTags = line.substring(1, spaceIdx)
        val tags = LinkedHashMap<String, String>()
        rawTags.split(';').forEach { entry ->
            val eqIdx = entry.indexOf('=')
            if (eqIdx > 0) {
                val key = entry.substring(0, eqIdx)
                val value = unescapeTagValue(entry.substring(eqIdx + 1))
                tags[key] = value
            }
        }
        return tags to line.substring(spaceIdx + 1).trimStart(' ')
    }

    private fun splitPrefixNick(line: String): Pair<String, String> {
        if (!line.startsWith(':')) return "" to line
        val spaceIdx = line.indexOf(' ')
        if (spaceIdx <= 1) return "" to line
        val prefix = line.substring(1, spaceIdx)
        val nick = prefix.substringBefore('!')
        return nick to line.substring(spaceIdx + 1).trimStart(' ')
    }

    internal fun extractNativeEmotes(emotesTag: String?, messageText: String): List<Emote> {
        if (emotesTag.isNullOrBlank() || messageText.isEmpty()) return emptyList()
        val totalCodePoints = messageText.codePointCount(0, messageText.length)
        val discovered = LinkedHashMap<String, Emote>()
        emotesTag.split('/').forEach { spec ->
            val colonIdx = spec.indexOf(':')
            if (colonIdx > 0) {
                val emoteId = spec.substring(0, colonIdx).trim()
                val firstRange = spec.substring(colonIdx + 1).substringBefore(',')
                val code = sliceCodePointsInclusive(messageText, totalCodePoints, firstRange)
                if (emoteId.isNotEmpty() && !code.isNullOrBlank() && code !in discovered) {
                    discovered[code] = Emote(
                        id = emoteId,
                        code = code,
                        provider = EmoteProvider.NATIVE,
                        imageUrl = "https://static-cdn.jtvnw.net/emoticons/v2/$emoteId/default/dark/2.0",
                    )
                }
            }
        }
        return discovered.values.toList()
    }

    private fun fallbackColor(name: String): Long {
        val index = name.hashCode().mod(fallbackPalette.size)
        return fallbackPalette[index]
    }
}

private const val IRC_ACTION_PREFIX = "\u0001ACTION "
private const val IRC_ACTION_SUFFIX = "\u0001"
private const val IRC_HEX_RGB_LENGTH = 6

private fun extractPrivMsgBody(commandPart: String): String? {
    if (!commandPart.startsWith("PRIVMSG ")) return null
    val afterCmd = commandPart.substring("PRIVMSG ".length)
    val colonIdx = afterCmd.indexOf(" :")
    return if (colonIdx >= 0) afterCmd.substring(colonIdx + 2) else null
}

private fun unwrapActionText(rawBody: String): String {
    val isAction = rawBody.startsWith(IRC_ACTION_PREFIX) && rawBody.endsWith(IRC_ACTION_SUFFIX)
    return if (isAction) {
        rawBody.substring(IRC_ACTION_PREFIX.length, rawBody.length - 1)
    } else {
        rawBody
    }
}

private fun sliceCodePointsInclusive(text: String, totalCodePoints: Int, rangeSpec: String): String? {
    val parts = rangeSpec.split('-', limit = 2)
    val startCp = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val endCp = parts.getOrNull(1)?.toIntOrNull() ?: return null
    return if (startCp >= 0 && endCp in startCp until totalCodePoints) {
        val startChar = text.offsetByCodePoints(0, startCp)
        val endChar = text.offsetByCodePoints(startChar, endCp - startCp + 1)
        text.substring(startChar, endChar)
    } else {
        null
    }
}

private fun parseHexColor(rawColor: String?): Long? {
    val cleaned = rawColor?.trim()?.removePrefix("#")
    val rgb = if (cleaned != null && cleaned.length == IRC_HEX_RGB_LENGTH) {
        cleaned.toLongOrNull(radix = 16)
    } else {
        null
    }
    return rgb?.let { 0xFF000000L or it }
}

private val TWITCH_ROLE_BADGE_MAP: Map<String, Pair<String, String>> = mapOf(
    "broadcaster" to ("broadcaster" to "STR"),
    "moderator" to ("moderator" to "MOD"),
    "vip" to ("vip" to "VIP"),
    "founder" to ("subscriber" to "SUB"),
    "subscriber" to ("subscriber" to "SUB"),
)

private fun parseTwitchRoleBadges(rawBadges: String?): List<ChatBadge> {
    if (rawBadges.isNullOrBlank()) return emptyList()
    val seen = LinkedHashSet<String>()
    return rawBadges.split(',').mapNotNull { entry ->
        val name = entry.substringBefore('/').trim().lowercase(Locale.ROOT)
        val mapped = TWITCH_ROLE_BADGE_MAP[name] ?: return@mapNotNull null
        if (seen.add(mapped.first)) {
            ChatBadge(id = mapped.first, title = mapped.second, imageUrl = "")
        } else {
            null
        }
    }
}
