package tv.streamhub.app.ui

import java.util.Locale
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.VodChatMessage

data class HypeMoment(
    val id: String,
    val timestampEpochMs: Long,
    val intensity: Float,
    val topToken: String,
    val messageCount: Int,
)

/**
 * Pure local chat-velocity hype detector (zero servers).
 * Uses a 5-second rolling window + EWMA baseline to catch live clutch/hype spikes
 * so TV viewers can jump back with 1 click ("Что я пропустил?").
 */
class ChatHypeDetector(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private data class WeightedEvent(
        val timestampMs: Long,
        val weight: Float,
        val hypeToken: String?,
    )

    private val windowEvents = ArrayDeque<WeightedEvent>()
    private val detectedMoments = ArrayList<HypeMoment>()
    private var ewmaBaseline: Float = INITIAL_BASELINE_SCORE
    private var lastTriggerAtMs: Long = 0L
    private var warmupUntilMs: Long = 0L

    fun reset() {
        windowEvents.clear()
        detectedMoments.clear()
        ewmaBaseline = INITIAL_BASELINE_SCORE
        lastTriggerAtMs = 0L
        warmupUntilMs = clockMs() + WARMUP_WINDOW_MS
    }

    fun recentMoments(): List<HypeMoment> {
        val cutoff = clockMs() - MOMENT_RETENTION_MS
        detectedMoments.removeAll { it.timestampEpochMs < cutoff }
        return detectedMoments.toList()
    }

    fun ingestBatch(messages: List<ChatMessage>): HypeMoment? {
        if (messages.isEmpty()) return null
        val now = clockMs()
        pruneWindow(now)

        val liveMessages = messages.filter { msg ->
            val ts = msg.timestampEpochMs
            ts <= REAL_EPOCH_THRESHOLD_MS || (now - ts) <= MAX_BACKFILL_AGE_MS
        }
        if (liveMessages.isEmpty()) return null

        liveMessages.forEach { msg ->
            val (weight, token) = scoreMessage(msg.text)
            windowEvents.addLast(WeightedEvent(timestampMs = now, weight = weight, hypeToken = token))
        }

        val currentScore = windowEvents.fold(0f) { acc, ev -> acc + ev.weight }
        val threshold = maxOf(MIN_SPIKE_SCORE, ewmaBaseline * SPIKE_MULTIPLIER)
        val cooldownReady = now >= warmupUntilMs && (now - lastTriggerAtMs >= TRIGGER_COOLDOWN_MS)

        var triggered: HypeMoment? = null
        if (currentScore >= threshold && cooldownReady) {
            lastTriggerAtMs = now
            val topToken = resolveTopToken()
            val intensity = (currentScore / threshold).coerceIn(1f, 3f)
            val moment = HypeMoment(
                id = "hype_$now",
                timestampEpochMs = now,
                intensity = intensity,
                topToken = topToken,
                messageCount = windowEvents.size,
            )
            detectedMoments.add(0, moment)
            while (detectedMoments.size > MAX_SAVED_MOMENTS) {
                detectedMoments.removeAt(detectedMoments.lastIndex)
            }
            triggered = moment
        }

        val ewmaSample = minOf(currentScore, ewmaBaseline * 1.6f)
        ewmaBaseline = (EWMA_ALPHA * ewmaSample) + ((1f - EWMA_ALPHA) * ewmaBaseline)
        ewmaBaseline = ewmaBaseline.coerceAtLeast(INITIAL_BASELINE_SCORE)
        return triggered
    }

    private fun pruneWindow(nowMs: Long) {
        val cutoff = nowMs - WINDOW_MS
        while (windowEvents.isNotEmpty() && windowEvents.first().timestampMs < cutoff) {
            windowEvents.removeFirst()
        }
    }

    private fun resolveTopToken(): String {
        val counts = HashMap<String, Int>()
        windowEvents.forEach { ev ->
            val token = ev.hypeToken ?: return@forEach
            counts[token] = (counts[token] ?: 0) + 1
        }
        return counts.entries.maxByOrNull { it.value }?.key ?: "HYPE"
    }

    companion object {
        private const val WINDOW_MS = 5_000L
        private const val WARMUP_WINDOW_MS = 5_000L
        private const val MAX_BACKFILL_AGE_MS = 15_000L
        private const val REAL_EPOCH_THRESHOLD_MS = 1_000_000_000_000L
        private const val MOMENT_RETENTION_MS = 10 * 60_000L
        private const val TRIGGER_COOLDOWN_MS = 25_000L
        private const val INITIAL_BASELINE_SCORE = 4.0f
        private const val MIN_SPIKE_SCORE = 14.0f
        private const val SPIKE_MULTIPLIER = 2.5f
        private const val EWMA_ALPHA = 0.20f
        private const val MAX_SAVED_MOMENTS = 6

        private val HYPE_TOKENS = setOf(
            "pog", "poggers", "pogchamp", "kekw", "omegalul", "lul", "lulw", "clutch",
            "ace", "gg", "ez", "wtf", "insane", "holy", "nooo", "letsgo", "w", "fire",
            "гол", "эйс", "клатч", "красава", "хаха", "ахах", "жесть", "имба", "шок",
        )

        internal fun scoreMessage(text: String): Pair<Float, String?> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return 0.5f to null
            var score = 1.0f
            var matchedToken: String? = null

            val words = trimmed.split(WHITESPACE_REGEX)
            for (word in words) {
                val cleaned = word.trim('!', '?', '.', ',', ':', ';', ')', '(')
                val lower = cleaned.lowercase(Locale.ROOT)
                if (lower in HYPE_TOKENS) {
                    score += 1.2f
                    if (matchedToken == null) matchedToken = cleaned.uppercase(Locale.ROOT)
                }
            }
            if ("???" in trimmed || "!!!" in trimmed) {
                score += 0.8f
                if (matchedToken == null) matchedToken = if ("???" in trimmed) "???" else "!!!"
            }
            val letters = trimmed.filter { it.isLetter() }
            if (letters.length >= 4 && letters.all { it.isUpperCase() }) {
                score += 0.5f
            }
            return score to matchedToken
        }

        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}

/**
 * Computes a normalized 0..1 heatmap across a VOD timeline from cached VOD chat replay messages.
 */
object VodHypeHeatmapBuilder {
    const val DEFAULT_BUCKET_COUNT = 40
    private const val PEAK_THRESHOLD = 0.55f
    private const val PRE_PEAK_LEAD_MS = 15_000L
    private const val MIN_LOOKAHEAD_MS = 20_000L

    fun build(
        messages: List<VodChatMessage>,
        durationMs: Long,
        bucketCount: Int = DEFAULT_BUCKET_COUNT,
    ): List<Float> {
        if (messages.isEmpty() || durationMs <= 0L || bucketCount <= 0) return emptyList()
        val durationSec = (durationMs / 1_000L).coerceAtLeast(1L)
        val raw = FloatArray(bucketCount)
        messages.forEach { item ->
            val ratio = (item.offsetSeconds.toFloat() / durationSec.toFloat()).coerceIn(0f, 0.9999f)
            val idx = (ratio * bucketCount).toInt().coerceIn(0, bucketCount - 1)
            val (weight, _) = ChatHypeDetector.scoreMessage(item.message.text)
            raw[idx] += weight
        }
        val maxVal = raw.maxOrNull()?.takeIf { it > 0f } ?: return emptyList()
        return raw.map { (it / maxVal).coerceIn(0f, 1f) }
    }

    fun findNextPeakOffsetMs(
        currentPositionMs: Long,
        buckets: List<Float>,
        durationMs: Long,
    ): Long? {
        if (buckets.isEmpty() || durationMs <= 0L) return null
        val bucketMs = durationMs.toFloat() / buckets.size.toFloat()
        val minTargetMs = currentPositionMs + MIN_LOOKAHEAD_MS
        for (idx in buckets.indices) {
            if (buckets[idx] < PEAK_THRESHOLD) continue
            val peakCenterMs = ((idx + 0.5f) * bucketMs).toLong()
            if (peakCenterMs >= minTargetMs) {
                return (peakCenterMs - PRE_PEAK_LEAD_MS).coerceAtLeast(0L)
            }
        }
        return null
    }
}
