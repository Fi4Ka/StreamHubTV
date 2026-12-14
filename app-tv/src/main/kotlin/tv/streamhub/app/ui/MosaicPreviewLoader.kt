package tv.streamhub.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.streamhub.core.network.AppVersionConstants

const val MOSAIC_PREVIEW_REFRESH_MS = 12_000L
const val MOSAIC_PREVIEW_WIDTH = 320
const val MOSAIC_PREVIEW_HEIGHT = 180
private const val MAX_PREVIEW_BYTES = 512 * 1024
private const val DEFAULT_TIMEOUT_SEC = 10L
private val TWITCH_SIZED_THUMB_REGEX = Regex("""-\d+x\d+(?=\.(?:jpg|jpeg|png|webp))""", RegexOption.IGNORE_CASE)

/**
 * Lightweight 320x180 RGB_565 live preview fetcher using OkHttp + [BitmapFactory] (zero extra deps, 0 GMS).
 */
class MosaicPreviewLoader(
    client: OkHttpClient? = null,
) {
    private val httpClient: OkHttpClient = client ?: defaultPreviewHttpClient()

    suspend fun load(thumbnailUrl: String?): Bitmap? {
        val resolved = resolveUrl(thumbnailUrl) ?: return null
        return withContext(Dispatchers.IO) {
            fetchAndDecode(appendCacheBuster(resolved))
                ?: fetchAndDecode(resolved)
        }
    }

    private fun fetchAndDecode(url: String): Bitmap? = runCatching {
        val request = Request.Builder()
            .url(url)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", AppVersionConstants.USER_AGENT)
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val bytes = response.body?.byteStream()?.readCappedBytes(MAX_PREVIEW_BYTES) ?: return@use null
            if (bytes.isEmpty()) null else decodePreviewBitmap(bytes)
        }
    }.getOrNull()

    private fun decodePreviewBitmap(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight)
            inDither = true
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        if (decoded.width <= MOSAIC_PREVIEW_WIDTH && decoded.height <= MOSAIC_PREVIEW_HEIGHT) {
            return decoded
        }
        val scaled = Bitmap.createScaledBitmap(decoded, MOSAIC_PREVIEW_WIDTH, MOSAIC_PREVIEW_HEIGHT, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    companion object {
        /** Rewrites Twitch template or 640x360 preview URLs to 320x180 to save RAM & bandwidth on TV boxes. */
        fun resolveUrl(raw: String?): String? {
            val url = raw?.trim().orEmpty()
            if (url.isEmpty()) return null
            val templated = url
                .replace("{width}", MOSAIC_PREVIEW_WIDTH.toString())
                .replace("{height}", MOSAIC_PREVIEW_HEIGHT.toString())
                .replace("%{width}", MOSAIC_PREVIEW_WIDTH.toString())
                .replace("%{height}", MOSAIC_PREVIEW_HEIGHT.toString())
            return if ("jtvnw.net/previews-ttv/" in templated) {
                TWITCH_SIZED_THUMB_REGEX.replace(templated, "-${MOSAIC_PREVIEW_WIDTH}x$MOSAIC_PREVIEW_HEIGHT")
            } else {
                templated
            }
        }

        fun appendCacheBuster(url: String, epochSec: Long = System.currentTimeMillis() / 1_000L): String {
            val separator = if ('?' in url) '&' else '?'
            return "$url${separator}_sh=$epochSec"
        }

        fun sampleSizeFor(width: Int, height: Int): Int {
            var sample = 1
            while (width / (sample * 2) >= MOSAIC_PREVIEW_WIDTH && height / (sample * 2) >= MOSAIC_PREVIEW_HEIGHT) {
                sample *= 2
            }
            return sample
        }

        private fun defaultPreviewHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(DEFAULT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .readTimeout(DEFAULT_TIMEOUT_SEC, TimeUnit.SECONDS)
            .build()
    }
}

private fun InputStream.readCappedBytes(limit: Int): ByteArray = use { input ->
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    while (out.size() < limit) {
        val remaining = limit - out.size()
        val read = input.read(buf, 0, minOf(buf.size, remaining))
        if (read < 0) break
        out.write(buf, 0, read)
    }
    out.toByteArray()
}

/** Reloads the live preview every [refreshMs] while [enabled]; retains last frame on transient errors. */
@Composable
fun rememberMosaicPreview(
    loader: MosaicPreviewLoader,
    url: String?,
    enabled: Boolean,
    refreshMs: Long = MOSAIC_PREVIEW_REFRESH_MS,
): State<ImageBitmap?> = produceState<ImageBitmap?>(initialValue = null, loader, url, enabled) {
    if (!enabled || url.isNullOrBlank()) {
        value = null
        return@produceState
    }
    while (true) {
        loader.load(url)?.let { bitmap -> value = bitmap.asImageBitmap() }
        delay(refreshMs)
    }
}
