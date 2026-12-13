package tv.streamhub.app.ui

import java.util.Locale
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo

/**
 * Matches a Twitch broadcaster to a simultaneous live restream on VK Video Live or Kick
 * (allowing ad-free 2K/4K video from VK/Kick while keeping the active Twitch chat).
 */
object CrossPlatformMirrorMatcher {
    private const val MIN_NORMALIZED_HANDLE_LEN = 3
    private const val MIN_PREFIX_MATCH_LEN = 4
    private const val SCORE_EXACT_HANDLE = 120
    private const val SCORE_PREFIX_HANDLE = 60
    private const val SCORE_SAME_CATEGORY = 35
    private const val SCORE_SHARED_TITLE_TOKEN = 15
    private const val SCORE_VK_PREFERENCE = 10
    private const val MIN_ACCEPT_SCORE = 95

    private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val STRIP_SUFFIXES = listOf(
        "official",
        "twitch",
        "stream",
        "gaming",
        "games",
        "live",
        "kick",
        "play",
        "tv",
        "vk",
        "gg",
    )

    fun normalizeStreamerHandle(raw: String): String {
        val compact = raw.trim().lowercase(Locale.ROOT).replace(NON_ALNUM_REGEX, "")
        if (compact.length < MIN_NORMALIZED_HANDLE_LEN) return compact
        var current = compact
        var stripped = true
        while (stripped) {
            stripped = false
            for (suffix in STRIP_SUFFIXES) {
                if (current.endsWith(suffix) && current.length - suffix.length >= MIN_NORMALIZED_HANDLE_LEN) {
                    current = current.removeSuffix(suffix)
                    stripped = true
                    break
                }
            }
        }
        return current
    }

    fun findMirrorInCandidates(
        twitchChannel: Channel,
        twitchCategory: String,
        twitchTitle: String,
        candidates: List<StreamInfo>,
    ): StreamInfo? {
        if (twitchChannel.platform != Platform.TWITCH) return null
        val targetHandles = extractHandles(twitchChannel)
        if (targetHandles.isEmpty()) return null
        val targetTitleTokens = TournamentStreamMatcher.extractTitleTokens(twitchTitle)
        return candidates
            .asSequence()
            .filter { it.channel.platform == Platform.VK_VIDEO || it.channel.platform == Platform.KICK }
            .mapNotNull { candidate ->
                val score = scoreStreamCandidate(
                    targetHandles = targetHandles,
                    targetCategory = twitchCategory,
                    targetTitleTokens = targetTitleTokens,
                    candidate = candidate,
                )
                if (score >= MIN_ACCEPT_SCORE) candidate to score else null
            }
            .sortedWith(
                compareByDescending<Pair<StreamInfo, Int>> { it.second }
                    .thenByDescending { it.first.viewerCount },
            )
            .firstOrNull()
            ?.first
    }

    fun findLiveMirrorChannel(
        twitchChannel: Channel,
        searchResults: List<Channel>,
    ): Channel? {
        if (twitchChannel.platform != Platform.TWITCH) return null
        val targetHandles = extractHandles(twitchChannel)
        if (targetHandles.isEmpty()) return null
        return searchResults
            .asSequence()
            .filter {
                it.isLive && (it.platform == Platform.VK_VIDEO || it.platform == Platform.KICK)
            }
            .firstOrNull { candidate ->
                val candidateHandles = extractHandles(candidate)
                candidateHandles.any { chHandle -> chHandle in targetHandles }
            }
    }

    private fun extractHandles(channel: Channel): Set<String> = buildSet {
        normalizeStreamerHandle(channel.slug).takeIf { it.length >= MIN_NORMALIZED_HANDLE_LEN }?.let(::add)
        normalizeStreamerHandle(channel.displayName).takeIf { it.length >= MIN_NORMALIZED_HANDLE_LEN }?.let(::add)
    }

    private fun scoreStreamCandidate(
        targetHandles: Set<String>,
        targetCategory: String,
        targetTitleTokens: Set<String>,
        candidate: StreamInfo,
    ): Int {
        val candidateHandles = extractHandles(candidate.channel)
        if (candidateHandles.isEmpty()) return 0

        val exactMatch = candidateHandles.any { it in targetHandles }
        val prefixMatch = !exactMatch && hasStrongPrefixMatch(targetHandles, candidateHandles)
        if (!exactMatch && !prefixMatch) return 0

        val sameCategory = targetCategory.isNotBlank() &&
            StreamCategoryMatcher.matches(candidate.categoryName, targetCategory)
        val sharedTitleTokens = if (targetTitleTokens.isEmpty()) {
            0
        } else {
            targetTitleTokens.intersect(TournamentStreamMatcher.extractTitleTokens(candidate.title)).size
        }

        var score = if (exactMatch) SCORE_EXACT_HANDLE else SCORE_PREFIX_HANDLE
        if (sameCategory) score += SCORE_SAME_CATEGORY
        score += (sharedTitleTokens.coerceAtMost(3) * SCORE_SHARED_TITLE_TOKEN)
        if (candidate.channel.platform == Platform.VK_VIDEO) score += SCORE_VK_PREFERENCE
        return score
    }

    private fun hasStrongPrefixMatch(targets: Set<String>, candidates: Set<String>): Boolean =
        targets.any { t ->
            t.length >= MIN_PREFIX_MATCH_LEN && candidates.any { c ->
                c.length >= MIN_PREFIX_MATCH_LEN && (c.startsWith(t) || t.startsWith(c))
            }
        }
}

internal class MirrorLookupCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private data class Entry(
        val mirror: StreamInfo?,
        val storedAtEpochMs: Long,
    )

    private val entries = LinkedHashMap<String, Entry>()

    @Synchronized
    fun getIfFresh(key: String, nowEpochMs: Long = System.currentTimeMillis()): Pair<Boolean, StreamInfo?> {
        val entry = entries[key] ?: return false to null
        if (nowEpochMs - entry.storedAtEpochMs > ttlMs) {
            entries.remove(key)
            return false to null
        }
        return true to entry.mirror
    }

    @Synchronized
    fun put(key: String, mirror: StreamInfo?, nowEpochMs: Long = System.currentTimeMillis()) {
        if (entries.size >= MAX_ENTRIES && key !in entries) {
            entries.keys.firstOrNull()?.let { entries.remove(it) }
        }
        entries[key] = Entry(mirror = mirror, storedAtEpochMs = nowEpochMs)
    }

    companion object {
        private const val DEFAULT_TTL_MS = 5 * 60_000L
        private const val MAX_ENTRIES = 64
    }
}
