package tv.streamhub.core.domain.model

import java.util.Locale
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
        "Grand Theft Auto",
        "GTA",
        "Counter-Strike",
        "CS2",
        "PUBG",
        "Escape from Tarkov",
        "Rust",
        "Call of Duty",
        "Just Chatting",
        "Общение",
        "IRL",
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
    private val KID_BLOCKED_CATEGORY_PHRASES = listOf(
        "grand theft auto",
        "counter-strike",
        "escape from tarkov",
        "побег из таркова",
        "тарков",
        "call of duty",
        "just chatting",
        "общение",
        "разговоры",
        "pools, hot tubs",
        "hot tubs",
        "bikinis",
        "virtual casino",
        "casino",
        "казино",
        "blackjack",
        "gambling",
        "слоты",
        "пабг",
    )
    private val KID_BLOCKED_CANONICAL_KEYS = setOf(
        "grand theft auto v",
        "counter-strike",
        "pubg: battlegrounds",
        "escape from tarkov",
        "rust",
        "just chatting",
    )
    private val KID_BLOCKED_CATEGORY_WORD_REGEX = Regex(
        """(^|[^\p{L}\d])(gta|cs2|cs:go|кс2|pubg|rust|раст|irl|slots|poker)($|[^\p{L}\d])""",
    )
    private val WHOLE_WORD_BLOCKED_REGEX = Regex("""(^|[^\p{L}\d])деп($|[^\p{L}\d])""")

    fun isStreamAllowed(stream: StreamInfo, profile: FamilyProfile): Boolean =
        isTextAllowed(title = stream.title, categoryName = stream.categoryName, profile = profile)

    fun isCategoryAllowed(categoryName: String, profile: FamilyProfile): Boolean =
        isTextAllowed(title = "", categoryName = categoryName, profile = profile)

    fun isTextAllowed(title: String, categoryName: String, profile: FamilyProfile): Boolean {
        val categoryLower = categoryName.trim().lowercase(Locale.ROOT)
        val blockedCategoryHit = matchesProfileBlockedCategories(categoryLower, profile.blockedCategories)
        if (blockedCategoryHit) return false
        if (!profile.isKidSafe && profile.id != BuiltInFamilyProfiles.KIDS_ID) return true

        val kidCategoryBlocked = isKidBlockedCategory(categoryLower)
        val titleLower = title.lowercase(Locale.ROOT)
        val keywordHit = KID_BLOCKED_TITLE_KEYWORDS.any { keyword ->
            keyword in titleLower || keyword in categoryLower
        }
        return !kidCategoryBlocked && !keywordHit && !WHOLE_WORD_BLOCKED_REGEX.containsMatchIn(titleLower)
    }

    private fun matchesProfileBlockedCategories(
        categoryLower: String,
        blockedCategories: List<String>,
    ): Boolean {
        if (categoryLower.isEmpty() || blockedCategories.isEmpty()) return false
        return blockedCategories.any { blocked ->
            val needle = blocked.trim().lowercase(Locale.ROOT)
            when {
                needle.isEmpty() -> false
                needle.length <= 4 -> Regex(
                    """(^|[^\p{L}\d])${Regex.escape(needle)}($|[^\p{L}\d])""",
                ).containsMatchIn(categoryLower)
                else -> categoryLower == needle || categoryLower.contains(needle)
            }
        }
    }

    private fun isKidBlockedCategory(categoryLower: String): Boolean {
        if (categoryLower.isEmpty()) return false
        val canonical = StreamCategoryMatcher.canonicalKey(categoryLower)
        return canonical in KID_BLOCKED_CANONICAL_KEYS ||
            KID_BLOCKED_CATEGORY_PHRASES.any { it in categoryLower } ||
            KID_BLOCKED_CATEGORY_WORD_REGEX.containsMatchIn(categoryLower)
    }
}
