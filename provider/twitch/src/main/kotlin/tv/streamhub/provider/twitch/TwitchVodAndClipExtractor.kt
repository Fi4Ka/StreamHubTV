package tv.streamhub.provider.twitch

import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatBadge
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.ClipInfo
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmoteProvider
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.domain.model.VodChatChunk
import tv.streamhub.core.domain.model.VodChatMessage
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.network.NetworkClientFactory

internal object TwitchVodAndClipExtractor {
    private val json: Json = NetworkClientFactory.defaultJson

    private const val CHANNEL_VODS_GQL = """
        query(${'$'}login: String!, ${'$'}limit: Int!) {
          user(login: ${'$'}login) {
            videos(first: ${'$'}limit, type: ARCHIVE, sort: TIME) {
              edges {
                node {
                  id title lengthSeconds viewCount createdAt
                  previewThumbnailURL(width: 640, height: 360)
                  game { name }
                }
              }
            }
          }
        }
    """

    private const val VOD_TOKEN_GQL = """
        query(${'$'}vodId: ID!) {
          videoPlaybackAccessToken(
            id: ${'$'}vodId,
            params: { platform: "web", playerBackend: "mediaplayer", playerType: "site" }
          ) { value signature }
        }
    """

    private const val VOD_COMMENTS_BY_OFFSET_GQL = """
        query(${'$'}vodId: ID!, ${'$'}offset: Int!) {
          video(id: ${'$'}vodId) {
            comments(contentOffsetSeconds: ${'$'}offset) {
              edges {
                cursor
                node {
                  id contentOffsetSeconds
                  commenter { displayName }
                  message {
                    userColor
                    userBadges { setID }
                    fragments { text emoticon { emoticonID } }
                  }
                }
              }
              pageInfo { hasNextPage }
            }
          }
        }
    """

    private const val VOD_COMMENTS_BY_CURSOR_GQL = """
        query(${'$'}vodId: ID!, ${'$'}cursor: Cursor!) {
          video(id: ${'$'}vodId) {
            comments(after: ${'$'}cursor) {
              edges {
                cursor
                node {
                  id contentOffsetSeconds
                  commenter { displayName }
                  message {
                    userColor
                    userBadges { setID }
                    fragments { text emoticon { emoticonID } }
                  }
                }
              }
              pageInfo { hasNextPage }
            }
          }
        }
    """

    private const val CHANNEL_CLIPS_GQL = """
        query(${'$'}login: String!, ${'$'}limit: Int!) {
          user(login: ${'$'}login) {
            clips(first: ${'$'}limit, criteria: { period: LAST_30_DAYS }) {
              edges {
                node {
                  id slug title viewCount durationSeconds createdAt
                  thumbnailURL
                  curator { displayName }
                  videoQualities { sourceURL quality frameRate }
                  playbackAccessToken(params: { platform: "web", playerType: "site" }) {
                    signature value
                  }
                }
              }
            }
          }
        }
    """

    fun buildChannelVodsBody(login: String, limit: Int): String = json.encodeToString(
        TwitchGqlRequest(
            query = CHANNEL_VODS_GQL.trimIndent(),
            variables = mapOf("login" to JsonPrimitive(login), "limit" to JsonPrimitive(limit)),
        ),
    )

    fun buildVodPlaybackTokenBody(vodId: String): String = json.encodeToString(
        TwitchGqlRequest(
            query = VOD_TOKEN_GQL.trimIndent(),
            variables = mapOf("vodId" to JsonPrimitive(vodId)),
        ),
    )

    fun buildVodChatChunkBody(vodId: String, offsetSeconds: Long, cursor: String?): String {
        val cleanCursor = cursor?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanCursor != null) {
            json.encodeToString(
                TwitchGqlRequest(
                    query = VOD_COMMENTS_BY_CURSOR_GQL.trimIndent(),
                    variables = mapOf("vodId" to JsonPrimitive(vodId), "cursor" to JsonPrimitive(cleanCursor)),
                ),
            )
        } else {
            json.encodeToString(
                TwitchGqlRequest(
                    query = VOD_COMMENTS_BY_OFFSET_GQL.trimIndent(),
                    variables = mapOf(
                        "vodId" to JsonPrimitive(vodId),
                        "offset" to JsonPrimitive(offsetSeconds.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()),
                    ),
                ),
            )
        }
    }

    fun buildChannelClipsBody(login: String, limit: Int): String = json.encodeToString(
        TwitchGqlRequest(
            query = CHANNEL_CLIPS_GQL.trimIndent(),
            variables = mapOf("login" to JsonPrimitive(login), "limit" to JsonPrimitive(limit)),
        ),
    )

    fun parseChannelVods(channel: Channel, rawJson: String): List<VodInfo> {
        val root = parseJsonObjectOrNull(rawJson) ?: return emptyList()
        val edges = root.obj("data")?.obj("user")?.obj("videos")?.arr("edges") ?: return emptyList()
        return edges.mapNotNull { edge ->
            val node = (edge as? JsonObject)?.obj("node") ?: return@mapNotNull null
            val id = node.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            VodInfo(
                id = id,
                platform = Platform.TWITCH,
                channel = channel,
                title = node.str("title").orEmpty().ifBlank { "Запись стрима" },
                categoryName = node.obj("game")?.str("name").orEmpty(),
                thumbnailUrl = normalizeTwitchThumb(node.str("previewThumbnailURL")),
                durationSec = node.long("lengthSeconds") ?: 0L,
                viewCount = node.int("viewCount") ?: 0,
                createdAtLabel = node.str("createdAt").orEmpty().take(10),
            )
        }
    }

    fun buildVodMasterPlaylistUrl(
        vodId: String,
        tokenValue: String,
        signature: String,
        randomNonce: Int,
        usherBaseUrl: String = TwitchProvider.DEFAULT_USHER_BASE_URL,
        supportedCodecs: String = TwitchParsers.DEFAULT_SUPPORTED_CODECS,
    ): String {
        val encodedToken = URLEncoder.encode(tokenValue, "UTF-8")
        val encodedSig = URLEncoder.encode(signature, "UTF-8")
        val cleanCodecs = supportedCodecs.trim().ifEmpty { TwitchParsers.DEFAULT_SUPPORTED_CODECS }
        val encodedCodecs = URLEncoder.encode(cleanCodecs, "UTF-8").replace("%2C", ",")
        return "${usherBaseUrl.trimEnd('/')}/vod/$vodId.m3u8" +
            "?allow_source=true&allow_audio_only=true&supported_codecs=$encodedCodecs" +
            "&platform=web&player=twitchweb&p=$randomNonce&sig=$encodedSig&token=$encodedToken"
    }

    fun parseVodPlaybackSource(
        vodId: String,
        rawJson: String,
        randomNonce: Int,
        usherBaseUrl: String,
        supportedCodecs: String = TwitchParsers.DEFAULT_SUPPORTED_CODECS,
    ): PlaybackSource? {
        val tokenObj = parseJsonObjectOrNull(rawJson)?.obj("data")?.obj("videoPlaybackAccessToken")
        val value = tokenObj?.str("value")?.takeIf { it.isNotBlank() }
        val sig = tokenObj?.str("signature")?.takeIf { it.isNotBlank() }
        if (value == null || sig == null) return null
        val url = buildVodMasterPlaylistUrl(
            vodId = vodId,
            tokenValue = value,
            signature = sig,
            randomNonce = randomNonce,
            usherBaseUrl = usherBaseUrl,
            supportedCodecs = supportedCodecs,
        )
        return PlaybackSource(
            url = url,
            protocol = StreamProtocol.HLS,
            qualityLabel = "Twitch VOD HLS",
            headers = TWITCH_PLAYBACK_HEADERS,
            isLowLatency = false,
        )
    }

    fun parseVodChatChunk(vod: VodInfo, rawJson: String): VodChatChunk {
        val root = parseJsonObjectOrNull(rawJson) ?: return VodChatChunk(emptyList())
        val commentsObj = root.obj("data")?.obj("video")?.obj("comments") ?: return VodChatChunk(emptyList())
        val edges = commentsObj.arr("edges") ?: return VodChatChunk(emptyList())
        val hasNext = commentsObj.obj("pageInfo")?.get("hasNextPage")?.jsonPrimitive?.contentOrNull == "true"
        var lastCursor: String? = null
        val items = edges.mapNotNull { edgeEl ->
            val edge = edgeEl as? JsonObject ?: return@mapNotNull null
            edge.str("cursor")?.takeIf { it.isNotBlank() }?.let { lastCursor = it }
            parseVodCommentNode(vod, edge.obj("node"))
        }
        return VodChatChunk(
            messages = items.sortedBy { it.offsetSeconds },
            nextCursor = if (hasNext) lastCursor else null,
        )
    }

    fun parseChannelClips(channel: Channel, rawJson: String): List<ClipInfo> =
        TwitchClipPlaybackExtractor.parseChannelClipsWithSources(channel, rawJson).first

    fun resolveClipPlaybackSources(node: JsonObject): List<PlaybackSource> =
        TwitchClipPlaybackExtractor.resolveClipPlaybackSources(node)
}

internal object TwitchClipPlaybackExtractor {
    private const val CLIP_PLAYBACK_GQL = """
        query(${'$'}slug: ID!) {
          clip(slug: ${'$'}slug) {
            id slug
            videoQualities { sourceURL quality frameRate }
            playbackAccessToken(params: { platform: "web", playerType: "site" }) {
              signature value
            }
          }
        }
    """

    fun buildClipPlaybackBody(slug: String): String = extractorJson.encodeToString(
        TwitchGqlRequest(
            query = CLIP_PLAYBACK_GQL.trimIndent(),
            variables = mapOf("slug" to JsonPrimitive(slug)),
        ),
    )

    fun parseChannelClipsWithSources(
        channel: Channel,
        rawJson: String,
    ): Pair<List<ClipInfo>, Map<String, List<PlaybackSource>>> {
        val root = parseJsonObjectOrNull(rawJson) ?: return emptyList<ClipInfo>() to emptyMap()
        val edges = root.obj("data")?.obj("user")?.obj("clips")?.arr("edges")
            ?: return emptyList<ClipInfo>() to emptyMap()
        val sourcesByClipId = LinkedHashMap<String, List<PlaybackSource>>()
        val clips = edges.mapNotNull { edgeEl ->
            val node = (edgeEl as? JsonObject)?.obj("node") ?: return@mapNotNull null
            val id = node.str("slug") ?: node.str("id") ?: return@mapNotNull null
            val sources = resolveClipPlaybackSources(node)
            val bestUrl = sources.firstOrNull()?.url ?: return@mapNotNull null
            sourcesByClipId[id] = sources
            ClipInfo(
                id = id,
                platform = Platform.TWITCH,
                channel = channel,
                title = node.str("title").orEmpty().ifBlank { "Клип" },
                creatorName = node.obj("curator")?.str("displayName").orEmpty(),
                thumbnailUrl = node.str("thumbnailURL"),
                durationSec = node.int("durationSeconds") ?: 0,
                viewCount = node.int("viewCount") ?: 0,
                createdAtLabel = node.str("createdAt").orEmpty().take(10),
                playbackUrl = bestUrl,
            )
        }
        return clips to sourcesByClipId
    }

    fun parseClipPlaybackSources(rawJson: String): List<PlaybackSource> {
        val clipNode = parseJsonObjectOrNull(rawJson)?.obj("data")?.obj("clip") ?: return emptyList()
        return resolveClipPlaybackSources(clipNode)
    }

    fun resolveClipPlaybackSources(node: JsonObject): List<PlaybackSource> {
        val tokenObj = node.obj("playbackAccessToken")
        val sig = tokenObj?.str("signature")?.takeIf { it.isNotBlank() }
        val token = tokenObj?.str("value")?.takeIf { it.isNotBlank() }
        val candidates = node.arr("videoQualities")?.mapNotNull { el ->
            parseClipQualityCandidate(el as? JsonObject, sig = sig, token = token)
        }.orEmpty()
        return candidates
            .sortedWith(
                compareByDescending<ClipQualityCandidate> { it.height }
                    .thenByDescending { it.fps },
            )
            .distinctBy { it.signedUrl }
            .map { candidate ->
                val protocol = if (candidate.rawUrl.contains(".m3u8", ignoreCase = true)) {
                    StreamProtocol.HLS
                } else {
                    StreamProtocol.MP4
                }
                PlaybackSource(
                    url = candidate.signedUrl,
                    protocol = protocol,
                    qualityLabel = candidate.label,
                    headers = TWITCH_PLAYBACK_HEADERS,
                    isLowLatency = false,
                )
            }
    }

    fun resolveSignedClipUrl(node: JsonObject): String? =
        resolveClipPlaybackSources(node).firstOrNull()?.url
}

private val extractorJson: Json = NetworkClientFactory.defaultJson

private fun parseJsonObjectOrNull(raw: String): JsonObject? =
    runCatching { extractorJson.parseToJsonElement(raw).jsonObject }.getOrNull()

private data class ClipQualityCandidate(
    val rawUrl: String,
    val signedUrl: String,
    val height: Int,
    val fps: Int,
    val label: String,
)

private val TWITCH_PLAYBACK_HEADERS = mapOf(
    "Referer" to "https://www.twitch.tv/",
    "Origin" to "https://www.twitch.tv",
)

private fun parseClipQualityCandidate(
    qualityObj: JsonObject?,
    sig: String?,
    token: String?,
): ClipQualityCandidate? {
    val sourceUrl = qualityObj?.str("sourceURL")?.trim()?.takeIf { it.startsWith("https://") } ?: return null
    val rawQuality = qualityObj.str("quality")?.trim().orEmpty()
    val height = rawQuality.filter(Char::isDigit).toIntOrNull() ?: 0
    val fps = qualityObj.double("frameRate")?.roundToInt()?.coerceAtLeast(0) ?: 0
    val label = when {
        height > 0 && fps >= 50 -> "${height}p$fps"
        height > 0 -> "${height}p"
        rawQuality.isNotEmpty() -> rawQuality
        else -> "Clip MP4"
    }
    val signedUrl = if (sig != null && token != null) {
        val sep = if ('?' in sourceUrl) "&" else "?"
        "$sourceUrl${sep}sig=${URLEncoder.encode(sig, "UTF-8")}&token=${URLEncoder.encode(token, "UTF-8")}"
    } else {
        sourceUrl
    }
    return ClipQualityCandidate(
        rawUrl = sourceUrl,
        signedUrl = signedUrl,
        height = height,
        fps = fps,
        label = label,
    )
}

private fun parseVodCommentNode(vod: VodInfo, node: JsonObject?): VodChatMessage? {
    val id = node?.str("id")?.takeIf { it.isNotBlank() }
    val offsetSec = node?.long("contentOffsetSeconds")
    val msgObj = node?.obj("message")
    val fragments = msgObj?.arr("fragments")
    val discoveredEmotes = LinkedHashMap<String, Emote>()
    val textBuilder = StringBuilder()
    fragments?.forEach { fragEl ->
        val fragObj = fragEl as? JsonObject ?: return@forEach
        val rawPart = fragObj.str("text").orEmpty()
        textBuilder.append(rawPart)
        val code = rawPart.trim()
        val emoteId = fragObj.obj("emoticon")?.str("emoticonID")?.trim().orEmpty()
        if (code.isNotEmpty() && emoteId.isNotEmpty() && code !in discoveredEmotes) {
            discoveredEmotes[code] = Emote(
                id = emoteId,
                code = code,
                provider = EmoteProvider.NATIVE,
                imageUrl = "https://static-cdn.jtvnw.net/emoticons/v2/$emoteId/default/dark/2.0",
            )
        }
    }
    val text = textBuilder.toString().trim()
    if (id == null || offsetSec == null || text.isEmpty()) return null
    val author = node.obj("commenter")?.str("displayName")?.takeIf { it.isNotBlank() } ?: "Зритель"
    val colorHex = parseHexColor(msgObj?.str("userColor"))
    val badges = msgObj?.arr("userBadges")?.mapNotNull { badgeEl ->
        val setId = (badgeEl as? JsonObject)?.str("setID")?.lowercase(Locale.ROOT) ?: return@mapNotNull null
        mapSimpleBadge(setId)
    }.orEmpty()
    return VodChatMessage(
        offsetSeconds = offsetSec.coerceAtLeast(0L),
        message = ChatMessage(
            id = "vod_${vod.id}_$id",
            platform = Platform.TWITCH,
            channelId = vod.channel.canonicalId,
            authorName = author,
            authorColorHex = colorHex,
            badges = badges,
            text = text,
            emotes = discoveredEmotes.values.toList(),
            timestampEpochMs = offsetSec * 1_000L,
        ),
    )
}

private fun normalizeTwitchThumb(url: String?): String? =
    url?.replace("%{width}", "640")?.replace("%{height}", "360")

private fun parseHexColor(raw: String?): Long {
    val hex = raw?.trim()?.removePrefix("#") ?: return 0xFFB8A9FF
    return if (hex.length == 6) {
        runCatching { 0xFF000000L or hex.toLong(16) }.getOrDefault(0xFFB8A9FF)
    } else {
        0xFFB8A9FF
    }
}

private fun mapSimpleBadge(setId: String): ChatBadge? = when (setId) {
    "broadcaster" -> ChatBadge("broadcaster", "HOST", "")
    "moderator" -> ChatBadge("moderator", "MOD", "")
    "vip" -> ChatBadge("vip", "VIP", "")
    "subscriber", "founder" -> ChatBadge("subscriber", "SUB", "")
    else -> null
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.arr(key: String): JsonArray? = this[key] as? JsonArray
private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
