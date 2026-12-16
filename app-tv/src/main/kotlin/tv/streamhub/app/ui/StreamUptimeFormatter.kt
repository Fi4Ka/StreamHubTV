package tv.streamhub.app.ui

private const val SECONDS_PER_MINUTE = 60L
private const val MINUTES_PER_HOUR = 60L
private const val MILLIS_PER_SECOND = 1_000L

/**
 * Formats live stream elapsed uptime for compact TV cards, e.g. `2ч 14м`, `42м`, `<1м`.
 */
internal fun formatLiveUptimeCompact(
    startedAtEpochMs: Long?,
    nowEpochMs: Long = System.currentTimeMillis(),
): String? {
    val startMs = startedAtEpochMs?.takeIf { it > 0L } ?: return null
    val elapsedSec = ((nowEpochMs - startMs) / MILLIS_PER_SECOND).coerceAtLeast(0L)
    val totalMinutes = elapsedSec / SECONDS_PER_MINUTE
    return when {
        totalMinutes < 1L -> "<1м"
        totalMinutes < MINUTES_PER_HOUR -> "${totalMinutes}м"
        else -> {
            val hours = totalMinutes / MINUTES_PER_HOUR
            val mins = totalMinutes % MINUTES_PER_HOUR
            if (mins == 0L) "${hours}ч" else "${hours}ч ${mins}м"
        }
    }
}

/**
 * Formats live stream elapsed uptime as a ticking clock for the player HUD, e.g. `2:14:05` or `14:05`.
 */
internal fun formatLiveUptimeClock(
    startedAtEpochMs: Long?,
    nowEpochMs: Long = System.currentTimeMillis(),
): String? {
    val startMs = startedAtEpochMs?.takeIf { it > 0L } ?: return null
    val elapsedSec = ((nowEpochMs - startMs) / MILLIS_PER_SECOND).coerceAtLeast(0L)
    return formatDurationClock(elapsedSec)
}
