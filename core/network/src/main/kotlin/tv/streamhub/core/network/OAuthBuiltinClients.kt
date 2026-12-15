package tv.streamhub.core.network

import java.net.URLEncoder
import java.util.Locale
import tv.streamhub.core.domain.model.Platform

/**
 * Built-in public OAuth client IDs (no secrets — RFC 8628 / OAuth 2.1 PKCE public clients)
 * and zero-backend GitHub Pages LAN relay helpers (`https://fi4ka.github.io/StreamHubTV/auth/`).
 */
object OAuthBuiltinClients {
    const val DEFAULT_OAUTH_RELAY_URL = "https://fi4ka.github.io/StreamHubTV/auth/"

    private const val STATE_DELIMITER = "__"
    private const val TAG_KICK = "k"
    private const val TAG_VK = "v"
    private const val MIN_NON_PRIVILEGED_PORT = 1024
    private const val MAX_PORT = 65535
    private const val IPV4_OCTET_COUNT = 4
    private const val MAX_OCTET = 255
    private const val HEX_RADIX = 16
    private const val HEX_OCTET_WIDTH = 2
    private const val RFC1918_10 = 10
    private const val RFC1918_172 = 172
    private const val RFC1918_172_MIN = 16
    private const val RFC1918_172_MAX = 31
    private const val RFC1918_192 = 192
    private const val RFC1918_168 = 168
    private const val LOOPBACK_127 = 127
    private const val STATE_PART_COUNT = 4
    private const val IP_HEX_LEN = 8
    private const val MIN_NONCE_LEN = 16
    private const val MAX_NONCE_LEN = 96
    private val NONCE_REGEX = Regex("^[A-Za-z0-9_-]{$MIN_NONCE_LEN,$MAX_NONCE_LEN}$")
    private val HEX_IP_REGEX = Regex("^[0-9a-fA-F]{$IP_HEX_LEN}$")

    @Volatile
    private var overrideTwitchClientId: String? = null

    @Volatile
    private var overrideKickClientId: String? = null

    @Volatile
    private var overrideVkClientId: String? = null

    val twitchPublicClientId: String
        get() = (overrideTwitchClientId ?: BuildConfig.TWITCH_PUBLIC_CLIENT_ID).trim()

    val kickPublicClientId: String
        get() = (overrideKickClientId ?: BuildConfig.KICK_PUBLIC_CLIENT_ID).trim()

    val vkIdPublicClientId: String
        get() = (overrideVkClientId ?: BuildConfig.VK_ID_PUBLIC_CLIENT_ID).trim()

    fun hasBuiltinClientId(platform: Platform): Boolean = builtinClientIdFor(platform).isNotEmpty()

    fun builtinClientIdFor(platform: Platform): String = when (platform) {
        Platform.TWITCH -> twitchPublicClientId
        Platform.KICK -> kickPublicClientId
        Platform.VK_VIDEO -> vkIdPublicClientId
    }

    fun resolveEffectiveClientId(platform: Platform, customClientId: String): String =
        customClientId.trim().ifEmpty { builtinClientIdFor(platform) }

    fun isUsingBuiltinClientId(platform: Platform, customClientId: String): Boolean =
        customClientId.trim().isEmpty() && hasBuiltinClientId(platform)

    /**
     * Builds a Twitch activation URL with `device-code` prefilled so scanning the QR on a phone
     * immediately fills the code field on `twitch.tv/activate`.
     */
    fun buildTwitchActivateQrUrl(verificationUri: String, userCode: String): String {
        val cleanUri = verificationUri.trim()
        val cleanCode = userCode.trim()
        if (cleanUri.isEmpty() || cleanCode.isEmpty()) return cleanUri
        if (cleanUri.contains("device-code=", ignoreCase = true)) return cleanUri
        val encoded = URLEncoder.encode(cleanCode, "UTF-8")
        val separator = if ('?' in cleanUri) "&" else "?"
        return "${cleanUri}${separator}public=true&device-code=$encoded"
    }

    /**
     * Encodes the TV's private RFC 1918 LAN IPv4 + port into the OAuth CSRF `state` token:
     * `<nonce>__<k|v>__<8-char-hex-ipv4>__<port>` (strictly `[A-Za-z0-9_-]`, VK ID & Kick safe).
     * Returns null for non-private/public IPs or unsupported platforms to prevent open redirects.
     */
    fun encodeLanRelayState(
        nonce: String,
        platform: Platform,
        lanIpv4: String?,
        port: Int,
    ): String? {
        val cleanNonce = nonce.trim()
        val tag = when (platform) {
            Platform.KICK -> TAG_KICK
            Platform.VK_VIDEO -> TAG_VK
            Platform.TWITCH -> null
        }
        val octets = if (
            tag != null &&
            NONCE_REGEX.matches(cleanNonce) &&
            port in MIN_NON_PRIVILEGED_PORT..MAX_PORT
        ) {
            parsePrivateIpv4Octets(lanIpv4)
        } else {
            null
        }
        return octets?.let { validOctets ->
            val ipHex = validOctets.joinToString("") { octet ->
                octet.toString(HEX_RADIX).padStart(HEX_OCTET_WIDTH, '0').lowercase(Locale.ROOT)
            }
            "$cleanNonce$STATE_DELIMITER$tag$STATE_DELIMITER$ipHex$STATE_DELIMITER$port"
        }
    }

    data class DecodedLanRelayTarget(
        val platform: Platform,
        val host: String,
        val port: Int,
    )

    fun decodeLanRelayState(state: String): DecodedLanRelayTarget? {
        val parts = state.trim().split(STATE_DELIMITER)
        if (parts.size != STATE_PART_COUNT) return null
        val nonce = parts[0]
        val tag = parts[1]
        val ipHex = parts[2]
        val port = parts[3].toIntOrNull()
        val platform = when (tag) {
            TAG_KICK -> Platform.KICK
            TAG_VK -> Platform.VK_VIDEO
            else -> null
        }
        val validHeader = platform != null &&
            port != null &&
            port in MIN_NON_PRIVILEGED_PORT..MAX_PORT &&
            NONCE_REGEX.matches(nonce) &&
            HEX_IP_REGEX.matches(ipHex)
        if (!validHeader) return null
        val o0 = ipHex.substring(0, 2).toInt(HEX_RADIX)
        val o1 = ipHex.substring(2, 4).toInt(HEX_RADIX)
        val o2 = ipHex.substring(4, 6).toInt(HEX_RADIX)
        val o3 = ipHex.substring(6, 8).toInt(HEX_RADIX)
        return if (isPrivateLanOctets(o0, o1, o2, o3)) {
            DecodedLanRelayTarget(platform = platform!!, host = "$o0.$o1.$o2.$o3", port = port!!)
        } else {
            null
        }
    }

    internal fun setOverridesForTest(
        twitch: String? = null,
        kick: String? = null,
        vk: String? = null,
    ) {
        overrideTwitchClientId = twitch
        overrideKickClientId = kick
        overrideVkClientId = vk
    }

    private fun parsePrivateIpv4Octets(rawIp: String?): IntArray? {
        val clean = rawIp?.trim().orEmpty()
        val parts = clean.split('.')
        if (parts.size != IPV4_OCTET_COUNT) return null
        val octets = IntArray(IPV4_OCTET_COUNT)
        for (i in 0 until IPV4_OCTET_COUNT) {
            val value = parts[i].toIntOrNull() ?: return null
            if (value !in 0..MAX_OCTET) return null
            octets[i] = value
        }
        return if (isPrivateLanOctets(octets[0], octets[1], octets[2], octets[3])) octets else null
    }

    private fun isPrivateLanOctets(o0: Int, o1: Int, o2: Int, o3: Int): Boolean =
        o0 == RFC1918_10 ||
            (o0 == RFC1918_172 && o1 in RFC1918_172_MIN..RFC1918_172_MAX) ||
            (o0 == RFC1918_192 && o1 == RFC1918_168) ||
            (o0 == LOOPBACK_127 && o1 == 0 && o2 == 0 && o3 == 1)
}
