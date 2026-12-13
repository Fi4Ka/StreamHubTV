package tv.streamhub.app.ui

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.VodChatChunk
import tv.streamhub.core.domain.model.VodChatMessage

/**
 * Seek-aware synchronized VOD chat replay engine.
 * Prefetches comment chunks ahead of playback position and emits messages whose
 * `offsetSeconds <= currentPositionSeconds`, resetting cleanly on backward or large forward seeks.
 */
class VodChatReplayEngine(
    private val maxVisibleMessages: Int = StreamHubViewModel.MAX_CHAT_MESSAGES,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val fetchChunk: suspend (offsetSeconds: Long, cursor: String?) -> Result<VodChatChunk>,
) {
    private val mutex = Mutex()
    private val buffered = ArrayList<VodChatMessage>()
    private val seenIds = HashSet<String>()
    private var nextCursor: String? = null
    private var initialized: Boolean = false
    private var reachedEnd: Boolean = false
    private var fetchedUpToSec: Long = -1L
    private var lastPosSec: Long = -1L
    private var lastErrorEpochMs: Long = 0L

    @Volatile
    var bufferVersion: Long = 0L
        private set

    suspend fun syncToPositionMs(positionMs: Long): List<ChatMessage> = mutex.withLock {
        val posSec = (positionMs / 1_000L).coerceAtLeast(0L)
        val needsReset = shouldResetWindow(posSec)
        val inErrorBackoff = isInErrorBackoff()
        if (!initialized || needsReset) {
            if (needsReset) resetInternal()
            if (!inErrorBackoff && loadChunkLocked(offsetSeconds = posSec, cursor = null)) {
                initialized = true
            }
        } else if (canPrefetchNext(posSec, inErrorBackoff)) {
            loadChunkLocked(offsetSeconds = posSec, cursor = nextCursor)
        }
        lastPosSec = posSec
        buffered
            .asSequence()
            .filter { it.offsetSeconds <= posSec }
            .map { it.message }
            .toList()
            .takeLast(maxVisibleMessages)
    }

    private fun shouldResetWindow(posSec: Long): Boolean {
        if (!initialized) return false
        val backwardSeek = posSec + BACKWARD_SEEK_TOLERANCE_SEC < lastPosSec
        val largeForwardSeek = fetchedUpToSec >= 0L && posSec > fetchedUpToSec + FORWARD_JUMP_RESET_SEC
        return backwardSeek || largeForwardSeek
    }

    private fun isInErrorBackoff(): Boolean =
        lastErrorEpochMs > 0L && (clockMs() - lastErrorEpochMs) < ERROR_RETRY_BACKOFF_MS

    private fun canPrefetchNext(posSec: Long, inErrorBackoff: Boolean): Boolean {
        if (inErrorBackoff || reachedEnd || nextCursor == null) return false
        return fetchedUpToSec < posSec + PREFETCH_LOOKAHEAD_SEC
    }

    suspend fun reset() = mutex.withLock {
        resetInternal()
    }

    suspend fun snapshotBufferedMessages(): List<VodChatMessage> = mutex.withLock {
        buffered.toList()
    }

    private fun resetInternal() {
        buffered.clear()
        seenIds.clear()
        nextCursor = null
        initialized = false
        reachedEnd = false
        fetchedUpToSec = -1L
        lastPosSec = -1L
        lastErrorEpochMs = 0L
        bufferVersion += 1L
    }

    private suspend fun loadChunkLocked(offsetSeconds: Long, cursor: String?): Boolean {
        val chunk = fetchChunk(offsetSeconds, cursor).getOrElse {
            lastErrorEpochMs = clockMs()
            return false
        }
        lastErrorEpochMs = 0L
        var addedAny = false
        chunk.messages.forEach { item ->
            if (seenIds.add(item.message.id)) {
                buffered += item
                addedAny = true
            }
            if (item.offsetSeconds > fetchedUpToSec) {
                fetchedUpToSec = item.offsetSeconds
            }
        }
        if (chunk.messages.isEmpty() && fetchedUpToSec < offsetSeconds) {
            fetchedUpToSec = offsetSeconds
        }
        if (addedAny) {
            bufferVersion += 1L
        }
        if (buffered.size > MAX_BUFFERED_ITEMS) {
            val dropCount = buffered.size - MAX_BUFFERED_ITEMS
            repeat(dropCount) {
                val removed = buffered.removeAt(0)
                seenIds.remove(removed.message.id)
            }
        }
        nextCursor = chunk.nextCursor
        if (chunk.nextCursor == null) {
            reachedEnd = true
        }
        return true
    }

    companion object {
        private const val BACKWARD_SEEK_TOLERANCE_SEC = 3L
        private const val FORWARD_JUMP_RESET_SEC = 45L
        private const val PREFETCH_LOOKAHEAD_SEC = 45L
        private const val MAX_BUFFERED_ITEMS = 600
        internal const val ERROR_RETRY_BACKOFF_MS = 4_000L
    }
}
