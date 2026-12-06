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

    @Volatile
    var bufferVersion: Long = 0L
        private set

    suspend fun syncToPositionMs(positionMs: Long): List<ChatMessage> = mutex.withLock {
        val posSec = (positionMs / 1_000L).coerceAtLeast(0L)
        val backwardSeek = initialized && posSec + BACKWARD_SEEK_TOLERANCE_SEC < lastPosSec
        val largeForwardSeek = initialized && fetchedUpToSec >= 0L && posSec > fetchedUpToSec + FORWARD_JUMP_RESET_SEC
        if (!initialized || backwardSeek || largeForwardSeek) {
            resetInternal()
            loadChunkLocked(offsetSeconds = posSec, cursor = null)
            initialized = true
        } else if (!reachedEnd && nextCursor != null && fetchedUpToSec < posSec + PREFETCH_LOOKAHEAD_SEC) {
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
        bufferVersion += 1L
    }

    private suspend fun loadChunkLocked(offsetSeconds: Long, cursor: String?) {
        val chunk = fetchChunk(offsetSeconds, cursor).getOrNull() ?: return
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
        if (chunk.nextCursor == null || chunk.messages.isEmpty()) {
            reachedEnd = true
        }
    }

    companion object {
        private const val BACKWARD_SEEK_TOLERANCE_SEC = 3L
        private const val FORWARD_JUMP_RESET_SEC = 45L
        private const val PREFETCH_LOOKAHEAD_SEC = 45L
        private const val MAX_BUFFERED_ITEMS = 600
    }
}
