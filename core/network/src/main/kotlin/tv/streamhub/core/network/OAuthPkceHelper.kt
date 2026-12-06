package tv.streamhub.core.network

import java.security.MessageDigest
import java.security.SecureRandom

data class PkceChallengePair(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
)

/**
 * Pure Kotlin RFC 7636 OAuth 2.1 PKCE (S256) and CSRF state generator.
 * API 23+ compatible (does not depend on java.util.Base64).
 */
object OAuthPkceHelper {
    private val secureRandom = SecureRandom()
    private const val URL_SAFE_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun generatePair(): PkceChallengePair {
        val verifier = randomBase64UrlBytes(VERIFIER_BYTE_LENGTH)
        val challenge = computeS256Challenge(verifier)
        val state = randomBase64UrlBytes(STATE_BYTE_LENGTH)
        return PkceChallengePair(
            codeVerifier = verifier,
            codeChallenge = challenge,
            state = state,
        )
    }

    fun computeS256Challenge(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        return encodeBase64UrlNoPadding(digest)
    }

    private fun randomBase64UrlBytes(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        secureRandom.nextBytes(bytes)
        return encodeBase64UrlNoPadding(bytes)
    }

    internal fun encodeBase64UrlNoPadding(input: ByteArray): String {
        val out = StringBuilder((input.size * 4 + 2) / 3)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val hasB1 = i + 1 < input.size
            val hasB2 = i + 2 < input.size
            val b1 = if (hasB1) input[i + 1].toInt() and 0xFF else 0
            val b2 = if (hasB2) input[i + 2].toInt() and 0xFF else 0

            out.append(URL_SAFE_ALPHABET[(b0 ushr 2) and 0x3F])
            out.append(URL_SAFE_ALPHABET[((b0 and 0x03) shl 4) or ((b1 ushr 4) and 0x0F)])
            if (hasB1) {
                out.append(URL_SAFE_ALPHABET[((b1 and 0x0F) shl 2) or ((b2 ushr 6) and 0x03)])
            }
            if (hasB2) {
                out.append(URL_SAFE_ALPHABET[b2 and 0x3F])
            }
            i += 3
        }
        return out.toString()
    }

    private const val VERIFIER_BYTE_LENGTH = 48
    private const val STATE_BYTE_LENGTH = 24
}
