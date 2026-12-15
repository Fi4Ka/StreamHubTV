package tv.streamhub.feature.companion

import android.util.Log
import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.PlatformAuthToken
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.network.NetworkClientFactory

private typealias ChatSenderHandler = suspend (Channel, String, PlatformAuthToken) -> Result<Unit>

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
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val httpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(),
) {
    private val lifecycleMutex = Mutex()
    private val secureRandom = SecureRandom()
    private val silentHandler = CoroutineExceptionHandler { _, _ -> }
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + silentHandler)
    internal val serverPort: Int get() = port
    private val activePin = AtomicReference("")
    internal val activeLanIp = AtomicReference<String?>(null)
    private val activeChannelRef = AtomicReference<CompanionActiveChannel?>(null)
    private val activePlaybackSourceRef = AtomicReference<PlaybackSource?>(null)
    private val chatSenderRef = AtomicReference<ChatSenderHandler> { channel, _, _ ->
        Result.failure(
            UnsupportedOperationException("Отправка чата не настроена для ${channel.platform.displayName}"),
        )
    }
    private val channelEmotesRef = AtomicReference<() -> List<CompanionEmoteOption>> { emptyList() }
    private val diagnosticsRef = AtomicReference<() -> String> { "{}" }
    internal val pkceBridgeRef = AtomicReference(CompanionPkceBridge())
    internal val pkceSessions = PkceSessionStore(clockMs = clockMs)
    private val privateListeningProxy = PrivateListeningProxyRegistry()
    private val idleStopJobRef = AtomicReference<Job?>(null)
    private val pendingStopJobRef = AtomicReference<Job?>(null)
    private var server: EmbeddedServer<*, *>? = null
    private var engineJob: Job? = null

    private val mutableState = MutableStateFlow(CompanionServerState(port = port))
    val state: StateFlow<CompanionServerState> = mutableState.asStateFlow()

    private val mutableCommands = MutableSharedFlow<CompanionRemoteCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<CompanionRemoteCommand> = mutableCommands.asSharedFlow()

    private val privateAudioHub = PrivateAudioHub { count ->
        if (count > 0) {
            idleStopJobRef.getAndSet(null)?.cancel()
            cancelPendingStop()
        } else if (mutableState.value.isRunning && mutableState.value.connectedClients == 0) {
            scheduleIdleAutoStop()
        }
    }

    val activePrivateAudioClientCount: StateFlow<Int> = privateAudioHub.activeAudioClients

    private val wsHub = CompanionWsHub { count ->
        mutableState.update { current ->
            if (current.isRunning) current.copy(connectedClients = count) else current
        }
        if (count > 0) {
            idleStopJobRef.getAndSet(null)?.cancel()
            cancelPendingStop()
        } else if (mutableState.value.isRunning && privateAudioHub.activeAudioClients.value == 0) {
            scheduleIdleAutoStop()
        }
    }

    fun publishPrivateAudioPacket(packet: ByteArray) {
        if (!mutableState.value.isRunning || packet.isEmpty()) return
        privateAudioHub.publish(packet)
    }

    fun setActiveChannel(active: CompanionActiveChannel?) {
        val previous = activeChannelRef.getAndSet(active)
        if (active == null || previous?.channel?.id != active.channel.id ||
            previous.channel.platform != active.channel.platform
        ) {
            privateListeningProxy.clear()
        }
        if (active == null) {
            activePlaybackSourceRef.set(null)
            mutableState.update { it.copy(privateListeningEnabled = false) }
        }
        if (previous != active) {
            notifyStateChanged()
        }
    }

    fun setActivePlaybackSource(source: PlaybackSource?) {
        val prev = activePlaybackSourceRef.getAndSet(source)
        if (prev?.url != source?.url) {
            privateListeningProxy.clear()
        }
    }

    fun togglePrivateListening(): Boolean {
        var nextState = false
        mutableState.update { current ->
            val hasActiveTarget = activePlaybackSourceRef.get() != null || activeChannelRef.get() != null
            nextState = !current.privateListeningEnabled && hasActiveTarget
            current.copy(privateListeningEnabled = nextState)
        }
        if (nextState) {
            cancelPendingStop()
        }
        notifyStateChanged()
        return nextState
    }

    private val chatRelayJson = Json { encodeDefaults = true }

    fun setPhoneOffloadEnabled(enabled: Boolean) {
        mutableState.update { current ->
            current.copy(phoneOffloadEnabled = enabled)
        }
        notifyStateChanged()
    }

    fun relayChatMessages(messages: List<ChatMessage>) {
        val current = mutableState.value
        if (!current.isRunning || current.connectedClients <= 0 || messages.isEmpty()) return
        val dtos = messages.takeLast(MAX_RELAY_BATCH_MESSAGES).map { msg ->
            CompanionChatMessageDto(
                id = msg.id,
                platform = msg.platform.shortBadge,
                author = msg.authorName.take(40),
                color = String.format(Locale.US, "#%06X", msg.authorColorHex.toInt() and 0xFFFFFF),
                text = msg.text.take(300),
            )
        }
        val payload = chatRelayJson.encodeToString(CompanionChatBatchEvent(messages = dtos))
        controllerScope.launch {
            wsHub.broadcastChatBatch(payload)
        }
    }

    fun notifyStateChanged() {
        if (!mutableState.value.isRunning) return
        controllerScope.launch {
            wsHub.broadcastStateUpdated()
        }
    }

    fun cancelPendingStop() {
        pendingStopJobRef.getAndSet(null)?.cancel()
    }

    fun stopAsync(delayMs: Long = 0L) {
        if (delayMs <= 0L) {
            cancelPendingStop()
            controllerScope.launch {
                stop()
            }
        } else {
            val delayedJob = controllerScope.launch {
                delay(delayMs)
                stopServer(onlyIfIdle = true)
            }
            pendingStopJobRef.getAndSet(delayedJob)?.cancel()
        }
    }

    fun setChatSender(sender: suspend (Channel, String, PlatformAuthToken) -> Result<Unit>) {
        chatSenderRef.set(sender)
    }

    fun setChannelEmotesProvider(provider: () -> List<CompanionEmoteOption>) {
        channelEmotesRef.set(provider)
    }

    fun setDiagnosticsProvider(provider: () -> String) {
        diagnosticsRef.set(provider)
    }

    fun setPkceBridge(bridge: CompanionPkceBridge) {
        pkceBridgeRef.set(bridge)
    }

    suspend fun start() {
        cancelPendingStop()
        lifecycleMutex.withLock {
            if (mutableState.value.isRunning && server != null) {
                return
            }
            val ipAddress = resolveLocalIpAddress()?.trim()?.takeIf { it.isNotEmpty() }
            if (ipAddress == null) {
                activePin.set("")
                activeLanIp.set(null)
                mutableState.value = CompanionServerState(
                    isRunning = false,
                    port = port,
                    errorMessage = NO_LAN_ERROR_MESSAGE,
                )
                return
            }

            val pin = generateSessionPin(secureRandom)
            val displayUrl = "http://$ipAddress:$port"
            CompanionRequestSecurity.invalidateLocalIpCache()
            activePin.set(pin)
            activeLanIp.set(ipAddress)

            var createdEngine: EmbeddedServer<*, *>? = null
            val startupResult = runCatching {
                val qrMatrix = QrMatrixGenerator.generate(buildQrTargetUrl(ipAddress, port, pin))
                val pinGuard = PinGuard(
                    sessionPinProvider = activePin::get,
                    clockMs = clockMs,
                    onRegeneratePin = ::regenerateSessionPin,
                )
                val engine = createCioEngine(pinGuard)
                createdEngine = engine
                engine.start(wait = false)
                withTimeout(BIND_TIMEOUT_MS) {
                    engine.engine.resolvedConnectors()
                }
                qrMatrix
            }

            startupResult.onSuccess { qrMatrix ->
                server = createdEngine
                mutableState.value = CompanionServerState(
                    isRunning = true,
                    port = port,
                    localUrl = displayUrl,
                    sessionPin = activePin.get(),
                    qrMatrix = qrMatrix,
                )
                scheduleIdleAutoStop()
            }.onFailure { error ->
                runCatching { Log.w("StreamHubCompanion", "Companion start failed", error) }
                runCatching { createdEngine?.stop(STOP_GRACE_MS, STOP_TIMEOUT_MS) }
                engineJob?.cancel()
                engineJob = null
                server = null
                activePin.set("")
                activeLanIp.set(null)
                mutableState.value = CompanionServerState(
                    isRunning = false,
                    port = port,
                    errorMessage = error.message ?: "Не удалось запустить сервер на порту $port",
                )
            }
        }
    }

    private fun createCioEngine(pinGuard: PinGuard): EmbeddedServer<*, *> {
        val job = SupervisorJob()
        engineJob = job
        val engineScope = CoroutineScope(job + Dispatchers.IO + silentHandler)
        val moduleFn = CompanionModuleFunction { app ->
            app.attributes.put(CompanionWsHubAttrKey, wsHub)
            app.attributes.put(CompanionPrivateListeningProxyAttrKey, privateListeningProxy)
            app.attributes.put(CompanionPrivateAudioHubAttrKey, privateAudioHub)
            app.attributes.put(CompanionPkceSessionsAttrKey, pkceSessions)
            app.configureCompanionRouting(
                favoritesRepository = favoritesRepository,
                settingsRepository = settingsRepository,
                authTokenRepository = authTokenRepository,
                sessionPinProvider = activePin::get,
                loadWebAssetHtml = loadWebAssetHtml,
                onRemoteCommand = { command -> mutableCommands.emit(command) },
                onEventMessage = { message ->
                    mutableState.update { current ->
                        if (current.isRunning) current.copy(lastEventMessage = message) else current
                    }
                },
                pinGuard = pinGuard,
                allowedLanIpProvider = activeLanIp::get,
                serverPort = port,
                activeChannelProvider = activeChannelRef::get,
                onSendChatMessage = { channel, text, token ->
                    chatSenderRef.get().invoke(channel, text, token)
                },
                channelEmotesProvider = { channelEmotesRef.get().invoke() },
                diagnosticsProvider = { diagnosticsRef.get().invoke() },
                httpClient = httpClient,
                activePlaybackSourceProvider = activePlaybackSourceRef::get,
                privateListeningEnabledProvider = { mutableState.value.privateListeningEnabled },
                onTogglePrivateListening = ::togglePrivateListening,
                pkceBridge = CompanionPkceBridge(
                    buildAuthorizeUrl = { platform, clientId, redirectUri, state, codeChallenge ->
                        pkceBridgeRef.get().buildAuthorizeUrl(platform, clientId, redirectUri, state, codeChallenge)
                    },
                    completeAuthorization = { platform, clientId, code, deviceId, redirectUri, codeVerifier, state ->
                        pkceBridgeRef.get().completeAuthorization(
                            platform,
                            clientId,
                            code,
                            deviceId,
                            redirectUri,
                            codeVerifier,
                            state,
                        )
                    },
                ),
            )
        }
        return engineScope.embeddedServer(
            factory = CIO,
            port = port,
            host = BIND_ALL_INTERFACES,
            parentCoroutineContext = silentHandler,
            module = moduleFn,
        )
    }

    suspend fun stop() {
        cancelPendingStop()
        stopServer(onlyIfIdle = false)
    }

    private suspend fun stopServer(onlyIfIdle: Boolean) {
        lifecycleMutex.withLock {
            if (onlyIfIdle) {
                val current = mutableState.value
                val hasClients = current.connectedClients > 0 || privateAudioHub.activeAudioClients.value > 0
                val hasPkce = pkceSessions.hasActiveSessions()
                if (current.isRunning && hasPkce && !hasClients) {
                    scheduleIdleAutoStop()
                }
                val keepRunning = !current.isRunning || current.privateListeningEnabled || hasClients || hasPkce
                if (keepRunning) return@withLock
            }
            idleStopJobRef.getAndSet(null)?.cancel()
            val activeServer = server
            val activeEngineJob = engineJob
            server = null
            engineJob = null
            activePin.set("")
            activeLanIp.set(null)
            activePlaybackSourceRef.set(null)
            privateListeningProxy.clear()
            pkceSessions.clear()
            mutableState.value = CompanionServerState(isRunning = false, port = port)
            controllerScope.launch {
                wsHub.closeAll("Companion server stopped")
                privateAudioHub.closeAll("Companion server stopped")
            }
            runCatching {
                activeServer?.stop(STOP_GRACE_MS, STOP_TIMEOUT_MS)
            }
            activeEngineJob?.cancel()
        }
    }

    internal fun scheduleIdleAutoStop() {
        val job = controllerScope.launch {
            delay(IDLE_AUTO_STOP_MS)
            stopServer(onlyIfIdle = true)
        }
        idleStopJobRef.getAndSet(job)?.cancel()
    }

    private fun regenerateSessionPin() {
        val ipAddress = activeLanIp.get()
        if (ipAddress.isNullOrBlank()) return
        var rotated = false
        mutableState.update { current ->
            if (!current.isRunning) {
                current
            } else {
                val newPin = generateUniqueNextPin(current.sessionPin, secureRandom)
                val newQrMatrix = QrMatrixGenerator.generate(buildQrTargetUrl(ipAddress, port, newPin))
                activePin.set(newPin)
                rotated = true
                current.copy(
                    sessionPin = newPin,
                    qrMatrix = newQrMatrix,
                    lastEventMessage = PIN_REGENERATED_EVENT,
                )
            }
        }
        if (rotated) {
            controllerScope.launch {
                wsHub.closeAll("Session PIN rotated")
                privateAudioHub.closeAll("Session PIN rotated")
            }
        }
    }

    companion object {
        const val NO_LAN_ERROR_MESSAGE = "Не найдено подключение к Wi-Fi / LAN"
        private const val PIN_REGENERATED_EVENT = "PIN обновлён из-за превышения попыток ввода"
        private const val BIND_ALL_INTERFACES = "0.0.0.0"
        private const val BIND_TIMEOUT_MS = 3_000L
        private const val STOP_GRACE_MS = 300L
        private const val STOP_TIMEOUT_MS = 1_000L
        private const val IDLE_AUTO_STOP_MS = 10 * 60_000L
        private const val MAX_RELAY_BATCH_MESSAGES = 25
    }
}

private const val SESSION_PIN_MIN = 100_000
private const val SESSION_PIN_SPAN = 900_000

private fun generateUniqueNextPin(previousPin: String, random: SecureRandom): String {
    var candidate = generateSessionPin(random)
    while (candidate == previousPin) {
        candidate = generateSessionPin(random)
    }
    return candidate
}

private fun generateSessionPin(random: SecureRandom): String =
    (SESSION_PIN_MIN + random.nextInt(SESSION_PIN_SPAN)).toString()

private fun buildQrTargetUrl(ipAddress: String, targetPort: Int, pin: String): String =
    "http://$ipAddress:$targetPort/#pin=$pin"

private val EXCLUDED_INTERFACE_PREFIXES = listOf("tun", "tap", "ppp", "wg", "utun", "tailscale", "docker", "veth")

internal fun detectAllLocalIpv4Addresses(): List<String> {
    val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }
        .getOrNull()
        ?.let { Collections.list(it) }
        .orEmpty()

    val candidates = mutableListOf<Inet4Address>()
    for (networkInterface in interfaces) {
        val ifaceName = networkInterface.name?.lowercase().orEmpty()
        val isExcludedVirtual = EXCLUDED_INTERFACE_PREFIXES.any { ifaceName.startsWith(it) }
        val isUsable = !isExcludedVirtual && runCatching {
            networkInterface.isUp && !networkInterface.isLoopback && !networkInterface.isVirtual
        }.getOrDefault(false)
        if (!isUsable) continue

        val addresses = Collections.list(networkInterface.inetAddresses)
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        candidates.addAll(addresses)
    }
    return candidates.mapNotNull { it.hostAddress }.distinct()
}

internal fun detectLocalIpv4Address(): String? {
    val addresses = detectAllLocalIpv4Addresses()
    return addresses.firstOrNull { it.startsWith("192.168.") }
        ?: addresses.firstOrNull { it.startsWith("10.") || it.startsWith("172.") }
        ?: addresses.firstOrNull()
}

/**
 * Dedicated single-constructor module wrapper kept from R8 lambda class merging.
 * Works around Ktor 3.0.3 `CallableUtilsKt.executeModuleFunction` calling
 * `Class.getDeclaredConstructors().single()` before falling back to `Function1.invoke`.
 */
internal class CompanionModuleFunction(
    private val configure: (Application) -> Unit,
) : (Application) -> Unit {
    override fun invoke(application: Application) {
        configure(application)
    }
}
