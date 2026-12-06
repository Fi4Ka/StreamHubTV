package tv.streamhub.feature.companion

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.streamhub.core.domain.model.PlaybackSource

@Serializable
internal data class PrivateListeningStatusResponse(
    val enabled: Boolean,
    val hasActiveStream: Boolean,
    val channelName: String = "",
    val streamPath: String = "/api/private-listening/stream.m3u8",
)

internal data class ProxiedSegmentTarget(
    val url: String,
    val headers: Map<String, String>,
)

/**
 * SSRF-proof bounded whitelist registry for Night Mode Private Listening HLS proxy.
 * Only URLs directly parsed from the active TV stream's HLS playlist are ever registered and proxied.
 */
internal class PrivateListeningProxyRegistry(
    private val maxEntries: Int = MAX_PROXY_ENTRIES,
) {
    private val lock = Any()
    private val counter = AtomicLong(1L)
    private val entries = LinkedHashMap<String, ProxiedSegmentTarget>()

    fun register(url: String, headers: Map<String, String>): String? {
        val clean = url.trim()
        if (!clean.startsWith("https://", ignoreCase = true)) return null
        synchronized(lock) {
            val existing = entries.entries.firstOrNull { it.value.url == clean }?.key
            if (existing != null) return existing
            if (entries.size >= maxEntries) {
                val oldest = entries.keys.firstOrNull()
                if (oldest != null) entries.remove(oldest)
            }
            val key = "s${counter.getAndIncrement()}"
            entries[key] = ProxiedSegmentTarget(url = clean, headers = headers)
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
        val encodedPin = URLEncoder.encode(pin, "UTF-8")
        return rawPlaylist.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> rewriteAttributeUris(line, baseUri, headers, encodedPin)
                else -> {
                    val resolved = resolveUrl(baseUri, trimmed)
                    val key = resolved?.let { register(it, headers) }
                    if (key != null) "/api/private-listening/seg?k=$key&pin=$encodedPin" else line
                }
            }
        }
    }

    private fun rewriteAttributeUris(
        line: String,
        baseUri: URI,
        headers: Map<String, String>,
        encodedPin: String,
    ): String = URI_ATTR_REGEX.replace(line) { match ->
        val rawTarget = match.groupValues[1]
        val resolved = resolveUrl(baseUri, rawTarget)
        val key = resolved?.let { register(it, headers) }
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

private const val MAX_PROXY_SEGMENT_BYTES = 8 * 1024 * 1024
private val HLS_CONTENT_TYPE = ContentType("application", "vnd.apple.mpegurl")

internal suspend fun ApplicationCall.handleTogglePrivateListening(ctx: CompanionRouteContext) {
    val active = ctx.activeChannelProvider()
    val hasStream = ctx.activePlaybackSourceProvider() != null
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
    val fetched = fetchUpstreamText(ctx.httpClient, source.url, source.headers)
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
        val fetched = fetchUpstreamText(ctx.httpClient, target.url, target.headers)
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
    val bytesAndType = fetchUpstreamBytes(ctx.httpClient, target.url, target.headers)
    if (bytesAndType == null) {
        respondJson(HttpStatusCode.BadGateway, ErrorResponse("Не удалось загрузить сегмент"))
        return
    }
    respondBytes(
        bytes = bytesAndType.first,
        contentType = bytesAndType.second,
        status = HttpStatusCode.OK,
    )
}

private suspend fun fetchUpstreamText(
    client: OkHttpClient,
    url: String,
    headers: Map<String, String>,
): Pair<String, String>? = withContext(Dispatchers.IO) {
    runCatching {
        val req = buildUpstreamRequest(url, headers)
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val body = res.body?.string().orEmpty()
            val finalUrl = res.request.url.toString()
            body to finalUrl
        }
    }.getOrNull()
}

private suspend fun fetchUpstreamBytes(
    client: OkHttpClient,
    url: String,
    headers: Map<String, String>,
): Pair<ByteArray, ContentType>? = withContext(Dispatchers.IO) {
    runCatching {
        val req = buildUpstreamRequest(url, headers)
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return@use null
            val len = res.body?.contentLength() ?: -1L
            if (len > MAX_PROXY_SEGMENT_BYTES) return@use null
            val bytes = res.body?.bytes() ?: return@use null
            if (bytes.size > MAX_PROXY_SEGMENT_BYTES) return@use null
            val rawType = res.header("Content-Type").orEmpty().substringBefore(';').trim()
            val contentType = runCatching { ContentType.parse(rawType) }
                .getOrDefault(ContentType.Application.OctetStream)
            bytes to contentType
        }
    }.getOrNull()
}

private fun buildUpstreamRequest(url: String, headers: Map<String, String>): Request =
    Request.Builder()
        .url(url)
        .apply { headers.forEach { (k, v) -> header(k, v) } }
        .get()
        .build()
