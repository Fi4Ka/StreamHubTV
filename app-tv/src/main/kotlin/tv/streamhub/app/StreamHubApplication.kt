package tv.streamhub.app

import android.app.Application
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.emotes.DefaultEmoteRegistry
import tv.streamhub.core.emotes.EmoteRegistry
import tv.streamhub.core.storage.StreamHubStorage
import tv.streamhub.feature.companion.CompanionServerController
import tv.streamhub.provider.kick.KickProvider
import tv.streamhub.provider.twitch.TwitchProvider
import tv.streamhub.provider.vkvideo.VkVideoLiveProvider

class AppContainer(application: Application) {
    private val storage: StreamHubStorage = StreamHubStorage(application)

    val favoritesRepository: FavoritesRepository = storage.favoritesRepository

    val settingsRepository: SettingsRepository = storage.settingsRepository

    val emoteRegistry: EmoteRegistry = DefaultEmoteRegistry(cacheDir = application.cacheDir)

    val providers: List<StreamPlatformProvider> = listOf(
        VkVideoLiveProvider(),
        TwitchProvider(),
        KickProvider(),
    )

    val companionController: CompanionServerController = CompanionServerController(
        favoritesRepository = storage.favoritesRepository,
        settingsRepository = storage.settingsRepository,
        authTokenRepository = storage.authTokenRepository,
        loadWebAssetHtml = {
            application.assets.open("companion/index.html").bufferedReader().use { it.readText() }
        },
    )
}

class StreamHubApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
