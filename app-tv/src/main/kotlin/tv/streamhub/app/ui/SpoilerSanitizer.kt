package tv.streamhub.app.ui

/**
 * Pure text/duration sanitizer for Spoiler-Free VOD Tournament Mode.
 * Strips map/match scores and masks total VOD duration so viewers cannot deduce BO3/BO5 outcomes.
 */
object SpoilerSanitizer {
    private val BRACKET_SCORE_REGEX = Regex("""[\[\(]\s*\d{1,2}\s*[:\-]\s*\d{1,2}\s*[\]\)]""")
    private val STANDALONE_SCORE_REGEX = Regex("""(?<!\d)\d{1,2}\s*[:\-]\s*\d{1,2}(?!\d)""")
    private val MAP_COUNT_REGEX = Regex("""\b(?:map|карта)\s*[345]\b""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")

    fun sanitizeTitle(rawTitle: String, spoilerFree: Boolean): String {
        if (!spoilerFree) return rawTitle
        val stripped = rawTitle
            .replace(BRACKET_SCORE_REGEX, "[•••]")
            .replace(STANDALONE_SCORE_REGEX, "•••")
            .replace(MAP_COUNT_REGEX, "Карта •")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return stripped.ifEmpty { "Запись трансляции (Анти-спойлер)" }
    }

    fun formatDurationLabel(durationSec: Long, spoilerFree: Boolean): String =
        if (spoilerFree) "••:••" else formatDurationClock(durationSec)
}
