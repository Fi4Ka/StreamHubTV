package tv.streamhub.core.chatui

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import okhttp3.OkHttpClient
import tv.streamhub.core.domain.model.EmotePerformanceMode

private const val EMOTE_MEMORY_CACHE_PERCENT = 0.06
private const val EMOTE_ANIMATED_MEMORY_PERCENT = 0.04
private const val EMOTE_STATIC_MEMORY_PERCENT = 0.03
private const val EMOTE_DISK_CACHE_BYTES = 24L * 1024L * 1024L

/**
 * Shared, memory-bounded Coil [ImageLoader] instances for chat emotes.
 * Separate memory caches for animated and static loaders prevent STATIC->ANIMATED stale bitmap hits.
 */
class ChatEmoteImageLoaders(
    context: Context,
    private val okHttpClient: OkHttpClient,
) {
    private val appContext = context.applicationContext

    private val animatedMemoryCacheLazy = lazy {
        MemoryCache.Builder(appContext)
            .maxSizePercent(EMOTE_ANIMATED_MEMORY_PERCENT)
            .build()
    }

    private val staticMemoryCacheLazy = lazy {
        MemoryCache.Builder(appContext)
            .maxSizePercent(EMOTE_STATIC_MEMORY_PERCENT)
            .build()
    }

    private val sharedDiskCache: DiskCache by lazy {
        DiskCache.Builder()
            .directory(appContext.cacheDir.resolve("emote_images"))
            .maxSizeBytes(EMOTE_DISK_CACHE_BYTES)
            .build()
    }

    val animated: ImageLoader by lazy {
        createChatEmoteImageLoader(
            context = appContext,
            emoteMode = EmotePerformanceMode.ANIMATED,
            okHttpClient = okHttpClient,
            sharedMemoryCache = animatedMemoryCacheLazy.value,
            sharedDiskCache = sharedDiskCache,
        )
    }

    val static: ImageLoader by lazy {
        createChatEmoteImageLoader(
            context = appContext,
            emoteMode = EmotePerformanceMode.STATIC,
            okHttpClient = okHttpClient,
            sharedMemoryCache = staticMemoryCacheLazy.value,
            sharedDiskCache = sharedDiskCache,
        )
    }

    fun forMode(mode: EmotePerformanceMode): ImageLoader = when (mode) {
        EmotePerformanceMode.ANIMATED -> animated
        EmotePerformanceMode.STATIC,
        EmotePerformanceMode.DISABLED,
        -> static
    }

    fun clearMemoryCache() {
        if (animatedMemoryCacheLazy.isInitialized()) {
            animatedMemoryCacheLazy.value.clear()
        }
        if (staticMemoryCacheLazy.isInitialized()) {
            staticMemoryCacheLazy.value.clear()
        }
    }
}

/**
 * Creates a memory-bounded Coil [ImageLoader] tuned for 1.5-2 GB RAM Android TV devices.
 */
fun createChatEmoteImageLoader(
    context: Context,
    emoteMode: EmotePerformanceMode,
    okHttpClient: OkHttpClient? = null,
    sharedMemoryCache: MemoryCache? = null,
    sharedDiskCache: DiskCache? = null,
): ImageLoader {
    val appContext = context.applicationContext
    return ImageLoader.Builder(appContext)
        .apply {
            if (okHttpClient != null) {
                okHttpClient(okHttpClient)
            }
        }
        .allowRgb565(true)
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
            sharedMemoryCache ?: MemoryCache.Builder(appContext)
                .maxSizePercent(EMOTE_MEMORY_CACHE_PERCENT)
                .build()
        }
        .diskCache {
            sharedDiskCache ?: DiskCache.Builder()
                .directory(appContext.cacheDir.resolve("emote_images"))
                .maxSizeBytes(EMOTE_DISK_CACHE_BYTES)
                .build()
        }
        .build()
}

@Composable
fun rememberChatEmoteImageLoader(
    emoteMode: EmotePerformanceMode,
    okHttpClient: OkHttpClient? = null,
): ImageLoader {
    val context = LocalContext.current
    val loader = remember(context.applicationContext, emoteMode, okHttpClient) {
        createChatEmoteImageLoader(context, emoteMode, okHttpClient)
    }
    DisposableEffect(loader) {
        onDispose { loader.shutdown() }
    }
    return loader
}
