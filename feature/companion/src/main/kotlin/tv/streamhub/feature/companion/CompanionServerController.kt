package tv.streamhub.feature.companion

import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.Collections
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

/**
 * Local Wi-Fi Ktor CIO companion server controller for Android TV.
 */
class CompanionServerController(
    private val favoritesRepository: FavoritesRepository,
    private val settingsRepository: SettingsRepository,
    private val authTokenRepository: AuthTokenRepository,
    private val loadWebAssetHtml: () -> String,
    private val resolveLocalIpAddress: () -> String? = ::detectLocalIpv4Address,
    private val port: Int = CompanionServerState.DEFAULT_PORT,
) {
    private val lock = Any()
    private val secureRandom = SecureRandom()
    private var server: EmbeddedServer<*, *>? = null

    private val mutableState = MutableStateFlow(CompanionServerState(port = port))
    val state: StateFlow<CompanionServerState> = mutableState.asStateFlow()

    private val mutableCommands = MutableSharedFlow<CompanionRemoteCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<CompanionRemoteCommand> = mutableCommands.asSharedFlow()

    fun start() {
        synchronized(lock) {
            if (mutableState.value.isRunning && server != null) {
                return
            }
            val pin = generateSessionPin()
            val ipAddress = resolveLocalIpAddress()?.takeIf { it.isNotBlank() } ?: FALLBACK_LOOPBACK_IP
            val qrTargetUrl = "http://$ipAddress:$port/?pin=$pin"
            val displayUrl = "http://$ipAddress:$port"

            var createdEngine: EmbeddedServer<*, *>? = null
            val startupResult = runCatching {
                verifyPortAvailable(port)
                val qrMatrix = QrMatrixGenerator.generate(qrTargetUrl)
                val engine = embeddedServer(CIO, port = port, host = BIND_ALL_INTERFACES) {
                    configureCompanionRouting(
                        favoritesRepository = favoritesRepository,
                        settingsRepository = settingsRepository,
                        authTokenRepository = authTokenRepository,
                        sessionPinProvider = { mutableState.value.sessionPin },
                        loadWebAssetHtml = loadWebAssetHtml,
                        onRemoteCommand = { command -> mutableCommands.emit(command) },
                        onClientsCountChanged = { count ->
                            mutableState.update { current ->
                                if (current.isRunning) current.copy(connectedClients = count) else current
                            }
                        },
                        onEventMessage = { message ->
                            mutableState.update { current ->
                                if (current.isRunning) current.copy(lastEventMessage = message) else current
                            }
                        },
                    )
                }
                createdEngine = engine
                mutableState.value = CompanionServerState(
                    isRunning = true,
                    port = port,
                    localUrl = displayUrl,
                    sessionPin = pin,
                    qrMatrix = qrMatrix,
                )
                engine.start(wait = false)
            }

            startupResult.onSuccess {
                server = createdEngine
            }.onFailure { error ->
                runCatching { createdEngine?.stop(STOP_GRACE_MS, STOP_TIMEOUT_MS) }
                server = null
                mutableState.value = CompanionServerState(
                    isRunning = false,
                    port = port,
                    errorMessage = error.message ?: "Не удалось запустить сервер на порту $port",
                )
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            val activeServer = server
            server = null
            mutableState.value = CompanionServerState(isRunning = false, port = port)
            runCatching {
                activeServer?.stop(STOP_GRACE_MS, STOP_TIMEOUT_MS)
            }
        }
    }

    private fun generateSessionPin(): String =
        (PIN_MIN + secureRandom.nextInt(PIN_SPAN)).toString()

    private fun verifyPortAvailable(targetPort: Int) {
        ServerSocket().use { probe ->
            probe.bind(InetSocketAddress(BIND_ALL_INTERFACES, targetPort))
        }
    }

    private companion object {
        const val BIND_ALL_INTERFACES = "0.0.0.0"
        const val FALLBACK_LOOPBACK_IP = "127.0.0.1"
        const val PIN_MIN = 1000
        const val PIN_SPAN = 9000
        const val STOP_GRACE_MS = 300L
        const val STOP_TIMEOUT_MS = 1_000L
    }
}

internal fun detectLocalIpv4Address(): String? {
    val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }
        .getOrNull()
        ?.let { Collections.list(it) }
        .orEmpty()

    val candidates = mutableListOf<Inet4Address>()
    for (networkInterface in interfaces) {
        val isUsable = runCatching {
            networkInterface.isUp && !networkInterface.isLoopback && !networkInterface.isVirtual
        }.getOrDefault(false)
        if (!isUsable) continue

        val addresses = Collections.list(networkInterface.inetAddresses)
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        candidates.addAll(addresses)
    }

    return candidates.firstOrNull { it.isSiteLocalAddress && it.hostAddress.orEmpty().startsWith("192.168.") }
        ?.hostAddress
        ?: candidates.firstOrNull { it.isSiteLocalAddress }?.hostAddress
        ?: candidates.firstOrNull()?.hostAddress
}
