package tv.streamhub.feature.companion

import java.util.Locale
import tv.streamhub.core.domain.model.Platform

data class ParsedChannelInput(
    val platform: Platform,
    val slug: String,
    val displayName: String,
)

/**
 * Parses supported streaming URLs (VK Video Live / VK Play Live, Twitch, Kick)
 * or bare channel nicknames (`@nick` / `nick`) into a normalized [ParsedChannelInput].
 */
object ChannelUrlParser {
    private val SLUG_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]{0,63}$")
    private val HOST_TO_PLATFORM = mapOf(
        "live.vkvideo.ru" to Platform.VK_VIDEO,
        "live.vkplay.ru" to Platform.VK_VIDEO,
        "vkplay.live" to Platform.VK_VIDEO,
        "twitch.tv" to Platform.TWITCH,
        "kick.com" to Platform.KICK,
    )

    fun parse(
        rawInput: String,
        defaultPlatform: Platform = Platform.VK_VIDEO,
    ): ParsedChannelInput? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
            return null
        }
        val isUrlCandidate = trimmed.contains("://") ||
            trimmed.contains('/') ||
            (!trimmed.startsWith('@') && trimmed.contains('.'))
        return if (isUrlCandidate) {
            parseUrl(trimmed)
        } else {
            parseBareNickname(trimmed, defaultPlatform)
        }
    }

    private fun parseUrl(input: String): ParsedChannelInput? {
        val withoutScheme = stripValidScheme(input) ?: return null
        val withoutQuery = withoutScheme
            .substringBefore('?')
            .substringBefore('#')
        val slashIndex = withoutQuery.indexOf('/')
        if (slashIndex <= 0) {
            return null
        }
        val normalizedHost = withoutQuery
            .substring(0, slashIndex)
            .lowercase(Locale.ROOT)
            .removePrefix("www.")
            .removePrefix("m.")
        val platform = HOST_TO_PLATFORM[normalizedHost] ?: return null
        val rawSegment = withoutQuery
            .substring(slashIndex + 1)
            .split('/')
            .firstOrNull { it.isNotBlank() }
            ?.removePrefix("@")
        return buildParsedChannel(platform, rawSegment)
    }

    private fun stripValidScheme(input: String): String? {
        if (!input.contains("://")) {
            return input
        }
        val scheme = input.substringBefore("://").lowercase(Locale.ROOT)
        return if (scheme == "http" || scheme == "https") {
            input.substringAfter("://")
        } else {
            null
        }
    }

    private fun parseBareNickname(
        input: String,
        defaultPlatform: Platform,
    ): ParsedChannelInput? {
        if (input.contains('?') || input.contains('#')) {
            return null
        }
        val rawNick = input.removePrefix("@")
        return buildParsedChannel(defaultPlatform, rawNick)
    }

    private fun buildParsedChannel(
        platform: Platform,
        rawSlug: String?,
    ): ParsedChannelInput? {
        val candidate = rawSlug?.takeIf { SLUG_REGEX.matches(it) } ?: return null
        return ParsedChannelInput(
            platform = platform,
            slug = candidate.lowercase(Locale.ROOT),
            displayName = candidate,
        )
    }
}
