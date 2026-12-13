package tv.streamhub.core.emotes

import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.network.AppVersionConstants
import tv.streamhub.core.network.NetworkClientFactory
import tv.streamhub.core.network.executeAsync
import tv.streamhub.core.network.readBoundedUtf8

/**
 * Production [EmoteRegistry] resolving 7TV v3, BetterTTV v3, and FrankerFaceZ v1 emotes
 * with a 6-hour disk JSON cache tuned for low-RAM Android TV devices.
 *
 * Collision priority: Native > Channel (7TV > BTTV > FFZ) > Global 7TV > Global BTTV > Global FFZ.
 */
class DefaultEmoteRegistry(
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
    private val cacheDir: File? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val sevenTvBaseUrl: String = DEFAULT_SEVENTV_BASE_URL,
    private val bttvBaseUrl: String = DEFAULT_BTTV_BASE_URL,
    private val ffzBaseUrl: String = DEFAULT_FFZ_BASE_URL,
) : EmoteRegistry {

    private val globalEmotes = ConcurrentHashMap<String, Emote>()

    @Volatile
    private var channelEmotes: Map<String, Emote> = emptyMap()
    private val channelLoadGeneration = AtomicLong(0L)
    private val mutableRevision = MutableStateFlow(0)

    override val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    override suspend fun loadGlobalEmotes() {
        supervisorScope {
            val sevenTvDeferred = async(ioDispatcher) {
                fetchCachedOrNetwork(
                    cacheFileName = "7tv_global.json",
                    url = "$sevenTvBaseUrl/emote-sets/global",
                    parser = EmoteParsers::parseSevenTvGlobalSet,
                )
            }
            val bttvDeferred = async(ioDispatcher) {
                fetchCachedOrNetwork(
                    cacheFileName = "bttv_global.json",
                    url = "$bttvBaseUrl/cached/emotes/global",
                    parser = EmoteParsers::parseBttvGlobalEmotes,
                )
            }
            val ffzDeferred = async(ioDispatcher) {
                fetchCachedOrNetwork(
                    cacheFileName = "ffz_global.json",
                    url = "$ffzBaseUrl/set/global",
                    parser = EmoteParsers::parseFfzGlobalEmotes,
                )
            }

            val ffzList = ffzDeferred.await()
            val bttvList = bttvDeferred.await()
            val sevenTvList = sevenTvDeferred.await()

            val merged = mergeChannelOrGlobalSets(ffzList, bttvList, sevenTvList)
            if (merged.isNotEmpty()) {
                globalEmotes.clear()
                globalEmotes.putAll(merged)
                mutableRevision.update { it + 1 }
            }
        }
    }

    override suspend fun loadChannelEmotes(channel: Channel) {
        val extId = channel.externalUserId?.trim()?.takeIf { it.isNotEmpty() }
        val fallbackNumericId = channel.id.trim().takeIf { it.isNumericId() }
        val slug = channel.slug.ifBlank { channel.id }.trim()
        loadChannelEmotesInternal(
            platform = channel.platform,
            externalUserId = extId ?: fallbackNumericId,
            slug = slug,
        )
    }

    override suspend fun loadChannelEmotes(platform: Platform, channelId: String) {
        val cleanId = channelId.trim()
        val numericId = cleanId.takeIf { it.isNumericId() }
        loadChannelEmotesInternal(
            platform = platform,
            externalUserId = numericId,
            slug = cleanId,
        )
    }

    private suspend fun loadChannelEmotesInternal(
        platform: Platform,
        externalUserId: String?,
        slug: String,
    ) {
        val generation = channelLoadGeneration.incrementAndGet()
        val merged = when (platform) {
            Platform.TWITCH -> fetchTwitchChannelEmotes(externalUserId, slug)
            Platform.KICK -> fetchKickChannelEmotes(externalUserId)
            Platform.VK_VIDEO -> emptyMap()
        }
        if (channelLoadGeneration.get() != generation) return
        val hadPrevious = channelEmotes.isNotEmpty()
        channelEmotes = merged
        if (hadPrevious || merged.isNotEmpty()) {
            mutableRevision.update { it + 1 }
        }
    }

    private suspend fun fetchTwitchChannelEmotes(
        externalUserId: String?,
        slug: String,
    ): Map<String, Emote> = supervisorScope {
        val cleanExtId = externalUserId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanExtId != null) {
            val sevenTvDeferred = async(ioDispatcher) {
                fetchNetworkSafe(
                    url = "$sevenTvBaseUrl/users/twitch/$cleanExtId",
                    parser = EmoteParsers::parseSevenTvChannelEmotes,
                )
            }
            val bttvDeferred = async(ioDispatcher) {
                fetchNetworkSafe(
                    url = "$bttvBaseUrl/cached/users/twitch/$cleanExtId",
                    parser = EmoteParsers::parseBttvChannelEmotes,
                )
            }
            val ffzDeferred = async(ioDispatcher) {
                fetchNetworkSafe(
                    url = "$ffzBaseUrl/room/id/$cleanExtId",
                    parser = EmoteParsers::parseFfzRoomEmotes,
                )
            }
            mergeChannelOrGlobalSets(ffzDeferred.await(), bttvDeferred.await(), sevenTvDeferred.await())
        } else {
            val cleanSlug = slug.trim().lowercase(Locale.ROOT)
            if (cleanSlug.isEmpty()) {
                emptyMap()
            } else {
                val encodedSlug = URLEncoder.encode(cleanSlug, "UTF-8")
                val ffzList = fetchNetworkSafe(
                    url = "$ffzBaseUrl/room/$encodedSlug",
                    parser = EmoteParsers::parseFfzRoomEmotes,
                )
                mergeChannelOrGlobalSets(ffzList, emptyList(), emptyList())
            }
        }
    }

    private suspend fun fetchKickChannelEmotes(externalUserId: String?): Map<String, Emote> {
        val numericId = externalUserId?.trim()?.takeIf { it.isNumericId() } ?: return emptyMap()
        val sevenTvList = fetchNetworkSafe(
            url = "$sevenTvBaseUrl/users/kick/$numericId",
            parser = EmoteParsers::parseSevenTvChannelEmotes,
        )
        return mergeChannelOrGlobalSets(emptyList(), emptyList(), sevenTvList)
    }

    private fun mergeChannelOrGlobalSets(
        ffzList: List<Emote>,
        bttvList: List<Emote>,
        sevenTvList: List<Emote>,
    ): Map<String, Emote> {
        val merged = LinkedHashMap<String, Emote>(ffzList.size + bttvList.size + sevenTvList.size)
        ffzList.forEach { merged[it.code] = it }
        bttvList.forEach { merged[it.code] = it }
        sevenTvList.forEach { merged[it.code] = it }
        return merged
    }

    private fun String.isNumericId(): Boolean = isNotEmpty() && all(Char::isDigit)

    override fun resolveByCode(code: String): Emote? =
        channelEmotes[code] ?: globalEmotes[code]

    override fun tokenize(text: String, nativeEmotes: List<Emote>): List<ChatToken> =
        tokenizeChatMessage(text = text, nativeEmotes = nativeEmotes, resolver = ::resolveByCode)

    override fun listAvailableEmotes(limit: Int): List<Emote> {
        val safeLimit = limit.coerceAtLeast(0)
        if (safeLimit == 0) return emptyList()
        val combined = LinkedHashMap<String, Emote>(safeLimit)
        for ((code, emote) in channelEmotes) {
            if (!emote.isZeroWidth) {
                combined[code] = emote
                if (combined.size >= safeLimit) return combined.values.toList()
            }
        }
        for ((code, emote) in globalEmotes) {
            if (!emote.isZeroWidth && code !in combined) {
                combined[code] = emote
                if (combined.size >= safeLimit) break
            }
        }
        return combined.values.toList()
    }

    private suspend fun fetchCachedOrNetwork(
        cacheFileName: String,
        url: String,
        parser: (String) -> List<Emote>,
    ): List<Emote> = withContext(ioDispatcher) {
        val cacheFile = resolveCacheFile(cacheFileName)
        val freshCachedJson = readFreshCache(cacheFile)
        val cachedParsed = freshCachedJson?.let { raw ->
            runCatching { parser(raw) }.rethrowCancellation().getOrNull()
        }
        if (!cachedParsed.isNullOrEmpty()) {
            return@withContext cachedParsed
        }

        val networkJson = runCatching { executeGet(url) }.rethrowCancellation().getOrNull()
        val parsedNetwork = networkJson?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { parser(raw) }.rethrowCancellation().getOrNull()
        }
        if (parsedNetwork != null) {
            writeCacheSafe(cacheFile, networkJson)
            return@withContext parsedNetwork
        }

        val staleJson = readStaleCache(cacheFile)
        if (staleJson != null) {
            return@withContext runCatching { parser(staleJson) }
                .rethrowCancellation()
                .getOrDefault(emptyList())
        }
        emptyList()
    }

    private suspend fun fetchNetworkSafe(
        url: String,
        parser: (String) -> List<Emote>,
    ): List<Emote> = withContext(ioDispatcher) {
        runCatching {
            val raw = executeGet(url)
            parser(raw)
        }.rethrowCancellation().getOrDefault(emptyList())
    }

    private fun resolveCacheFile(fileName: String): File? =
        cacheDir?.resolve(CACHE_SUBDIR)?.resolve(fileName)

    private fun readFreshCache(file: File?): String? {
        if (file == null || !file.isFile) return null
        val ageMs = clockMs() - file.lastModified()
        if (ageMs < 0L || ageMs > CACHE_TTL_MS) return null
        return runCatching { file.readText() }
            .rethrowCancellation()
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    private fun readStaleCache(file: File?): String? {
        if (file == null || !file.isFile) return null
        return runCatching { file.readText() }
            .rethrowCancellation()
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    private fun writeCacheSafe(file: File?, content: String) {
        if (file == null) return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(content)
            file.setLastModified(clockMs())
        }.rethrowCancellation()
    }

    private suspend fun executeGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", AppVersionConstants.USER_AGENT)
            .get()
            .build()

        return httpClient.newCall(request).executeAsync().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Emote API HTTP ${response.code} for $url")
            }
            response.body?.readBoundedUtf8(MAX_EMOTE_PAYLOAD_BYTES).orEmpty()
        }
    }

    companion object {
        const val CACHE_TTL_MS: Long = 6L * 60L * 60L * 1000L
        const val MAX_EMOTE_PAYLOAD_BYTES: Int = 2 * 1024 * 1024
        private const val CACHE_SUBDIR = "emotes"
        const val DEFAULT_SEVENTV_BASE_URL = "https://7tv.io/v3"
        const val DEFAULT_BTTV_BASE_URL = "https://api.betterttv.net/3"
        const val DEFAULT_FFZ_BASE_URL = "https://api.frankerfacez.com/v1"
    }
}

private fun <T> Result<T>.rethrowCancellation(): Result<T> =
    onFailure { if (it is CancellationException) throw it }
