package tv.streamhub.app.ui

import tv.streamhub.core.domain.model.StreamInfo

const val MOSAIC_SLOT_COUNT = 4
const val MOSAIC_COLUMNS = 2

private const val HYPE_CHAT_RATE_PER_SEC = 3f
private const val HYPE_MIN_VIEWER_JUMP = 50
private const val HYPE_VIEWER_JUMP_PERCENT = 8

/**
 * Pure hype heuristic: chat velocity (messages/sec) or a viewer-count spike between two polls.
 */
fun detectHype(prevViewers: Int, viewers: Int, chatRate: Float): Boolean {
    if (chatRate >= HYPE_CHAT_RATE_PER_SEC) return true
    if (prevViewers <= 0) return false
    val jump = viewers - prevViewers
    val threshold = maxOf(HYPE_MIN_VIEWER_JUMP, prevViewers * HYPE_VIEWER_JUMP_PERCENT / 100)
    return jump >= threshold
}

/**
 * Immutable 4-cell state helper for the KF-4 2x2 tournament mosaic.
 * Supports autofill from live favorites + top live streams, slot replacement, and hype evaluation.
 */
data class MosaicQuadState(
    val slots: List<StreamInfo?> = List(MOSAIC_SLOT_COUNT) { null },
    val activeIndex: Int = 0,
    val hypeSlots: Set<Int> = emptySet(),
    val previousViewerCounts: Map<String, Int> = emptyMap(),
) {
    fun withActive(index: Int): MosaicQuadState =
        copy(activeIndex = index.coerceIn(0, MOSAIC_SLOT_COUNT - 1))

    fun withSlot(index: Int, stream: StreamInfo?): MosaicQuadState {
        if (index !in 0 until MOSAIC_SLOT_COUNT) return this
        val updated = normalizeMosaicSlots(slots).toMutableList().apply { this[index] = stream }
        return copy(slots = updated)
    }

    /**
     * Refreshes slot metadata from the latest live catalog and computes [hypeSlots] via [detectHype].
     */
    fun refreshMetrics(
        latestLive: List<StreamInfo> = emptyList(),
        chatRatesBySlot: Map<Int, Float> = emptyMap(),
    ): MosaicQuadState {
        val liveByKey = latestLive.associateBy(::mosaicStreamKey)
        val normalized = normalizeMosaicSlots(slots)
        val updatedSlots = normalized.map { current ->
            current?.let { liveByKey[mosaicStreamKey(it)] ?: it }
        }
        val nextHype = mutableSetOf<Int>()
        val nextPrev = previousViewerCounts.toMutableMap()
        updatedSlots.forEachIndexed { index, stream ->
            if (stream != null) {
                val key = mosaicStreamKey(stream)
                val prev = previousViewerCounts[key] ?: stream.viewerCount
                val chatRate = chatRatesBySlot[index] ?: 0f
                if (detectHype(prevViewers = prev, viewers = stream.viewerCount, chatRate = chatRate)) {
                    nextHype += index
                }
                nextPrev[key] = stream.viewerCount
            }
        }
        return copy(
            slots = updatedSlots,
            hypeSlots = nextHype,
            previousViewerCounts = nextPrev,
        )
    }

    companion object {
        /**
         * Fills 4 cells: live favorites first (sorted by viewers), then top live streams.
         * Duplicates by platform + canonical channel id are dropped.
         */
        fun autofill(
            topLive: List<StreamInfo>,
            favoritesLive: List<StreamInfo> = emptyList(),
            preferredFirst: StreamInfo? = null,
        ): MosaicQuadState {
            val ordered = buildList {
                if (preferredFirst != null) add(preferredFirst)
                addAll(favoritesLive.sortedByDescending { it.viewerCount })
                addAll(topLive.sortedByDescending { it.viewerCount })
            }
            val picked = ordered.distinctBy(::mosaicStreamKey).take(MOSAIC_SLOT_COUNT)
            val slots = List(MOSAIC_SLOT_COUNT) { picked.getOrNull(it) }
            val initialCounts = picked.associate { mosaicStreamKey(it) to it.viewerCount }
            return MosaicQuadState(
                slots = slots,
                activeIndex = 0,
                previousViewerCounts = initialCounts,
            )
        }
    }
}

/** Normalizes any slot list into an exact 4-cell list padded with nulls. */
fun normalizeMosaicSlots(slots: List<StreamInfo?>): List<StreamInfo?> =
    List(MOSAIC_SLOT_COUNT) { index -> slots.getOrNull(index) }

/** Moves focus on a 2x2 grid; stays in place at the border. */
fun moveMosaicFocus(index: Int, dx: Int, dy: Int): Int {
    val safeIndex = index.coerceIn(0, MOSAIC_SLOT_COUNT - 1)
    val col = (safeIndex % MOSAIC_COLUMNS + dx).coerceIn(0, MOSAIC_COLUMNS - 1)
    val row = (safeIndex / MOSAIC_COLUMNS + dy).coerceIn(0, MOSAIC_COLUMNS - 1)
    return row * MOSAIC_COLUMNS + col
}

private fun mosaicStreamKey(stream: StreamInfo): String =
    "${stream.channel.platform.name}:${stream.channel.canonicalId}"
