package tv.streamhub.feature.companion

import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.Platform

data class CompanionActiveChannel(
    val channel: Channel,
    val title: String,
)

data class CompanionEmoteOption(
    val code: String,
    val imageUrl: String,
)

enum class CompanionPlayerAction {
    PLAY_PAUSE,
    CHAT_CYCLE,
    ZAP_PREV,
    ZAP_NEXT,
    LAST_CHANNEL,
    REWIND_30S,
    STATS_TOGGLE,
    AUDIO_BOOST,
    PHONE_OFFLOAD_TOGGLE,
    PRIVATE_LISTENING_TOGGLE,
    CLOSE_PLAYER,
}

/**
 * Pure boolean QR code matrix rendered directly on a Compose Canvas (no GMS, low RAM).
 */
data class QrCodeMatrix(
    val size: Int,
    val modules: BooleanArray,
) {
    fun isDark(x: Int, y: Int): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrCodeMatrix) return false
        return size == other.size && modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int = 31 * size + modules.contentHashCode()
}

data class CompanionServerState(
    val isRunning: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val localUrl: String? = null,
    val sessionPin: String = "",
    val qrMatrix: QrCodeMatrix? = null,
    val connectedClients: Int = 0,
    val phoneOffloadEnabled: Boolean = false,
    val privateListeningEnabled: Boolean = false,
    val lastEventMessage: String? = null,
    val errorMessage: String? = null,
) {
    companion object {
        const val DEFAULT_PORT = 8765
    }
}

sealed interface CompanionRemoteCommand {
    data class OpenChannel(val platform: Platform, val slug: String, val displayName: String) : CompanionRemoteCommand
    data class RunSearch(val query: String) : CompanionRemoteCommand
    data class PlayerControl(val action: CompanionPlayerAction) : CompanionRemoteCommand
}
