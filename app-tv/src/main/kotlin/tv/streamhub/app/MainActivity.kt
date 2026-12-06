package tv.streamhub.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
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

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            (application as? StreamHubApplication)?.container?.companionController?.stopAsync()
        }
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
                                    onDnsModeChanged = { mode ->
                                        if (container.dynamicDohDns.setMode(mode)) {
                                            container.sharedHttpClient.connectionPool.evictAll()
                                        }
                                    },
                                    onClearTvEmoteCache = container.chatEmoteImageLoaders::clearMemoryCache,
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
