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
 * or bare channel nicknames (`@nick`, `nick`, `ivan.tv`) into a normalized [ParsedChannelInput].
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
    private val RESERVED_URL_SEGMENTS = setOf(
        "videos",
        "directory",
        "clips",
        "settings",
        "downloads",
        "jobs",
        "subscriptions",
        "wallet",
        "inventory",
        "drops",
        "categories",
        "browse",
        "following",
        "p",
        "u",
    )

    fun parse(
        rawInput: String,
        defaultPlatform: Platform = Platform.VK_VIDEO,
    ): ParsedChannelInput? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
            return null
        }
        return if (isUrlCandidate(trimmed)) {
            parseUrl(trimmed)
        } else {
            parseBareNickname(trimmed, defaultPlatform)
        }
    }

    private fun isUrlCandidate(trimmed: String): Boolean {
        if (trimmed.contains("://") || trimmed.contains('/')) {
            return true
        }
        if (trimmed.startsWith('@')) {
            return false
        }
        val bareHost = normalizeHost(
            trimmed.substringBefore('?').substringBefore('#'),
        )
        return bareHost in HOST_TO_PLATFORM
    }

    private fun parseUrl(input: String): ParsedChannelInput? {
        val withoutScheme = stripValidScheme(input) ?: return null
        val withoutQuery = withoutScheme
            .substringBefore('?')
            .substringBefore('#')
        val slashIndex = withoutQuery.indexOf('/')
        val platform = if (slashIndex > 0) {
            HOST_TO_PLATFORM[normalizeHost(withoutQuery.substring(0, slashIndex))]
        } else {
            null
        } ?: return null
        val firstSegment = withoutQuery
            .substring(slashIndex + 1)
            .split('/')
            .firstOrNull { it.isNotBlank() }
        val allowedSegment = firstSegment?.takeUnless { segment ->
            !segment.startsWith('@') && segment.lowercase(Locale.ROOT) in RESERVED_URL_SEGMENTS
        }
        return buildParsedChannel(platform, allowedSegment?.removePrefix("@"))
    }

    private fun normalizeHost(rawHost: String): String =
        rawHost
            .lowercase(Locale.ROOT)
            .removePrefix("www.")
            .removePrefix("m.")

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
