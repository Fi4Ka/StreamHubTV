package tv.streamhub.core.emotes

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.network.NetworkClientFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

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
    private val channelEmotes = ConcurrentHashMap<String, Emote>()

    override suspend fun loadGlobalEmotes() = supervisorScope {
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

        val merged = LinkedHashMap<String, Emote>(ffzList.size + bttvList.size + sevenTvList.size)
        ffzList.forEach { merged[it.code] = it }
        bttvList.forEach { merged[it.code] = it }
        sevenTvList.forEach { merged[it.code] = it }

        if (merged.isNotEmpty()) {
            globalEmotes.clear()
            globalEmotes.putAll(merged)
        }
    }

    override suspend fun loadChannelEmotes(platform: Platform, channelId: String) = supervisorScope {
        channelEmotes.clear()
        val cleanId = channelId.trim()
        if (platform != Platform.TWITCH || cleanId.isEmpty()) {
            return@supervisorScope
        }

        val sevenTvDeferred = async(ioDispatcher) {
            fetchNetworkSafe(
                url = "$sevenTvBaseUrl/users/twitch/$cleanId",
                parser = EmoteParsers::parseSevenTvChannelEmotes,
            )
        }
        val bttvDeferred = async(ioDispatcher) {
            fetchNetworkSafe(
                url = "$bttvBaseUrl/cached/users/twitch/$cleanId",
                parser = EmoteParsers::parseBttvChannelEmotes,
            )
        }
        val ffzDeferred = async(ioDispatcher) {
            fetchNetworkSafe(
                url = "$ffzBaseUrl/room/id/$cleanId",
                parser = EmoteParsers::parseFfzRoomEmotes,
            )
        }

        val ffzList = ffzDeferred.await()
        val bttvList = bttvDeferred.await()
        val sevenTvList = sevenTvDeferred.await()

        val merged = LinkedHashMap<String, Emote>(ffzList.size + bttvList.size + sevenTvList.size)
        ffzList.forEach { merged[it.code] = it }
        bttvList.forEach { merged[it.code] = it }
        sevenTvList.forEach { merged[it.code] = it }
        channelEmotes.putAll(merged)
    }

    override fun resolveByCode(code: String): Emote? =
        channelEmotes[code] ?: globalEmotes[code]

    override fun tokenize(text: String, nativeEmotes: List<Emote>): List<ChatToken> =
        tokenizeChatMessage(text = text, nativeEmotes = nativeEmotes, resolver = ::resolveByCode)

    private suspend fun fetchCachedOrNetwork(
        cacheFileName: String,
        url: String,
        parser: (String) -> List<Emote>,
    ): List<Emote> = withContext(ioDispatcher) {
        val cacheFile = resolveCacheFile(cacheFileName)
        val freshCachedJson = readFreshCache(cacheFile)
        if (freshCachedJson != null) {
            val cachedParsed = runCatching { parser(freshCachedJson) }.getOrNull()
            if (!cachedParsed.isNullOrEmpty()) {
                return@withContext cachedParsed
            }
        }

        val networkJson = runCatching { executeGet(url) }.getOrNull()
        if (!networkJson.isNullOrBlank()) {
            val parsed = runCatching { parser(networkJson) }.getOrNull()
            if (parsed != null) {
                writeCacheSafe(cacheFile, networkJson)
                return@withContext parsed
            }
        }

        val staleJson = readStaleCache(cacheFile)
        if (staleJson != null) {
            return@withContext runCatching { parser(staleJson) }.getOrDefault(emptyList())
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
        }.getOrDefault(emptyList())
    }

    private fun resolveCacheFile(fileName: String): File? =
        cacheDir?.resolve(CACHE_SUBDIR)?.resolve(fileName)

    private fun readFreshCache(file: File?): String? {
        if (file == null || !file.isFile) return null
        val ageMs = clockMs() - file.lastModified()
        if (ageMs < 0L || ageMs > CACHE_TTL_MS) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun readStaleCache(file: File?): String? {
        if (file == null || !file.isFile) return null
        return runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun writeCacheSafe(file: File?, content: String) {
        if (file == null) return
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(content)
            file.setLastModified(clockMs())
        }
    }

    private fun executeGet(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Emote API HTTP ${response.code} for $url")
            }
            return body
        }
    }

    companion object {
        const val CACHE_TTL_MS: Long = 6L * 60L * 60L * 1000L
        private const val CACHE_SUBDIR = "emotes"
        const val DEFAULT_SEVENTV_BASE_URL = "https://7tv.io/v3"
        const val DEFAULT_BTTV_BASE_URL = "https://api.betterttv.net/3"
        const val DEFAULT_FFZ_BASE_URL = "https://api.frankerfacez.com/v1"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Android TV) AppleWebKit/537.36 StreamHubTV/0.1"
    }
}
