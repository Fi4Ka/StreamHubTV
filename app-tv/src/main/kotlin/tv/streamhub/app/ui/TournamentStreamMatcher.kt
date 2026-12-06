package tv.streamhub.app.ui

import java.util.Locale
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo

data class TournamentCastMatch(
    val stream: StreamInfo,
    val score: Int,
    val sharedTags: List<String>,
)

/**
 * Cross-platform Tournament & Co-Stream Auto-Matcher.
 * Matches parallel casts of the same match/event across VK Video Live, Twitch, and Kick
 * using canonical game category + shared team/event title tokens.
 */
object TournamentStreamMatcher {
    private val TOKEN_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "live", "stream", "day", "stage", "round", "match",
        "game", "play", "watch", "party", "cast", "pov", "new", "top", "best", "full", "vs",
        "стрим", "эфир", "день", "матч", "игра", "каст", "смотри", "смотрим", "бот",
        "скидка", "розыгрыш", "конкурс", "без", "для", "про", "при", "или", "под",
    )
    private val EVENT_BONUS_TOKENS = setOf(
        "major", "pgl", "esl", "blast", "iem", "dreamleague", "international", "playoffs",
        "final", "finals", "финал", "кубок", "турнир", "bo3", "bo5", "lan", "cup",
    )

    fun extractTitleTokens(title: String): Set<String> = title
        .lowercase(Locale.ROOT)
        .split(TOKEN_SPLIT_REGEX)
        .asSequence()
        .map { it.trim() }
        .filter { it.length >= 2 && it !in STOP_WORDS && !it.all { ch -> ch.isDigit() } }
        .toSet()

    fun findMatchingCasts(
        primaryCompositeKey: String,
        primaryCategory: String,
        primaryTitle: String,
        candidates: List<StreamInfo>,
        limit: Int = 8,
    ): List<TournamentCastMatch> {
        val primaryTokens = extractTitleTokens(primaryTitle)
        return candidates
            .asSequence()
            .filter { it.channel.compositeKey != primaryCompositeKey }
            .mapNotNull { candidate ->
                scoreCandidate(
                    primaryCategory = primaryCategory,
                    primaryTokens = primaryTokens,
                    candidate = candidate,
                )
            }
            .sortedWith(
                compareByDescending<TournamentCastMatch> { it.score }
                    .thenByDescending { it.stream.viewerCount },
            )
            .take(limit.coerceAtLeast(1))
            .toList()
    }

    private fun scoreCandidate(
        primaryCategory: String,
        primaryTokens: Set<String>,
        candidate: StreamInfo,
    ): TournamentCastMatch? {
        val sameCategory = primaryCategory.isNotBlank() &&
            StreamCategoryMatcher.matches(candidate.categoryName, primaryCategory)
        val candidateTokens = extractTitleTokens(candidate.title)
        val shared = primaryTokens.intersect(candidateTokens).sorted()
        if (!sameCategory && shared.size < 2) return null

        var score = 0
        if (sameCategory) score += 20
        shared.forEach { token ->
            score += if (token in EVENT_BONUS_TOKENS) 25 else 15
        }
        return TournamentCastMatch(
            stream = candidate,
            score = score,
            sharedTags = shared.take(6),
        )
    }
}
