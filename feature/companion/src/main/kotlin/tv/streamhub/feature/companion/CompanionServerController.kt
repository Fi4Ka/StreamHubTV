package tv.streamhub.feature.companion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CompanionServerState(
    val isRunning: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val localUrl: String? = null,
) {
    companion object {
        const val DEFAULT_PORT = 8765
    }
}

/**
 * Local Wi-Fi Ktor CIO companion server controller.
 * Full HTTP/WebSocket routes and QR web panel assets are wired in Phase 3.
 */
class CompanionServerController {
    private val mutableState = MutableStateFlow(CompanionServerState())
    val state: StateFlow<CompanionServerState> = mutableState.asStateFlow()

    fun stop() {
        mutableState.value = CompanionServerState(isRunning = false)
    }
}
