package tv.streamhub.core.domain.model

import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
enum class Platform(
    val displayName: String,
    val shortBadge: String,
    val accentColorHex: Long,
) {
    VK_VIDEO(
        displayName = "VK Видео Live",
        shortBadge = "VK",
        accentColorHex = 0xFF0077FF,
    ),
    TWITCH(
        displayName = "Twitch",
        shortBadge = "TTV",
        accentColorHex = 0xFF9146FF,
    ),
    KICK(
        displayName = "Kick",
        shortBadge = "KICK",
        accentColorHex = 0xFF53FC18,
    ),
}

fun canonicalChannelKey(platform: Platform, slugOrId: String): String =
    "${platform.name}:${slugOrId.trim().lowercase()}"

@Serializable
data class Channel(
    val id: String,
    val platform: Platform,
    val slug: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val previewImageUrl: String? = null,
    val isLive: Boolean = false,
    val externalUserId: String? = null,
    val liveTitle: String? = null,
    val liveCategoryName: String? = null,
    val liveViewerCount: Int? = null,
) {
    val canonicalId: String
        get() = slug.ifBlank { id }.trim().lowercase()

    val compositeKey: String
        get() = canonicalChannelKey(platform, canonicalId)
}

@Serializable
enum class StreamLanguageFilter(
    val label: String,
    val isoCode: String?,
) {
    ALL("Все языки", null),
    RU("RU", "ru"),
    EN("EN", "en"),
}

object StreamCategoryMatcher {
    private val WHITESPACE_REGEX = Regex("\\s+")

    private val aliasToCanonical: Map<String, String> = mapOf(
        "counter-strike" to "counter-strike",
        "counter-strike 2" to "counter-strike",
        "counter-strike: global offensive" to "counter-strike",
        "cs2" to "counter-strike",
        "cs:go" to "counter-strike",
        "кс 2" to "counter-strike",
        "кс2" to "counter-strike",
        "grand theft auto v" to "grand theft auto v",
        "grand theft auto 5" to "grand theft auto v",
        "gta v" to "grand theft auto v",
        "gta 5" to "grand theft auto v",
        "gta rp" to "grand theft auto v",
        "just chatting" to "just chatting",
        "общение" to "just chatting",
        "разговоры" to "just chatting",
        "irl" to "just chatting",
        "dota 2" to "dota 2",
        "дота 2" to "dota 2",
        "world of tanks" to "world of tanks",
        "мир танков" to "world of tanks",
        "escape from tarkov" to "escape from tarkov",
        "побег из таркова" to "escape from tarkov",
        "тарков" to "escape from tarkov",
        "eft" to "escape from tarkov",
        "league of legends" to "league of legends",
        "лига легенд" to "league of legends",
        "lol" to "league of legends",
        "minecraft" to "minecraft",
        "майнкрафт" to "minecraft",
        "pubg" to "pubg: battlegrounds",
        "pubg: battlegrounds" to "pubg: battlegrounds",
        "playerunknown's battlegrounds" to "pubg: battlegrounds",
        "пабг" to "pubg: battlegrounds",
        "valorant" to "valorant",
        "валорант" to "valorant",
        "apex legends" to "apex legends",
        "апекс" to "apex legends",
        "rust" to "rust",
        "раст" to "rust",
        "path of exile 2" to "path of exile 2",
        "poe 2" to "path of exile 2",
        "poe2" to "path of exile 2",
        "deadlock" to "deadlock",
        "дедлок" to "deadlock",
        "world of warcraft" to "world of warcraft",
        "wow" to "world of warcraft",
        "hearthstone" to "hearthstone",
        "хартстоун" to "hearthstone",
        "fortnite" to "fortnite",
        "фортнайт" to "fortnite",
        "ea sports fc 25" to "ea sports fc 25",
        "fc 25" to "ea sports fc 25",
        "fc25" to "ea sports fc 25",
        "fifa 25" to "ea sports fc 25",
        "s.t.a.l.k.e.r. 2" to "s.t.a.l.k.e.r. 2",
        "s.t.a.l.k.e.r. 2: heart of chornobyl" to "s.t.a.l.k.e.r. 2",
        "stalker 2" to "s.t.a.l.k.e.r. 2",
        "сталкер 2" to "s.t.a.l.k.e.r. 2",
    )

    private val canonicalDisplayNames: Map<String, String> = mapOf(
        "counter-strike" to "Counter-Strike 2",
        "grand theft auto v" to "Grand Theft Auto V",
        "just chatting" to "Just Chatting",
        "dota 2" to "Dota 2",
        "world of tanks" to "World of Tanks",
        "escape from tarkov" to "Escape from Tarkov",
        "league of legends" to "League of Legends",
        "minecraft" to "Minecraft",
        "pubg: battlegrounds" to "PUBG: Battlegrounds",
        "valorant" to "Valorant",
        "apex legends" to "Apex Legends",
        "rust" to "Rust",
        "path of exile 2" to "Path of Exile 2",
        "deadlock" to "Deadlock",
        "world of warcraft" to "World of Warcraft",
        "hearthstone" to "Hearthstone",
        "fortnite" to "Fortnite",
        "ea sports fc 25" to "EA Sports FC 25",
        "s.t.a.l.k.e.r. 2" to "S.T.A.L.K.E.R. 2",
    )

    fun canonicalKey(raw: String): String {
        val normalized = raw.trim().replace(WHITESPACE_REGEX, " ").lowercase(Locale.ROOT)
        return aliasToCanonical[normalized] ?: normalized
    }

    fun displayLabel(raw: String): String {
        val trimmed = raw.trim().replace(WHITESPACE_REGEX, " ")
        val key = canonicalKey(trimmed)
        if (key.isEmpty()) return ""
        return canonicalDisplayNames[key] ?: normalizeAllCapsDisplayName(trimmed)
    }

    fun matches(streamCategory: String, selectedCategory: String): Boolean {
        val streamKey = canonicalKey(streamCategory)
        val targetKey = canonicalKey(selectedCategory)
        if (streamKey.isEmpty() || targetKey.isEmpty()) return false
        return streamKey == targetKey || streamKey.contains(targetKey) || targetKey.contains(streamKey)
    }

    private fun normalizeAllCapsDisplayName(trimmed: String): String {
        val hasLetter = trimmed.any { it.isLetter() }
        val hasLower = trimmed.any { it.isLowerCase() }
        if (!hasLetter || hasLower || trimmed.length <= 3) return trimmed
        return trimmed.split(' ').joinToString(" ") { word ->
            val letterCount = word.count { it.isLetter() }
            if (letterCount >= 4 && !word.contains('.')) {
                val lowerWord = word.lowercase(Locale.ROOT)
                lowerWord.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            } else {
                word
            }
        }
    }
}

@Serializable
data class CategoryInfo(
    val id: String,
    val name: String,
    val displayName: String = name,
    val coverUrl: String? = null,
    val viewerCount: Int = 0,
    val platforms: Set<Platform> = emptySet(),
)

@Serializable
data class StreamPage(
    val streams: List<StreamInfo>,
    val nextCursor: String? = null,
)

@Serializable
data class CategoryPage(
    val categories: List<CategoryInfo>,
    val nextCursor: String? = null,
)

@Serializable
data class StreamInfo(
    val channel: Channel,
    val title: String,
    val categoryName: String = "",
    val viewerCount: Int = 0,
    val thumbnailUrl: String? = null,
    val startedAtEpochMs: Long? = null,
    val language: String = "",
)

@Serializable
enum class StreamProtocol {
    HLS,
    DASH,
    MP4,
}

@Serializable
data class PlaybackSource(
    val url: String,
    val protocol: StreamProtocol,
    val qualityLabel: String,
    val bitrateKbps: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val isLowLatency: Boolean = false,
    val isUserRelay: Boolean = false,
    val authStatusNote: String? = null,
)

@Serializable
enum class EmoteProvider {
    NATIVE,
    SEVENTV,
    BTTV,
    FFZ,
}

@Serializable
data class Emote(
    val id: String,
    val code: String,
    val provider: EmoteProvider,
    val imageUrl: String,
    val isAnimated: Boolean = false,
    val isZeroWidth: Boolean = false,
    val aspectRatio: Float = 1f,
    val staticImageUrl: String? = null,
)

@Serializable
data class ChatBadge(
    val id: String,
    val title: String,
    val imageUrl: String,
)

@Serializable
data class ChatMessage(
    val id: String,
    val platform: Platform,
    val channelId: String,
    val authorName: String,
    val authorColorHex: Long = 0xFFFFFFFF,
    val badges: List<ChatBadge> = emptyList(),
    val text: String,
    val emotes: List<Emote> = emptyList(),
    val timestampEpochMs: Long,
    val isAction: Boolean = false,
    val replyParentAuthor: String? = null,
    val replyParentText: String? = null,
    val isSystemHighlight: Boolean = false,
    val raidTargetSlug: String? = null,
    val raidTargetDisplayName: String? = null,
    val raidViewerCount: Int? = null,
)

@Serializable
data class FavoriteChannel(
    val platform: Platform,
    val channelId: String,
    val slug: String,
    val displayName: String,
    val avatarUrl: String? = null,
    val addedAtEpochMs: Long = 0L,
    val externalUserId: String? = null,
) {
    val canonicalId: String
        get() = slug.ifBlank { channelId }.trim().lowercase()

    val compositeKey: String
        get() = canonicalChannelKey(platform, canonicalId)

    fun toChannel(isLive: Boolean = false): Channel = Channel(
        id = canonicalId,
        platform = platform,
        slug = slug.ifBlank { channelId }.trim(),
        displayName = displayName,
        avatarUrl = avatarUrl,
        isLive = isLive,
        externalUserId = externalUserId,
    )
}

@Serializable
data class WatchHistoryEntry(
    val platform: Platform,
    val channelId: String,
    val slug: String,
    val displayName: String,
    val title: String = "",
    val categoryName: String = "",
    val avatarUrl: String? = null,
    val lastWatchedAtEpochMs: Long = 0L,
    val externalUserId: String? = null,
) {
    val canonicalId: String
        get() = slug.ifBlank { channelId }.trim().lowercase()

    val compositeKey: String
        get() = canonicalChannelKey(platform, canonicalId)

    fun toChannel(): Channel = Channel(
        id = canonicalId,
        platform = platform,
        slug = slug.ifBlank { channelId }.trim(),
        displayName = displayName,
        avatarUrl = avatarUrl,
        isLive = true,
        externalUserId = externalUserId,
    )
}
