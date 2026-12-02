package tv.streamhub.core.chatui

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import tv.streamhub.core.domain.model.EmotePerformanceMode

private const val EMOTE_MEMORY_CACHE_PERCENT = 0.08
private const val EMOTE_DISK_CACHE_BYTES = 32L * 1024L * 1024L

/**
 * Creates a memory-bounded Coil [ImageLoader] tuned for 1.5-2 GB RAM Android TV devices.
 */
fun createChatEmoteImageLoader(
    context: Context,
    emoteMode: EmotePerformanceMode,
): ImageLoader {
    val appContext = context.applicationContext
    return ImageLoader.Builder(appContext)
        .crossfade(false)
        .components {
            if (emoteMode == EmotePerformanceMode.ANIMATED) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
        }
        .memoryCache {
            MemoryCache.Builder(appContext)
                .maxSizePercent(EMOTE_MEMORY_CACHE_PERCENT)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(appContext.cacheDir.resolve("emote_images"))
                .maxSizeBytes(EMOTE_DISK_CACHE_BYTES)
                .build()
        }
        .build()
}

@Composable
fun rememberChatEmoteImageLoader(emoteMode: EmotePerformanceMode): ImageLoader {
    val context = LocalContext.current
    return remember(context.applicationContext, emoteMode) {
        createChatEmoteImageLoader(context, emoteMode)
    }
}
