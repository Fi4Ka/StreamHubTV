package tv.streamhub.app

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import tv.streamhub.app.system.DeepLinkParser
import tv.streamhub.app.ui.StreamHubTvApp
import tv.streamhub.app.ui.StreamHubViewModel
import tv.streamhub.app.ui.theme.StreamHubTvTheme
import tv.streamhub.core.domain.model.Channel

class MainActivity : ComponentActivity() {
    private val pendingDeepLinkChannel = MutableStateFlow<Channel?>(null)
    private val pipActiveState = mutableStateOf(false)

    @Volatile
    private var playerActive = false

    @Volatile
    private var pipOnHomeEnabled = false

    /** True while the activity is shown in Picture-in-Picture mode. */
    val pipActive: State<Boolean> get() = pipActiveState

    /** Called by the player screen: whether a player is on screen and if PiP-on-Home is enabled in settings. */
    fun setPlayerActive(active: Boolean, pipOnHome: Boolean) {
        playerActive = active
        pipOnHomeEnabled = pipOnHome
    }

    override fun onStart() {
        super.onStart()
        (application as? StreamHubApplication)?.container?.companionController?.cancelPendingStop()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            (application as? StreamHubApplication)?.container?.companionController?.stopAsync(
                delayMs = COMPANION_STOP_GRACE_MS,
            )
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && playerActive && pipOnHomeEnabled) {
            runCatching {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder().setAspectRatio(Rational(PIP_ASPECT_W, PIP_ASPECT_H)).build(),
                )
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pipActiveState.value = isInPictureInPictureMode
    }

    companion object {
        private const val COMPANION_STOP_GRACE_MS = 60_000L
        private const val PIP_ASPECT_W = 16
        private const val PIP_ASPECT_H = 9
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchDeepLinkIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            dispatchDeepLinkIntent(intent)
        }
        val container = (application as StreamHubApplication).container

        setContent {
            StreamHubTvTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val vm: StreamHubViewModel = viewModel(
                        factory = object : ViewModelProvider.Factory {
                            @Suppress("UNCHECKED_CAST")
                            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                                return StreamHubViewModel(
                                    favoritesRepository = container.favoritesRepository,
                                    settingsRepository = container.settingsRepository,
                                    providers = container.providers,
                                    emoteRegistry = container.emoteRegistry,
                                    companionController = container.companionController,
                                    networkMonitor = container.networkMonitor,
                                    otaUpdater = container.otaUpdater,
                                    authTokenRepository = container.authTokenRepository,
                                    diagnostics = container.diagnostics,
                                    watchHistoryRepository = container.watchHistoryRepository,
                                    vodProgressRepository = container.vodProgressRepository,
                                    familyProfileRepository = container.familyProfileRepository,
                                    twitchAuthClient = container.twitchAuthClient,
                                    authTokenRefresher = container.authTokenRefresher,
                                    onActiveProfileChanged = container::setActiveProfileIdSync,
                                    onClearTvEmoteCache = container.chatEmoteImageLoaders::clearMemoryCache,
                                    onClearAllImageCaches = {
                                        (application as? StreamHubApplication)?.clearAllImageCaches()
                                    },
                                    httpClient = container.sharedHttpClient,
                                    onPublishHomeChannel = container.tvHomeChannelPublisher::publishLiveFavorites,
                                ) as T
                            }
                        },
                    )
                    StreamHubTvApp(
                        viewModel = vm,
                        chatImageLoaders = container.chatEmoteImageLoaders,
                        httpClient = container.sharedHttpClient,
                        pendingDeepLinkFlow = pendingDeepLinkChannel.asStateFlow(),
                        onConsumeDeepLink = { pendingDeepLinkChannel.value = null },
                    )
                }
            }
        }
    }

    private fun dispatchDeepLinkIntent(intent: Intent?) {
        DeepLinkParser.parseChannel(intent?.dataString)?.let { channel ->
            pendingDeepLinkChannel.value = channel
        }
    }
}
