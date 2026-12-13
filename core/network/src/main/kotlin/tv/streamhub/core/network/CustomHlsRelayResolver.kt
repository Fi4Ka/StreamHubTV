package tv.streamhub.core.network

import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import tv.streamhub.core.domain.model.HlsRelayScope
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.StreamProtocol

/**
 * Validates and expands a user-configured self-hosted HLS Relay / Proxy URL template
 * (e.g. `https://relay.example.com/playlist/{channel}.m3u8` or `http://192.168.1.10:8080/hls/{channel}.m3u8`).
 * Never attaches platform auth tokens; Media3 automatically falls back to direct sources if the relay fails.
 */
object CustomHlsRelayResolver {
    private const val MAX_URL_LENGTH = 256
    private val SAFE_SLUG_REGEX = Regex("^[a-zA-Z0-9_.-]{1,64}$")

    fun validateTemplateOrNull(rawTemplate: String?): String? {
        val trimmed = rawTemplate?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH || hasForbiddenChars(trimmed)) {
            return null
        }
        val probeUrl = trimmed
            .replace("{channel}", "probe")
            .replace("{platform}", "twitch")
        val uri = runCatching { URI(probeUrl) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        val host = uri?.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
        val protocolOk = scheme == "https" || (scheme == "http" && host != null && isPrivateLanHost(host))
        val allowed = uri != null && uri.rawUserInfo == null && host != null && protocolOk
        return if (allowed) trimmed else null
    }

    private fun hasForbiddenChars(text: String): Boolean =
        text.any { it.isWhitespace() || it == '\u0000' }

    fun isPlatformInScope(
        platform: Platform,
        scope: HlsRelayScope = HlsRelayScope.TWITCH_ONLY,
    ): Boolean = when (scope) {
        HlsRelayScope.TWITCH_ONLY -> platform == Platform.TWITCH
        HlsRelayScope.ALL_PLATFORMS -> true
    }

    fun buildRelayPlaybackSource(
        rawTemplate: String?,
        platform: Platform,
        channelSlug: String,
        scope: HlsRelayScope = HlsRelayScope.TWITCH_ONLY,
        enabled: Boolean = true,
    ): PlaybackSource? {
        if (!enabled || !isPlatformInScope(platform, scope)) {
            return null
        }
        val validTemplate = validateTemplateOrNull(rawTemplate) ?: return null
        val cleanSlug = channelSlug.trim().lowercase(Locale.ROOT)
        if (!SAFE_SLUG_REGEX.matches(cleanSlug) || cleanSlug == "." || ".." in cleanSlug) {
            return null
        }
        val encodedSlug = URLEncoder.encode(cleanSlug, "UTF-8")
        val platformToken = when (platform) {
            Platform.VK_VIDEO -> "vk"
            Platform.TWITCH -> "twitch"
            Platform.KICK -> "kick"
        }
        val expanded = if ("{channel}" in validTemplate) {
            validTemplate
                .replace("{channel}", encodedSlug)
                .replace("{platform}", platformToken)
        } else {
            "${validTemplate.trimEnd('/')}/$platformToken/$encodedSlug.m3u8"
        }
        return PlaybackSource(
            url = expanded,
            protocol = StreamProtocol.HLS,
            qualityLabel = "Custom HLS Relay",
            headers = emptyMap(),
            isLowLatency = false,
            isUserRelay = true,
        )
    }

    private fun isPrivateLanHost(host: String): Boolean {
        val clean = host.trim().lowercase(Locale.ROOT)
        if (clean == "localhost" || clean.startsWith("127.")) {
            return false
        }
        if (clean.endsWith(".local") || clean.endsWith(".lan")) {
            return true
        }
        val octets = parseIpv4Octets(clean) ?: return false
        return octets[0] == 10 ||
            (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 172 && octets[1] in 16..31)
    }

    internal fun parseIpv4Octets(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val parsed = parts.map { part ->
            val validToken = part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() }
            if (validToken) part.toIntOrNull()?.takeIf { it in 0..255 } else null
        }
        return if (parsed.any { it == null }) null else IntArray(4) { parsed[it]!! }
    }
}
