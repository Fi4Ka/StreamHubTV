package tv.streamhub.app.system

import android.os.Build
import java.util.ArrayDeque
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class RedactedDiagnosticsSnapshot(
    val appVersion: String,
    val androidSdk: Int,
    val deviceModel: String,
    val heapUsedMb: Long,
    val heapMaxMb: Long,
    val recentEvents: List<String>,
)

/**
 * Thread-safe, strictly token-free ring buffer for TV diagnostic log export via QR Companion.
 */
class AppDiagnosticsCollector(
    private val appVersion: String,
    private val maxEvents: Int = MAX_EVENTS,
) {
    private val lock = Any()
    private val events = ArrayDeque<String>(maxEvents)
    private val json = Json { prettyPrint = true }

    fun record(event: String) {
        val clean = event.replace("\r", " ").replace("\n", " ").trim().take(MAX_EVENT_CHARS)
        if (clean.isEmpty()) return
        synchronized(lock) {
            if (events.size >= maxEvents) {
                events.removeFirst()
            }
            events.addLast("[${System.currentTimeMillis()}] $clean")
        }
    }

    fun exportRedactedJson(): String {
        val runtime = Runtime.getRuntime()
        val heapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / BYTES_PER_MB
        val heapMaxMb = runtime.maxMemory() / BYTES_PER_MB
        val snapshotEvents = synchronized(lock) { events.toList() }
        return json.encodeToString(
            RedactedDiagnosticsSnapshot(
                appVersion = appVersion,
                androidSdk = Build.VERSION.SDK_INT,
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                heapUsedMb = heapUsedMb,
                heapMaxMb = heapMaxMb,
                recentEvents = snapshotEvents,
            ),
        )
    }

    companion object {
        private const val MAX_EVENTS = 60
        private const val MAX_EVENT_CHARS = 180
        private const val BYTES_PER_MB = 1024L * 1024L
    }
}
