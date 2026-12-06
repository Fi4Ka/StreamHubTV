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
 * Thread-safe per-client-IP PIN verifier with brute-force rate limiting and automatic PIN rotation.
 *
 * - After [LOCKOUT_THRESHOLD] (5) failed attempts from one IP: locks out only that IP with HTTP 429 for 30s
 *   so another device on the same LAN cannot DoS the TV owner.
 * - After [REGENERATE_THRESHOLD] (15) failed attempts from one IP (or [GLOBAL_REGENERATE_THRESHOLD] across all IPs):
 *   rotates the session PIN & QR code.
 */
class PinGuard(
    private val sessionPinProvider: () -> String,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val onRegeneratePin: () -> Unit = {},
) {
    private data class ClientAttemptState(
        var windowFailedAttempts: Int = 0,
        var totalFailedAttempts: Int = 0,
        var lockedUntilEpochMs: Long = 0L,
    )

    private val lock = Any()
    private val clientStates = LinkedHashMap<String, ClientAttemptState>()
    private var globalFailedAttempts = 0

    sealed interface Decision {
        data object Allowed : Decision
        data object Unauthorized : Decision
        data class RateLimited(val retryAfterSeconds: Int = LOCKOUT_RETRY_AFTER_SECONDS) : Decision
    }

    fun verify(providedPin: String?, clientKey: String = DEFAULT_CLIENT_KEY): Decision {
        var shouldRegenerate = false
        val normalizedKey = clientKey.trim().ifEmpty { DEFAULT_CLIENT_KEY }
        val decision = synchronized(lock) {
            val now = clockMs()
            val expected = sessionPinProvider().trim()
            val candidate = providedPin?.trim().orEmpty()
            val isMatch = expected.isNotEmpty() && constantTimeEquals(expected, candidate)
            val bucket = getOrCreateBucketLocked(normalizedKey)

            if (now < bucket.lockedUntilEpochMs) {
                if (!isMatch) {
                    bucket.totalFailedAttempts += 1
                    globalFailedAttempts += 1
                    if (shouldRotatePinLocked(bucket)) {
                        resetAllLocked()
                        shouldRegenerate = true
                    }
                }
                Decision.RateLimited(LOCKOUT_RETRY_AFTER_SECONDS)
            } else {
                if (bucket.lockedUntilEpochMs != 0L) {
                    bucket.lockedUntilEpochMs = 0L
                    bucket.windowFailedAttempts = 0
                }
                evaluateUnlockedAttemptLocked(bucket, isMatch, now).also {
                    if (shouldRotatePinLocked(bucket)) {
                        resetAllLocked()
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
            resetAllLocked()
        }
    }

    private fun getOrCreateBucketLocked(clientKey: String): ClientAttemptState {
        val existing = clientStates[clientKey]
        if (existing != null) return existing
        if (clientStates.size >= MAX_TRACKED_CLIENTS) {
            val oldestKey = clientStates.keys.firstOrNull()
            if (oldestKey != null) clientStates.remove(oldestKey)
        }
        return ClientAttemptState().also { clientStates[clientKey] = it }
    }

    private fun evaluateUnlockedAttemptLocked(
        bucket: ClientAttemptState,
        isMatch: Boolean,
        nowEpochMs: Long,
    ): Decision = if (isMatch) {
        bucket.windowFailedAttempts = 0
        bucket.totalFailedAttempts = 0
        bucket.lockedUntilEpochMs = 0L
        Decision.Allowed
    } else {
        bucket.windowFailedAttempts += 1
        bucket.totalFailedAttempts += 1
        globalFailedAttempts += 1
        if (bucket.windowFailedAttempts >= LOCKOUT_THRESHOLD) {
            bucket.lockedUntilEpochMs = nowEpochMs + LOCKOUT_DURATION_MS
        }
        Decision.Unauthorized
    }

    private fun shouldRotatePinLocked(bucket: ClientAttemptState): Boolean =
        bucket.totalFailedAttempts >= REGENERATE_THRESHOLD ||
            globalFailedAttempts >= GLOBAL_REGENERATE_THRESHOLD

    private fun resetAllLocked() {
        clientStates.clear()
        globalFailedAttempts = 0
    }

    private fun constantTimeEquals(expected: String, actual: String): Boolean =
        MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8),
        )

    companion object {
        const val LOCKOUT_THRESHOLD = 5
        const val REGENERATE_THRESHOLD = 15
        const val GLOBAL_REGENERATE_THRESHOLD = 30
        const val LOCKOUT_RETRY_AFTER_SECONDS = 30
        const val LOCKOUT_DURATION_MS = 30_000L
        private const val MAX_TRACKED_CLIENTS = 64
        private const val DEFAULT_CLIENT_KEY = "default"
    }
}

internal object CompanionRequestSecurity {
    private const val LOCAL_IP_CACHE_TTL_MS = 20_000L
    private val localIpCacheLock = Any()
    private var cachedLocalIps: List<String> = emptyList()
    private var cachedLocalIpsAtMs: Long = 0L

    private val mutatingMethods = setOf(
        HttpMethod.Post,
        HttpMethod.Delete,
        HttpMethod.Put,
        HttpMethod.Patch,
    )

    fun invalidateLocalIpCache() {
        synchronized(localIpCacheLock) {
            cachedLocalIpsAtMs = 0L
        }
    }

    private fun getCachedLocalIpv4Addresses(): List<String> {
        val now = System.currentTimeMillis()
        synchronized(localIpCacheLock) {
            if (cachedLocalIpsAtMs > 0L && now - cachedLocalIpsAtMs < LOCAL_IP_CACHE_TTL_MS) {
                return cachedLocalIps
            }
            val detected = detectAllLocalIpv4Addresses()
            cachedLocalIps = detected
            cachedLocalIpsAtMs = now
            return detected
        }
    }

    fun isTrustedHostAndOrigin(
        call: ApplicationCall,
        isWebSocketPath: Boolean,
        allowedLanIp: String?,
        serverPort: Int,
    ): Boolean {
        val allowedHostNames = buildAllowedHostNames(allowedLanIp)
        val allowTestPort80 = call.request.local.serverPort == 80
        val allowedHostHeaders = buildAllowedHostHeaders(allowedHostNames, serverPort, allowTestPort80)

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
        getCachedLocalIpv4Addresses().forEach { add(it.lowercase(Locale.ROOT)) }
    }

    private fun buildAllowedHostHeaders(
        allowedHostNames: Set<String>,
        serverPort: Int,
        allowTestPort80: Boolean = false,
    ): Set<String> = buildSet {
        for (host in allowedHostNames) {
            add(host)
            add("$host:$serverPort")
        }
        if (allowTestPort80) {
            add("localhost:80")
        }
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
