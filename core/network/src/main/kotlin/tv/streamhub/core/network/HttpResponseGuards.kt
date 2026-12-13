package tv.streamhub.core.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.ResponseBody

private const val DEFAULT_MAX_HTTP_PAYLOAD_BYTES = 2 * 1024 * 1024
private const val MAX_PREALLOC_BYTES = 64 * 1024
private const val READ_BUFFER_SIZE = 8 * 1024

/**
 * Reads an HTTP [ResponseBody] as UTF-8 (or declared charset) while enforcing a strict [maxBytes]
 * ceiling before allocating a full UTF-16 [String], preventing OutOfMemoryError on 96-128 MB TV heaps.
 */
fun ResponseBody.readBoundedUtf8(maxBytes: Int = DEFAULT_MAX_HTTP_PAYLOAD_BYTES): String {
    require(maxBytes > 0) { "maxBytes must be positive" }
    val declaredLength = contentLength()
    if (declaredLength > maxBytes) {
        throw IOException("Ответ сервера превышает лимит ($declaredLength > $maxBytes байт)")
    }
    val charset = contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val initialCapacity = if (declaredLength in 1..MAX_PREALLOC_BYTES.toLong()) {
        declaredLength.toInt()
    } else {
        READ_BUFFER_SIZE
    }
    val output = ByteArrayOutputStream(initialCapacity.coerceAtMost(maxBytes))
    byteStream().use { input ->
        val chunk = ByteArray(READ_BUFFER_SIZE)
        var totalBytes = 0
        while (true) {
            val read = input.read(chunk)
            if (read == -1) break
            totalBytes += read
            if (totalBytes > maxBytes) {
                throw IOException("Ответ сервера превышает допустимый размер ($maxBytes байт)")
            }
            output.write(chunk, 0, read)
        }
    }
    return output.toByteArray().toString(charset).removePrefix("\uFEFF")
}

/**
 * Coroutine-friendly OkHttp execution that cancels the underlying socket immediately when the
 * caller coroutine is cancelled (e.g. during rapid channel zapping).
 */
@OptIn(ExperimentalCoroutinesApi::class)
suspend fun Call.executeAsync(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onResponse(call: Call, response: Response) {
                cont.resume(response) { _, res, _ -> res.close() }
            }

            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isCancelled) {
                    cont.resumeWithException(e)
                }
            }
        },
    )
}

/**
 * Verifies that [raw] starts with a JSON object `{` or array `[` rather than an HTML challenge
 * or captive portal page before invoking JSON deserialization.
 */
fun ensureJsonPayload(raw: String, sourceLabel: String = "Сервер"): String {
    val firstChar = raw.firstOrNull { !it.isWhitespace() && it != '\uFEFF' }
    if (firstChar != '{' && firstChar != '[') {
        throw IOException("$sourceLabel вернул HTML/ошибку вместо данных (возможна проверка сети/Cloudflare)")
    }
    return raw
}
