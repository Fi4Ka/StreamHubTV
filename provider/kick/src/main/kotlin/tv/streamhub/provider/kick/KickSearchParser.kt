package tv.streamhub.provider.kick

import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.network.NetworkClientFactory

internal object KickSearchParser {
    private val json: Json = NetworkClientFactory.defaultJson

    fun parseSearchChannels(rawJson: String): List<Channel> {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        val array = extractSearchArray(root) ?: return emptyList()
        return array.mapNotNull { el -> (el as? JsonObject)?.let(::mapSearchChannelObject) }
    }

    fun mergeSearchResults(
        direct: Channel?,
        searchApi: List<Channel>,
        catalog: List<Channel>,
        limit: Int,
    ): List<Channel> {
        val merged = LinkedHashMap<String, Channel>()
        direct?.let { merged[it.canonicalId] = it }
        searchApi.forEach { ch ->
            if (ch.canonicalId !in merged) {
                merged[ch.canonicalId] = ch
            }
        }
        catalog.forEach { catalogCh ->
            val existing = merged[catalogCh.canonicalId]
            if (existing == null) {
                merged[catalogCh.canonicalId] = catalogCh
            } else if (catalogCh.isLive && existing.liveTitle == null) {
                merged[catalogCh.canonicalId] = enrichWithCatalogLiveInfo(existing, catalogCh)
            }
        }
        return merged.values.take(limit)
    }
}

private data class KickSearchLiveFields(
    val isLive: Boolean,
    val liveTitle: String?,
    val liveCategoryName: String?,
    val liveViewerCount: Int?,
    val previewUrl: String?,
)

private fun enrichWithCatalogLiveInfo(existing: Channel, catalogCh: Channel): Channel = existing.copy(
    isLive = true,
    previewImageUrl = existing.previewImageUrl ?: catalogCh.previewImageUrl,
    liveTitle = catalogCh.liveTitle,
    liveCategoryName = existing.liveCategoryName ?: catalogCh.liveCategoryName,
    liveViewerCount = existing.liveViewerCount ?: catalogCh.liveViewerCount,
)

private fun extractSearchArray(root: JsonElement): JsonArray? = when (root) {
    is JsonArray -> root
    is JsonObject -> {
        (root["channels"] as? JsonArray)
            ?: ((root["channels"] as? JsonObject)?.get("data") as? JsonArray)
            ?: (root["data"] as? JsonArray)
            ?: ((root["data"] as? JsonObject)?.get("channels") as? JsonArray)
    }
    else -> null
}

private fun mapSearchChannelObject(obj: JsonObject): Channel? {
    val userObj = obj["user"] as? JsonObject
    val nestedChannel = obj["channel"] as? JsonObject
    val rawSlug = resolveRawSearchSlug(obj, nestedChannel, userObj) ?: return null
    val slug = rawSlug.lowercase(Locale.ROOT)
    val live = resolveSearchLiveFields(obj)
    return Channel(
        id = slug,
        platform = Platform.KICK,
        slug = slug,
        displayName = resolveSearchDisplayName(obj, userObj, rawSlug),
        avatarUrl = resolveSearchAvatarUrl(obj, userObj),
        previewImageUrl = live.previewUrl,
        isLive = live.isLive,
        externalUserId = resolveSearchExternalId(obj, nestedChannel, userObj),
        liveTitle = live.liveTitle,
        liveCategoryName = live.liveCategoryName,
        liveViewerCount = live.liveViewerCount,
    )
}

private fun resolveRawSearchSlug(
    obj: JsonObject,
    nestedChannel: JsonObject?,
    userObj: JsonObject?,
): String? = listOfNotNull(
    obj.searchStr("slug"),
    obj.searchStr("channel_slug"),
    nestedChannel?.searchStr("slug"),
    userObj?.searchStr("slug"),
).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }

private fun resolveSearchDisplayName(
    obj: JsonObject,
    userObj: JsonObject?,
    fallbackSlug: String,
): String = listOfNotNull(
    userObj?.searchStr("username"),
    userObj?.searchStr("name"),
    obj.searchStr("user_username"),
    obj.searchStr("username"),
    fallbackSlug,
).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) } ?: fallbackSlug

private fun resolveSearchAvatarUrl(obj: JsonObject, userObj: JsonObject?): String? = listOfNotNull(
    userObj?.searchStr("profile_pic"),
    userObj?.searchStr("profilePic"),
    obj.searchStr("profile_pic"),
    extractKickThumbnailUrl(obj["profile_pic"]),
).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }

private fun resolveSearchExternalId(
    obj: JsonObject,
    nestedChannel: JsonObject?,
    userObj: JsonObject?,
): String? = listOfNotNull(
    obj.searchLong("user_id"),
    obj.searchLong("broadcaster_user_id"),
    nestedChannel?.searchLong("user_id"),
    userObj?.searchLong("id"),
).firstOrNull { it > 0L }?.toString()

private fun resolveSearchLiveFields(obj: JsonObject): KickSearchLiveFields {
    val livestream = (obj["livestream"] as? JsonObject) ?: (obj["stream"] as? JsonObject)
    val isLive = (livestream?.searchBool("is_live") ?: (livestream != null)) ||
        (obj.searchBool("is_live") == true)
    val preview = extractKickThumbnailUrl(livestream?.get("thumbnail"))
        ?: extractKickThumbnailUrl(obj["thumbnail"])
    if (!isLive) {
        return KickSearchLiveFields(
            isLive = false,
            liveTitle = null,
            liveCategoryName = null,
            liveViewerCount = null,
            previewUrl = preview,
        )
    }
    val title = listOfNotNull(
        livestream?.searchStr("session_title"),
        livestream?.searchStr("stream_title"),
        obj.searchStr("stream_title"),
    ).firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }
    val firstCat = (livestream?.get("categories") as? JsonArray)?.firstOrNull() as? JsonObject
        ?: (livestream?.get("category") as? JsonObject)
    val category = listOfNotNull(firstCat?.searchStr("name"), obj.searchStr("category_name"))
        .firstNotNullOfOrNull { it.trim().takeIf(String::isNotEmpty) }
    val viewers = listOfNotNull(
        livestream?.searchInt("viewer_count"),
        livestream?.searchInt("viewers"),
        obj.searchInt("viewer_count"),
    ).firstOrNull()?.coerceAtLeast(0)
    return KickSearchLiveFields(
        isLive = true,
        liveTitle = title,
        liveCategoryName = category,
        liveViewerCount = viewers,
        previewUrl = preview,
    )
}

private fun JsonObject.searchStr(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.searchInt(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.searchLong(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.searchBool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
