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
        !isAnimated -> imageUrl

        !staticImageUrl.isNullOrBlank() -> staticImageUrl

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

private const val EMOTE_BOUNDARY_PUNCTUATION = ".,!?;:()[]\"'«»"

private data class ResolvedWordEmote(
    val prefix: String,
    val emote: Emote,
    val suffix: String,
)

private fun resolveWordWithPunctuation(
    word: String,
    nativeByCode: Map<String, Emote>,
    resolver: (String) -> Emote?,
): ResolvedWordEmote? {
    if (word.isEmpty()) return null
    val exact = nativeByCode[word] ?: resolver(word)
    if (exact != null) return ResolvedWordEmote(prefix = "", emote = exact, suffix = "")

    val start = word.indexOfFirst { it !in EMOTE_BOUNDARY_PUNCTUATION }
    val end = word.indexOfLast { it !in EMOTE_BOUNDARY_PUNCTUATION }
    return if (start >= 0 && (start > 0 || end < word.lastIndex)) {
        val core = word.substring(start, end + 1)
        (nativeByCode[core] ?: resolver(core))?.let { emote ->
            ResolvedWordEmote(
                prefix = word.substring(0, start),
                emote = emote,
                suffix = word.substring(end + 1),
            )
        }
    } else {
        null
    }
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

    val words = text.split(' ')
    words.forEachIndexed { index, word ->
        val resolved = resolveWordWithPunctuation(word, nativeByCode, resolver)
        if (resolved != null) {
            appendResolvedEmoteToken(resolved, result, textBuffer)
        } else {
            appendPlainWord(word, textBuffer)
        }
        if (index < words.lastIndex) textBuffer.append(' ')
    }
    flushPendingText(textBuffer, result)
    return result
}

private fun appendResolvedEmoteToken(
    resolved: ResolvedWordEmote,
    result: MutableList<ChatToken>,
    textBuffer: StringBuilder,
) {
    val emote = resolved.emote
    val prev = result.lastOrNull()
    val canStackOverlay = resolved.prefix.isEmpty() &&
        emote.isZeroWidth &&
        textBuffer.isBlank() &&
        prev is ChatToken.EmoteToken
    if (canStackOverlay) {
        textBuffer.clear()
        val prevEmote = prev as ChatToken.EmoteToken
        result[result.lastIndex] = prevEmote.copy(overlays = prevEmote.overlays + emote)
    } else {
        if (resolved.prefix.isNotEmpty()) {
            appendPlainWord(resolved.prefix, textBuffer)
        }
        flushPendingText(textBuffer, result)
        result += ChatToken.EmoteToken(emote = emote)
    }
    if (resolved.suffix.isNotEmpty()) {
        textBuffer.append(resolved.suffix)
    }
}

private fun appendPlainWord(word: String, textBuffer: StringBuilder) {
    if (textBuffer.isNotEmpty() && !textBuffer.endsWith(' ')) {
        textBuffer.append(' ')
    }
    textBuffer.append(word)
}

private fun flushPendingText(textBuffer: StringBuilder, result: MutableList<ChatToken>) {
    if (textBuffer.isNotEmpty()) {
        result += ChatToken.Text(textBuffer.toString())
        textBuffer.clear()
    }
}
