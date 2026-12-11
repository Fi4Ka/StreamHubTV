package tv.streamhub.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class FamilyProfile(
    val id: String,
    val name: String,
    val badge: String,
    val isKidSafe: Boolean = false,
    val hideChat: Boolean = false,
    val blockedCategories: List<String> = emptyList(),
)

object BuiltInFamilyProfiles {
    const val DEFAULT_ID = "default"
    const val KIDS_ID = "kids"
    const val ESPORTS_ID = "esports"

    val DEFAULT_KID_BLOCKED_CATEGORIES = listOf(
        "Slots",
        "Casino",
        "Virtual Casino",
        "Pools, Hot Tubs, and Beaches",
        "Pools, Hot Tubs",
        "Hot Tubs",
        "Bikinis",
        "Poker",
        "Blackjack",
        "Gambling",
        "Казино",
        "Слоты",
    )

    val DEFAULT = FamilyProfile(
        id = DEFAULT_ID,
        name = "Основной",
        badge = "👤",
        isKidSafe = false,
        hideChat = false,
    )

    val KIDS = FamilyProfile(
        id = KIDS_ID,
        name = "Детский",
        badge = "🧒",
        isKidSafe = true,
        hideChat = true,
        blockedCategories = DEFAULT_KID_BLOCKED_CATEGORIES,
    )

    val ESPORTS = FamilyProfile(
        id = ESPORTS_ID,
        name = "Киберспорт",
        badge = "🏆",
        isKidSafe = false,
        hideChat = false,
    )

    val ALL_DEFAULTS: List<FamilyProfile> = listOf(DEFAULT, KIDS, ESPORTS)
}

object FamilyProfileFilter {
    private val KID_BLOCKED_TITLE_KEYWORDS = listOf(
        "18+",
        "nsfw",
        "casino",
        "казино",
        "слоты",
        "slots",
        "рулетка",
        "gambling",
        "алкострим",
    )
    private val WHOLE_WORD_BLOCKED_REGEX = Regex("""(^|[^\p{L}\d])деп($|[^\p{L}\d])""")

    fun isStreamAllowed(stream: StreamInfo, profile: FamilyProfile): Boolean =
        isTextAllowed(title = stream.title, categoryName = stream.categoryName, profile = profile)

    fun isTextAllowed(title: String, categoryName: String, profile: FamilyProfile): Boolean {
        val categoryLower = categoryName.trim().lowercase()
        val blockedCategoryHit = profile.blockedCategories.any { blocked ->
            val needle = blocked.trim().lowercase()
            needle.isNotEmpty() && (categoryLower == needle || categoryLower.contains(needle))
        }
        if (blockedCategoryHit) return false
        if (!profile.isKidSafe) return true

        val titleLower = title.lowercase()
        val keywordHit = KID_BLOCKED_TITLE_KEYWORDS.any { keyword ->
            keyword in titleLower || keyword in categoryLower
        }
        return !keywordHit && !WHOLE_WORD_BLOCKED_REGEX.containsMatchIn(titleLower)
    }
}
