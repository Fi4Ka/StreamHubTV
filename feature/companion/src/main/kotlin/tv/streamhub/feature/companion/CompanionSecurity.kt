package tv.streamhub.feature.companion

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Locale

internal const val MAX_REQUEST_BODY_BYTES = 512 * 1024
private const val READ_CHUNK_BYTES = 8 * 1024

/**
 * Thread-safe per-session PIN verifier with brute-force rate limiting and automatic PIN rotation.
 *
 * - After [LOCKOUT_THRESHOLD] (5) failed attempts: locks out requests with HTTP 429 (`Retry-After: 30`) for 30s.
 * - After [REGENERATE_THRESHOLD] (15) cumulative failed attempts: rotates the session PIN & QR code.
 */
class PinGuard(
    private val sessionPinProvider: () -> String,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onRegeneratePin: () -> Unit = {},
) {
    private val lock = Any()
    private var windowFailedAttempts = 0
    private var totalFailedAttempts = 0
    private var lockedUntilEpochMs = 0L

    sealed interface Decision {
        data object Allowed : Decision
        data object Unauthorized : Decision
        data class RateLimited(val retryAfterSeconds: Int = LOCKOUT_RETRY_AFTER_SECONDS) : Decision
    }

    fun verify(providedPin: String?): Decision {
        var shouldRegenerate = false
        val decision = synchronized(lock) {
            val now = clockMs()
            val expected = sessionPinProvider().trim()
            val candidate = providedPin?.trim().orEmpty()
            val isMatch = expected.isNotEmpty() && constantTimeEquals(expected, candidate)

            if (now < lockedUntilEpochMs) {
                if (!isMatch) {
                    totalFailedAttempts += 1
                    if (totalFailedAttempts >= REGENERATE_THRESHOLD) {
                        resetLocked()
                        shouldRegenerate = true
                    }
                }
                Decision.RateLimited(LOCKOUT_RETRY_AFTER_SECONDS)
            } else {
                if (lockedUntilEpochMs != 0L) {
                    lockedUntilEpochMs = 0L
                    windowFailedAttempts = 0
                }
                evaluateUnlockedAttempt(isMatch, now).also {
                    if (totalFailedAttempts >= REGENERATE_THRESHOLD) {
                        resetLocked()
                        shouldRegenerate = true
                    }
                }
            }
        }
        if (shouldRegenerate) {
            onRegeneratePin()
        }
        return if (shouldRegenerate) Decision.RateLimited(LOCKOUT_RETRY_AFTER_SECONDS) else decision
    }

    fun reset() {
        synchronized(lock) {
            resetLocked()
        }
    }

    private fun evaluateUnlockedAttempt(isMatch: Boolean, nowEpochMs: Long): Decision =
        if (isMatch) {
            resetLocked()
            Decision.Allowed
        } else {
            windowFailedAttempts += 1
            totalFailedAttempts += 1
            if (windowFailedAttempts >= LOCKOUT_THRESHOLD) {
                lockedUntilEpochMs = nowEpochMs + LOCKOUT_DURATION_MS
            }
            Decision.Unauthorized
        }

    private fun resetLocked() {
        windowFailedAttempts = 0
        totalFailedAttempts = 0
        lockedUntilEpochMs = 0L
    }

    private fun constantTimeEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8),
        )

    companion object {
        const val LOCKOUT_THRESHOLD = 5
        const val REGENERATE_THRESHOLD = 15
        const val LOCKOUT_RETRY_AFTER_SECONDS = 30
        const val LOCKOUT_DURATION_MS = 30_000L
    }
}

internal object CompanionRequestSecurity {
    private val mutatingMethods = setOf(
        HttpMethod.Post,
        HttpMethod.Delete,
        HttpMethod.Put,
        HttpMethod.Patch,
    )

    fun isTrustedHostAndOrigin(
        call: ApplicationCall,
        isWebSocketPath: Boolean,
        allowedLanIp: String?,
        serverPort: Int,
    ): Boolean {
        val allowedHostNames = buildAllowedHostNames(allowedLanIp)
        val allowedHostHeaders = buildAllowedHostHeaders(allowedHostNames, serverPort)

        val rawHostHeader = call.request.headers[HttpHeaders.Host]?.trim()?.lowercase(Locale.ROOT)
        val effectiveHost = rawHostHeader
            ?: call.request.local.serverHost.trim().lowercase(Locale.ROOT).takeIf { it == "localhost" }
        val hostAllowed = !effectiveHost.isNullOrEmpty() && effectiveHost in allowedHostHeaders
        if (!hostAllowed) {
            return false
        }

        val mustValidateOrigin = isWebSocketPath || call.request.httpMethod in mutatingMethods
        val originHeader = call.request.headers[HttpHeaders.Origin]?.trim()
        return if (mustValidateOrigin && originHeader != null) {
            isAllowedOrigin(originHeader, allowedHostNames, allowedHostHeaders)
        } else {
            true
        }
    }

    private fun buildAllowedHostNames(allowedLanIp: String?): Set<String> = buildSet {
        add("localhost")
        add("127.0.0.1")
        allowedLanIp?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }?.let(::add)
    }

    private fun buildAllowedHostHeaders(
        allowedHostNames: Set<String>,
        serverPort: Int,
    ): Set<String> = buildSet {
        for (host in allowedHostNames) {
            add(host)
            add("$host:$serverPort")
        }
        // ktor-server-test-host WebSocket client uses localhost:80 by default
        add("localhost:80")
    }

    private fun isAllowedOrigin(
        rawOrigin: String,
        allowedHostNames: Set<String>,
        allowedHostHeaders: Set<String>,
    ): Boolean {
        val uri = runCatching { URI(rawOrigin) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.trim()?.lowercase(Locale.ROOT)
        val validSchemeAndHost = (scheme == "http" || scheme == "https") &&
            !host.isNullOrEmpty() &&
            host in allowedHostNames
        val validPort = uri.port == -1 || "$host:${uri.port}" in allowedHostHeaders
        return validSchemeAndHost && validPort
    }
}

internal sealed interface BoundedBodyResult {
    data class Ok(val text: String) : BoundedBodyResult
    data object PayloadTooLarge : BoundedBodyResult
}

internal suspend fun ApplicationCall.receiveBoundedUtf8Text(
    maxBytes: Int = MAX_REQUEST_BODY_BYTES,
): BoundedBodyResult {
    val contentLength = request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (contentLength != null && contentLength > maxBytes) {
        return BoundedBodyResult.PayloadTooLarge
    }

    val channel = receiveChannel()
    val initialCapacity = contentLength?.toInt()?.coerceIn(0, READ_CHUNK_BYTES) ?: 1024
    val output = ByteArrayOutputStream(initialCapacity)
    val chunk = ByteArray(READ_CHUNK_BYTES)
    var totalRead = 0
    var exceeded = false

    while (!exceeded && !channel.isClosedForRead) {
        val read = channel.readAvailable(chunk, 0, chunk.size)
        if (read < 0) {
            break
        }
        if (read > 0) {
            totalRead += read
            if (totalRead > maxBytes) {
                exceeded = true
                channel.cancel()
            } else {
                output.write(chunk, 0, read)
            }
        }
    }

    return if (exceeded) {
        BoundedBodyResult.PayloadTooLarge
    } else {
        BoundedBodyResult.Ok(output.toByteArray().toString(Charsets.UTF_8))
    }
}

private const val COMPANION_CSP =
    "default-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; " +
        "connect-src 'self' ws: wss:; img-src 'self' data: https:; frame-ancestors 'none'"

internal fun ApplicationCall.applyCompanionSecurityHeaders() {
    response.header("Content-Security-Policy", COMPANION_CSP)
    response.header("X-Frame-Options", "DENY")
    response.header("X-Content-Type-Options", "nosniff")
    response.header("Referrer-Policy", "no-referrer")
    response.header(HttpHeaders.CacheControl, "no-store")
}
