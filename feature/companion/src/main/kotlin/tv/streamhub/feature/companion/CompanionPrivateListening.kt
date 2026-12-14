package tv.streamhub.feature.companion

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
internal data class PrivateListeningStatusResponse(
    val enabled: Boolean,
    val hasActiveStream: Boolean,
    val channelName: String = "",
    val streamPath: String = "/api/private-listening/stream.m3u8",
    val wsAudioPath: String = "/ws/audio",
)

internal data class ProxiedSegmentTarget(
    val url: String,
    val headers: Map<String, String>,
)

/**
 * SSRF-proof bounded whitelist registry for Night Mode Private Listening HLS proxy.
 * Rejects non-HTTPS, loopback/LAN/link-local hosts, and strips headers across origins.
 */
internal class PrivateListeningProxyRegistry(
    private val maxEntries: Int = MAX_PROXY_ENTRIES,
) {
    private val lock = Any()
    private val counter = AtomicLong(1L)
    private val entries = LinkedHashMap<String, ProxiedSegmentTarget>()

    fun register(
        url: String,
        headers: Map<String, String>,
        originHost: String? = null,
    ): String? {
        val clean = url.trim()
        val host = extractPublicHttpsHost(clean) ?: return null
        val scopedHeaders = scopeProxyHeaders(headers, targetHost = host, originHost = originHost)
        synchronized(lock) {
            val existing = entries.entries.firstOrNull { it.value.url == clean }?.key
            if (existing != null) return existing
            if (entries.size >= maxEntries) {
                entries.keys.firstOrNull()?.let { entries.remove(it) }
            }
            val key = "s${counter.getAndIncrement()}"
            entries[key] = ProxiedSegmentTarget(url = clean, headers = scopedHeaders)
            return key
        }
    }

    fun resolve(key: String?): ProxiedSegmentTarget? {
        val clean = key?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        synchronized(lock) {
            return entries[clean]
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    fun rewriteHlsPlaylist(
        rawPlaylist: String,
        baseUrl: String,
        headers: Map<String, String>,
        pin: String,
    ): String {
        val baseUri = runCatching { URI(baseUrl) }.getOrNull() ?: return rawPlaylist
        val manifestHost = baseUri.host?.trim()?.lowercase(Locale.ROOT)
        val encodedPin = URLEncoder.encode(pin, "UTF-8")
        return rawPlaylist.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> rewriteAttributeUris(line, baseUri, headers, manifestHost, encodedPin)
                else -> {
                    val resolved = resolveUrl(baseUri, trimmed)
                    val key = resolved?.let { register(it, headers, manifestHost) }
                    if (key != null) "/api/private-listening/seg?k=$key&pin=$encodedPin" else line
                }
            }
        }
    }

    private fun rewriteAttributeUris(
        line: String,
        baseUri: URI,
        headers: Map<String, String>,
        manifestHost: String?,
        encodedPin: String,
    ): String = URI_ATTR_REGEX.replace(line) { match ->
        val rawTarget = match.groupValues[1]
        val resolved = resolveUrl(baseUri, rawTarget)
        val key = resolved?.let { register(it, headers, manifestHost) }
        if (key != null) """URI="/api/private-listening/seg?k=$key&pin=$encodedPin"""" else match.value
    }

    private fun resolveUrl(baseUri: URI, candidate: String): String? = runCatching {
        baseUri.resolve(candidate).toString()
    }.getOrNull()

    companion object {
        private const val MAX_PROXY_ENTRIES = 160
        private val URI_ATTR_REGEX = Regex("""URI="([^"]+)"""")
    }
}

private const val MAX_PROXY_MANIFEST_BYTES = 512 * 1024
private const val MAX_PROXY_SEGMENT_BYTES = 8 * 1024 * 1024
private const val MAX_PROXY_REDIRECTS = 3
private const val STREAM_BUFFER_BYTES = 16 * 1024
private val HLS_CONTENT_TYPE = ContentType("application", "vnd.apple.mpegurl")
private val IPV4_REGEX = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")
private val SAFE_SUBDOMAIN_HEADERS = setOf("referer", "origin", "user-agent")

private fun scopeProxyHeaders(
    headers: Map<String, String>,
    targetHost: String,
    originHost: String?,
): Map<String, String> {
    if (originHost == null || targetHost.equals(originHost, ignoreCase = true)) return headers
    if (sharesRegistrableDomain(targetHost, originHost)) {
        return headers.filterKeys { it.lowercase(Locale.ROOT) in SAFE_SUBDOMAIN_HEADERS }
    }
    return emptyMap()
}

private fun sharesRegistrableDomain(hostA: String, hostB: String): Boolean {
    val partsA = hostA.lowercase(Locale.ROOT).split('.')
    val partsB = hostB.lowercase(Locale.ROOT).split('.')
    if (partsA.size < 2 || partsB.size < 2) return false
    return partsA[partsA.lastIndex] == partsB[partsB.lastIndex] &&
        partsA[partsA.lastIndex - 1] == partsB[partsB.lastIndex - 1]
}

internal fun createSafeProxyHttpClient(baseClient: OkHttpClient): OkHttpClient =
    baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

internal fun extractPublicHttpsHost(rawUrl: String): String? {
    val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
    val isHttps = uri.scheme?.equals("https", ignoreCase = true) == true
    val host = uri.host?.trim()?.lowercase(Locale.ROOT)?.removePrefix("[")?.removeSuffix("]")
    val blocked = !isHttps || host.isNullOrEmpty() || isForbiddenLocalHostName(host)
    return if (blocked) null else host
}

private fun isForbiddenLocalHostName(host: String): Boolean {
    val hasLocalSuffix = host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".internal")
    if (host == "localhost" || hasLocalSuffix) {
        return true
    }
    if (IPV4_REGEX.matches(host)) {
        return isForbiddenIpv4Literal(host)
    }
    if (host.contains(':')) {
        return host == "::1" || host == "::" || host.startsWith("fe80:") ||
            host.startsWith("fc") || host.startsWith("fd")
    }
    return false
}

private fun isForbiddenIpv4Literal(host: String): Boolean {
    val octets = host.split('.').mapNotNull { it.toIntOrNull() }
    if (octets.size != 4 || octets.any { it !in 0..255 }) return true
    val a = octets[0]
    val b = octets[1]
    return a == 0 || a == 10 || a == 127 || a >= 224 ||
        (a == 169 && b == 254) ||
        (a == 172 && b in 16..31) ||
        (a == 192 && b == 168) ||
        (a == 100 && b in 64..127)
}

private fun isPublicResolvedHost(rawUrl: String): Boolean {
    val host = extractPublicHttpsHost(rawUrl) ?: return false
    val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return false
    if (addresses.isEmpty()) return false
    return addresses.all { addr ->
        !addr.isAnyLocalAddress &&
            !addr.isLoopbackAddress &&
            !addr.isLinkLocalAddress &&
            !addr.isSiteLocalAddress &&
            !addr.isMulticastAddress &&
            !isForbiddenIpv4LiteralIfV4(addr)
    }
}

private fun isForbiddenIpv4LiteralIfV4(addr: InetAddress): Boolean {
    val text = addr.hostAddress ?: return true
    return IPV4_REGEX.matches(text) && isForbiddenIpv4Literal(text)
}

internal suspend fun ApplicationCall.handleTogglePrivateListening(ctx: CompanionRouteContext) {
    val active = ctx.activeChannelProvider()
    val hasStream = ctx.activePlaybackSourceProvider() != null || active != null
    val enabled = ctx.onTogglePrivateListening()
    ctx.onEventMessage(
        if (enabled) "🎧 Ночной режим: звук переведён на телефон" else "🔊 Звук возвращён на ТВ",
    )
    ctx.wsHub.broadcastStateUpdated()
    respondJson(
        HttpStatusCode.OK,
        PrivateListeningStatusResponse(
            enabled = enabled,
            hasActiveStream = hasStream,
            channelName = active?.channel?.displayName.orEmpty(),
        ),
    )
}

internal suspend fun ApplicationCall.handlePrivateListeningManifest(ctx: CompanionRouteContext) {
    val source = ctx.activePlaybackSourceProvider()
    if (source == null) {
        respondJson(HttpStatusCode.Conflict, ErrorResponse("Откройте стрим на ТВ для ночного режима"))
        return
    }
    val pin = request.headers["X-Companion-Pin"]?.trim()?.takeIf { it.isNotEmpty() }
        ?: request.queryParameters["pin"]?.trim().orEmpty()
    val fetched = fetchUpstreamText(ctx.proxyHttpClient, source.url, source.headers)
    if (fetched == null) {
        respondJson(HttpStatusCode.BadGateway, ErrorResponse("Не удалось получить HLS-манифест потока"))
        return
    }
    val rewritten = ctx.privateListeningProxy.rewriteHlsPlaylist(
        rawPlaylist = fetched.first,
        baseUrl = fetched.second,
        headers = source.headers,
        pin = pin,
    )
    respondText(text = rewritten, contentType = HLS_CONTENT_TYPE, status = HttpStatusCode.OK)
}

internal suspend fun ApplicationCall.handlePrivateListeningSegment(ctx: CompanionRouteContext) {
    val key = request.queryParameters["k"]
    val target = ctx.privateListeningProxy.resolve(key)
    if (target == null) {
        respondJson(HttpStatusCode.NotFound, ErrorResponse("Сегмент не найден или устарел"))
        return
    }
    val isPlaylist = target.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
    if (isPlaylist) {
        val pin = request.headers["X-Companion-Pin"]?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.queryParameters["pin"]?.trim().orEmpty()
        val fetched = fetchUpstreamText(ctx.proxyHttpClient, target.url, target.headers)
        if (fetched == null) {
            respondJson(HttpStatusCode.BadGateway, ErrorResponse("Не удалось загрузить плейлист"))
            return
        }
        val rewritten = ctx.privateListeningProxy.rewriteHlsPlaylist(
            rawPlaylist = fetched.first,
            baseUrl = fetched.second,
            headers = target.headers,
            pin = pin,
        )
        respondText(text = rewritten, contentType = HLS_CONTENT_TYPE, status = HttpStatusCode.OK)
        return
    }
    streamUpstreamSegment(ctx.proxyHttpClient, target.url, target.headers)
}

private suspend fun fetchUpstreamText(
    client: OkHttpClient,
    url: String,
    headers: Map<String, String>,
): Pair<String, String>? = withContext(Dispatchers.IO) {
    val response = executeSafeUpstreamGet(client, url, headers) ?: return@withContext null
    response.use { res ->
        val body = res.body ?: return@use null
        if (body.contentLength() > MAX_PROXY_MANIFEST_BYTES) return@use null
        val text = readBoundedUtf8(body.byteStream(), MAX_PROXY_MANIFEST_BYTES) ?: return@use null
        text to res.request.url.toString()
    }
}

private fun executeSafeUpstreamGet(
    client: OkHttpClient,
    initialUrl: String,
    initialHeaders: Map<String, String>,
): okhttp3.Response? {
    var currentUrl = initialUrl
    var currentHeaders = initialHeaders
    val initialHost = extractPublicHttpsHost(initialUrl)
    var finalResponse: okhttp3.Response? = null
    var hop = 0
    var active = true
    while (active && hop <= MAX_PROXY_REDIRECTS) {
        val res = if (isPublicResolvedHost(currentUrl)) {
            runCatching { client.newCall(buildUpstreamRequest(currentUrl, currentHeaders)).execute() }.getOrNull()
        } else {
            null
        }
        if (res == null) {
            active = false
        } else if (res.code in 301..308 && hop < MAX_PROXY_REDIRECTS) {
            val location = res.header("Location")?.trim()
            res.close()
            val resolved = location?.let { loc -> runCatching { URI(currentUrl).resolve(loc).toString() }.getOrNull() }
            val nextHost = resolved?.let(::extractPublicHttpsHost)
            if (resolved != null && nextHost != null) {
                currentHeaders = scopeProxyHeaders(initialHeaders, nextHost, initialHost)
                currentUrl = resolved
                hop += 1
            } else {
                active = false
            }
        } else {
            if (res.isSuccessful && res.body != null) finalResponse = res else res.close()
            active = false
        }
    }
    return finalResponse
}

private fun readBoundedUtf8(input: java.io.InputStream, maxBytes: Int): String? {
    val buffer = ByteArray(STREAM_BUFFER_BYTES)
    val out = ByteArrayOutputStream(minOf(maxBytes, STREAM_BUFFER_BYTES))
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray().toString(Charsets.UTF_8)
}

private suspend fun ApplicationCall.streamUpstreamSegment(
    client: OkHttpClient,
    url: String,
    headers: Map<String, String>,
) {
    val upstream = withContext(Dispatchers.IO) {
        val res = executeSafeUpstreamGet(client, url, headers) ?: return@withContext null
        val len = res.body?.contentLength() ?: -1L
        if (len > MAX_PROXY_SEGMENT_BYTES) {
            res.close()
            null
        } else {
            res
        }
    }
    if (upstream == null) {
        respondJson(HttpStatusCode.BadGateway, ErrorResponse("Не удалось загрузить сегмент"))
        return
    }
    val rawType = upstream.header("Content-Type").orEmpty().substringBefore(';').trim()
    val contentType = runCatching { ContentType.parse(rawType) }
        .getOrDefault(ContentType.Application.OctetStream)
    upstream.use { res ->
        val input = res.body?.byteStream() ?: return@use
        respondOutputStream(contentType = contentType, status = HttpStatusCode.OK) {
            withContext(Dispatchers.IO) {
                val buf = ByteArray(STREAM_BUFFER_BYTES)
                var copied = 0L
                var read = input.read(buf)
                while (read >= 0 && copied + read <= MAX_PROXY_SEGMENT_BYTES) {
                    write(buf, 0, read)
                    copied += read
                    read = input.read(buf)
                }
            }
        }
    }
}

private fun buildUpstreamRequest(url: String, headers: Map<String, String>): Request =
    Request.Builder()
        .url(url)
        .apply { headers.forEach { (k, v) -> header(k, v) } }
        .get()
        .build()
