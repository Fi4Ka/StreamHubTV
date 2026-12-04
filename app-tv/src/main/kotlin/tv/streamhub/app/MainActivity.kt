package tv.streamhub.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Surface
import tv.streamhub.app.ui.StreamHubTvApp
import tv.streamhub.app.ui.StreamHubViewModel
import tv.streamhub.app.ui.theme.StreamHubTvTheme

class MainActivity : ComponentActivity() {
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            (application as? StreamHubApplication)?.container?.companionController?.stopAsync()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                                    onDnsModeChanged = { mode ->
                                        if (container.dynamicDohDns.setMode(mode)) {
                                            container.sharedHttpClient.connectionPool.evictAll()
                                        }
                                    },
                                ) as T
                            }
                        },
                    )
                    StreamHubTvApp(
                        viewModel = vm,
                        chatImageLoaders = container.chatEmoteImageLoaders,
                        httpClient = container.sharedHttpClient,
                    )
                }
            }
        }
    }
}
