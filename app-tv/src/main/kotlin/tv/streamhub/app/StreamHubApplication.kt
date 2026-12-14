package tv.streamhub.app

import android.app.Application
import android.content.ComponentCallbacks2
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Cache
import okhttp3.OkHttpClient
import tv.streamhub.app.system.AppDiagnosticsCollector
import tv.streamhub.app.system.GitHubReleaseUpdater
import tv.streamhub.app.system.NetworkConnectivityMonitor
import tv.streamhub.app.system.TvHomeChannelPublisher
import tv.streamhub.core.chatui.ChatEmoteImageLoaders
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.AuthTokenRepository
import tv.streamhub.core.domain.repository.FamilyProfileRepository
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.domain.repository.VodProgressRepository
import tv.streamhub.core.domain.repository.WatchHistoryRepository
import tv.streamhub.core.emotes.DefaultEmoteRegistry
import tv.streamhub.core.emotes.EmoteRegistry
import tv.streamhub.core.network.AppVersionConstants
import tv.streamhub.core.network.DynamicDohDns
import tv.streamhub.core.network.NetworkClientFactory
import tv.streamhub.core.player.DeviceCodecCapabilities
import tv.streamhub.core.storage.StreamHubStorage
import tv.streamhub.feature.companion.CompanionEmoteOption
import tv.streamhub.feature.companion.CompanionPkceBridge
import tv.streamhub.feature.companion.CompanionPkceCompletionResult
import tv.streamhub.feature.companion.CompanionServerController
import tv.streamhub.provider.kick.KickOAuthClient
import tv.streamhub.provider.kick.KickProvider
import tv.streamhub.provider.twitch.TwitchDeviceAuthClient
import tv.streamhub.provider.twitch.TwitchProvider
import tv.streamhub.provider.vkvideo.VkIdOAuthClient
import tv.streamhub.provider.vkvideo.VkVideoLiveProvider

private const val COIL_MEMORY_CACHE_PERCENT = 0.10
private const val COIL_DISK_CACHE_BYTES = 32L * 1024L * 1024L
private const val OKHTTP_DISK_CACHE_BYTES = 12L * 1024L * 1024L

class AppContainer(application: Application) {
    private val storage: StreamHubStorage = StreamHubStorage(application)

    val dynamicDohDns: DynamicDohDns = DynamicDohDns()

    val sharedHttpClient: OkHttpClient = NetworkClientFactory.createOkHttpClient(dns = dynamicDohDns)
        .newBuilder()
        .cache(Cache(application.cacheDir.resolve("okhttp_cache"), OKHTTP_DISK_CACHE_BYTES))
        .build()

    val deviceCodecCapabilities: DeviceCodecCapabilities by lazy {
        DeviceCodecCapabilities.detect()
    }

    @Volatile
    private var videoCodecPreference: tv.streamhub.core.domain.model.VideoCodecPreference =
        tv.streamhub.core.domain.model.VideoCodecPreference.AUTO

    val favoritesRepository: FavoritesRepository = storage.favoritesRepository

    val familyProfileRepository: FamilyProfileRepository = storage.familyProfileRepository

    val watchHistoryRepository: WatchHistoryRepository = storage.watchHistoryRepository

    val vodProgressRepository: VodProgressRepository = storage.vodProgressRepository

    val settingsRepository: SettingsRepository = storage.settingsRepository

    val authTokenRepository: AuthTokenRepository = storage.authTokenRepository

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val currentVersionName: String = runCatching {
        application.packageManager.getPackageInfo(application.packageName, 0).versionName
    }.getOrNull() ?: AppVersionConstants.APP_VERSION

    private val companionIndexHtml: String by lazy {
        application.assets.open("companion/index.html").bufferedReader().use { it.readText() }
    }

    val diagnostics: AppDiagnosticsCollector = AppDiagnosticsCollector(currentVersionName)

    val tvHomeChannelPublisher: TvHomeChannelPublisher = TvHomeChannelPublisher(application)

    val emoteRegistry: EmoteRegistry = DefaultEmoteRegistry(
        httpClient = sharedHttpClient,
        cacheDir = application.cacheDir,
    )

    val chatEmoteImageLoaders: ChatEmoteImageLoaders = ChatEmoteImageLoaders(
        context = application,
        okHttpClient = sharedHttpClient,
    )

    val twitchAuthClient: TwitchDeviceAuthClient = TwitchDeviceAuthClient(httpClient = sharedHttpClient)

    val kickOAuthClient: KickOAuthClient = KickOAuthClient(httpClient = sharedHttpClient)

    val vkIdOAuthClient: VkIdOAuthClient = VkIdOAuthClient(httpClient = sharedHttpClient)

    val authTokenRefresher: AuthTokenRefresher = AuthTokenRefresher(
        authTokenRepository = authTokenRepository,
        twitchAuthClient = twitchAuthClient,
        kickOAuthClient = kickOAuthClient,
        vkIdOAuthClient = vkIdOAuthClient,
    )

    val providers: List<StreamPlatformProvider> = listOf(
        VkVideoLiveProvider(
            httpClient = sharedHttpClient,
            authTokenProvider = { authTokenRefresher.getFreshToken(Platform.VK_VIDEO) },
        ),
        TwitchProvider(
            httpClient = sharedHttpClient,
            authTokenProvider = { authTokenRefresher.getFreshToken(Platform.TWITCH) },
            supportedCodecsProvider = {
                deviceCodecCapabilities.resolveTwitchSupportedCodecs(videoCodecPreference)
            },
        ),
        KickProvider(
            httpClient = sharedHttpClient,
            authTokenProvider = { authTokenRefresher.getFreshToken(Platform.KICK) },
        ),
    )

    val networkMonitor: NetworkConnectivityMonitor = NetworkConnectivityMonitor(application)

    val otaUpdater: GitHubReleaseUpdater = GitHubReleaseUpdater(
        httpClient = sharedHttpClient,
        cacheDir = application.cacheDir,
        currentVersionName = currentVersionName,
        apkSignatureVerifier = { apkFile ->
            GitHubReleaseUpdater.verifyApkSignatureMatchesApp(application, apkFile)
        },
    )

    val companionController: CompanionServerController = CompanionServerController(
        favoritesRepository = storage.favoritesRepository,
        settingsRepository = storage.settingsRepository,
        authTokenRepository = storage.authTokenRepository,
        loadWebAssetHtml = { companionIndexHtml },
        httpClient = sharedHttpClient,
    )

    fun setActiveProfileIdSync(profileId: String) {
        storage.setActiveProfileId(profileId)
    }

    init {
        diagnostics.record("StreamHub TV v$currentVersionName started")
        appScope.launch {
            settingsRepository.observeSettings()
                .map { it.activeProfileId }
                .distinctUntilChanged()
                .collect { profileId ->
                    storage.setActiveProfileId(profileId)
                    diagnostics.record("Active family profile: $profileId")
                }
        }
        appScope.launch {
            settingsRepository.observeSettings()
                .map { it.videoCodecPreference }
                .distinctUntilChanged()
                .collect { pref ->
                    videoCodecPreference = pref
                }
        }
        appScope.launch {
            settingsRepository.observeSettings()
                .map { it.dnsOverHttpsMode }
                .distinctUntilChanged()
                .collect { mode ->
                    if (dynamicDohDns.setMode(mode)) {
                        sharedHttpClient.connectionPool.evictAll()
                        diagnostics.record("DoH mode switched to ${mode.name}")
                    }
                }
        }
        companionController.setChatSender { channel, text, token ->
            val provider = providers.firstOrNull { it.platform == channel.platform }
                ?: return@setChatSender Result.failure(
                    IllegalStateException("Провайдер для ${channel.platform.displayName} не найден"),
                )
            val freshToken = authTokenRefresher.refreshIfNeeded(token)
            provider.sendChatMessage(channel, text, freshToken)
        }
        companionController.setChannelEmotesProvider {
            emoteRegistry.listAvailableEmotes(limit = 48).map { emote ->
                CompanionEmoteOption(code = emote.code, imageUrl = emote.imageUrl)
            }
        }
        companionController.setDiagnosticsProvider {
            diagnostics.exportRedactedJson()
        }
        companionController.setPkceBridge(buildCompanionPkceBridge())
    }

    private fun buildCompanionPkceBridge(): CompanionPkceBridge = CompanionPkceBridge(
        buildAuthorizeUrl = { platform, clientId, redirectUri, state, challenge ->
            when (platform) {
                Platform.KICK -> kickOAuthClient.buildAuthorizeUrl(clientId, redirectUri, state, challenge)
                Platform.VK_VIDEO -> vkIdOAuthClient.buildAuthorizeUrl(clientId, redirectUri, state, challenge)
                Platform.TWITCH -> null
            }
        },
        completeAuthorization = { platform, clientId, code, deviceId, redirectUri, verifier, state ->
            when (platform) {
                Platform.KICK -> kickOAuthClient.exchangeAuthorizationCode(
                    clientId = clientId,
                    code = code,
                    redirectUri = redirectUri,
                    codeVerifier = verifier,
                ).map { token ->
                    authTokenRepository.saveToken(token)
                    val kickFollows = providers.filterIsInstance<KickProvider>().firstOrNull()
                        ?.getFollowedChannels(accessToken = token.token)?.getOrDefault(emptyList())
                        .orEmpty()
                    if (kickFollows.isNotEmpty()) {
                        favoritesRepository.addFavorites(kickFollows)
                    }
                    diagnostics.record("Kick OAuth PKCE connected as ${token.username} (${kickFollows.size} follows)")
                    CompanionPkceCompletionResult(
                        username = token.username.ifBlank { "Kick" },
                        importedCount = kickFollows.size,
                    )
                }
                Platform.VK_VIDEO -> vkIdOAuthClient.exchangeAuthorizationCode(
                    clientId = clientId,
                    code = code,
                    deviceId = deviceId,
                    redirectUri = redirectUri,
                    codeVerifier = verifier,
                    state = state,
                ).map { token ->
                    authTokenRepository.saveToken(token)
                    val followed = vkIdOAuthClient.fetchFollowedChannels(token.token).getOrDefault(emptyList())
                    if (followed.isNotEmpty()) {
                        favoritesRepository.addFavorites(followed)
                    }
                    diagnostics.record("VK ID OAuth PKCE connected (${followed.size} follows)")
                    CompanionPkceCompletionResult(
                        username = token.username.ifBlank { "VK" },
                        importedCount = followed.size,
                    )
                }
                Platform.TWITCH -> Result.failure(UnsupportedOperationException("Use Twitch QR Device Flow"))
            }
        },
    )
}

class StreamHubApplication : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    fun clearAllImageCaches() {
        if (::container.isInitialized) {
            container.chatEmoteImageLoaders.clearMemoryCache()
            Coil.imageLoader(this).memoryCache?.clear()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val shouldClearCaches = level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (shouldClearCaches) {
            clearAllImageCaches()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        clearAllImageCaches()
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(container.sharedHttpClient)
        .allowRgb565(true)
        .crossfade(false)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(COIL_MEMORY_CACHE_PERCENT)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.resolve("coil_images"))
                .maxSizeBytes(COIL_DISK_CACHE_BYTES)
                .build()
        }
        .build()
}
