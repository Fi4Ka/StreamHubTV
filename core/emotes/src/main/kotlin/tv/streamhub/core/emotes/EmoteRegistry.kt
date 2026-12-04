package tv.streamhub.core.emotes

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.Platform
import java.util.concurrent.ConcurrentHashMap

sealed interface ChatToken {
    data class Text(val text: String) : ChatToken
    data class EmoteToken(
        val emote: Emote,
        val overlays: List<Emote> = emptyList(),
    ) : ChatToken
}

/**
 * Contract for resolving global & channel emote sets (7TV v3, BTTV, FFZ)
 * and tokenizing chat messages (including zero-width emote overlays).
 */
interface EmoteRegistry {
    val revision: StateFlow<Int>

    suspend fun loadGlobalEmotes()
    suspend fun loadChannelEmotes(platform: Platform, channelId: String)
    suspend fun loadChannelEmotes(channel: Channel) {
        loadChannelEmotes(channel.platform, channel.externalUserId ?: channel.slug.ifBlank { channel.id })
    }
    fun resolveByCode(code: String): Emote?
    fun tokenize(text: String, nativeEmotes: List<Emote> = emptyList()): List<ChatToken>
    fun listAvailableEmotes(limit: Int = 48): List<Emote> = emptyList()
}

fun Emote.imageUrlForMode(mode: EmotePerformanceMode): String? = when (mode) {
    EmotePerformanceMode.DISABLED -> null
    EmotePerformanceMode.ANIMATED -> imageUrl
    EmotePerformanceMode.STATIC -> when {
        imageUrl.contains("cdn.7tv.app") && imageUrl.endsWith("/2x.webp") ->
            imageUrl.replace("/2x.webp", "/2x_static.webp")

        imageUrl.contains("cdn.betterttv.net/emote/") && !imageUrl.contains("/static/") ->
            imageUrl.replace("/2x.", "/static/2x.")

        imageUrl.contains("cdn.frankerfacez.com/emote/") && imageUrl.contains("/animated/") ->
            imageUrl.replace("/animated/", "/")

        imageUrl.contains("static-cdn.jtvnw.net/emoticons/v2/") && imageUrl.contains("/default/") ->
            imageUrl.replace("/default/", "/static/")

        else -> imageUrl
    }
}

class InMemoryEmoteRegistry : EmoteRegistry {
    private val emotesByCode = ConcurrentHashMap<String, Emote>()
    private val mutableRevision = MutableStateFlow(0)
    override val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    override suspend fun loadGlobalEmotes() = Unit

    override suspend fun loadChannelEmotes(platform: Platform, channelId: String) = Unit

    fun putAll(emotes: List<Emote>) {
        emotes.forEach { emotesByCode[it.code] = it }
        mutableRevision.value += 1
    }

    override fun resolveByCode(code: String): Emote? = emotesByCode[code]

    override fun tokenize(text: String, nativeEmotes: List<Emote>): List<ChatToken> =
        tokenizeChatMessage(text = text, nativeEmotes = nativeEmotes, resolver = ::resolveByCode)

    override fun listAvailableEmotes(limit: Int): List<Emote> =
        emotesByCode.values.take(limit.coerceAtLeast(0))
}

internal fun tokenizeChatMessage(
    text: String,
    nativeEmotes: List<Emote>,
    resolver: (String) -> Emote?,
): List<ChatToken> {
    if (text.isBlank()) return emptyList()
    val nativeByCode = nativeEmotes.associateBy { it.code }
    val result = mutableListOf<ChatToken>()
    val textBuffer = StringBuilder()

    fun flushText() {
        if (textBuffer.isNotEmpty()) {
            result += ChatToken.Text(textBuffer.toString())
            textBuffer.clear()
        }
    }

    val words = text.split(' ')
    words.forEachIndexed { index, word ->
        val emote = nativeByCode[word] ?: resolver(word)
        if (emote != null) {
            val prev = result.lastOrNull()
            if (emote.isZeroWidth && textBuffer.isBlank() && prev is ChatToken.EmoteToken) {
                textBuffer.clear()
                result[result.lastIndex] = prev.copy(overlays = prev.overlays + emote)
                if (index < words.lastIndex) textBuffer.append(' ')
            } else {
                flushText()
                result += ChatToken.EmoteToken(emote = emote)
                if (index < words.lastIndex) textBuffer.append(' ')
            }
        } else {
            if (textBuffer.isNotEmpty() && !textBuffer.endsWith(' ')) textBuffer.append(' ')
            textBuffer.append(word)
            if (index < words.lastIndex) textBuffer.append(' ')
        }
    }
    flushText()
    return result
}
