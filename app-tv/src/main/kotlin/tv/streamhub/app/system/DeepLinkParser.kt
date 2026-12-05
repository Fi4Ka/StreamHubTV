package tv.streamhub.app.system

import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform

/**
 * Parses `streamhub://watch/{platform}/{slug}` and `streamhub://open/{platform}/{slug}` deep links.
 * Pure Kotlin (no Android Uri dependency) for fast JVM unit testing.
 */
object DeepLinkParser {
    private const val SCHEME = "streamhub"
    private val VALID_HOSTS = setOf("watch", "open")
    private val SAFE_SLUG_REGEX = Regex("^[a-zA-Z0-9_.-]{1,64}$")

    fun buildWatchUri(channel: Channel): String =
        buildWatchUri(channel.platform, channel.slug, channel.displayName)

    fun buildWatchUri(platform: Platform, slug: String, displayName: String? = null): String {
        val cleanSlug = slug.trim().lowercase(Locale.ROOT)
        val platformToken = when (platform) {
            Platform.VK_VIDEO -> "vk"
            Platform.TWITCH -> "twitch"
            Platform.KICK -> "kick"
        }
        val nameParam = displayName?.trim()?.takeIf { it.isNotEmpty() && it != cleanSlug }
            ?.let { "?name=${java.net.URLEncoder.encode(it, "UTF-8")}" }
            .orEmpty()
        return "$SCHEME://watch/$platformToken/$cleanSlug$nameParam"
    }

    fun parseChannel(rawUri: String?): Channel? {
        val uri = rawUri?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { URI(it) }.getOrNull() }
            ?.takeIf { SCHEME.equals(it.scheme, ignoreCase = true) }
            ?.takeIf { it.host?.lowercase(Locale.ROOT) in VALID_HOSTS }
            ?: return null

        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotBlank() }
        val platform = segments.takeIf { it.size == 2 }?.getOrNull(0)?.let(::parsePlatformToken)
        val slug = segments.getOrNull(1)?.trim()
            ?.takeIf { SAFE_SLUG_REGEX.matches(it) && !it.contains("..") }
        if (platform == null || slug == null) return null

        val displayName = extractQueryParam(uri.rawQuery, "name")?.take(80) ?: slug
        return Channel(
            id = slug.lowercase(Locale.ROOT),
            platform = platform,
            slug = slug.lowercase(Locale.ROOT),
            displayName = displayName,
            isLive = true,
        )
    }

    private fun parsePlatformToken(raw: String): Platform? = when (raw.trim().lowercase(Locale.ROOT)) {
        "vk", "vk_video", "vkvideo" -> Platform.VK_VIDEO
        "twitch", "ttv" -> Platform.TWITCH
        "kick" -> Platform.KICK
        else -> null
    }

    private fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val k = pair.substring(0, eqIdx)
            if (k == key) {
                val decoded = runCatching { URLDecoder.decode(pair.substring(eqIdx + 1), "UTF-8") }.getOrNull()
                return decoded?.trim()?.takeIf { it.isNotEmpty() }
            }
        }
        return null
    }
}
