package tv.streamhub.core.emotes

import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.Platform
import java.util.concurrent.ConcurrentHashMap

/**
 * Contract for resolving global & channel emote sets (7TV v3, BTTV, FFZ).
 * Full network resolvers and memory-bounded disk caching are implemented in Phase 2.
 */
interface EmoteRegistry {
    suspend fun loadGlobalEmotes()
    suspend fun loadChannelEmotes(platform: Platform, channelId: String)
    fun resolveByCode(code: String): Emote?
}

class InMemoryEmoteRegistry : EmoteRegistry {
    private val emotesByCode = ConcurrentHashMap<String, Emote>()

    override suspend fun loadGlobalEmotes() = Unit

    override suspend fun loadChannelEmotes(platform: Platform, channelId: String) = Unit

    fun putAll(emotes: List<Emote>) {
        emotes.forEach { emotesByCode[it.code] = it }
    }

    override fun resolveByCode(code: String): Emote? = emotesByCode[code]
}
