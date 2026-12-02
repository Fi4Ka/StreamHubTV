package tv.streamhub.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

enum class TvDestination(val title: String) {
    LIVE("В эфире"),
    FAVORITES("Избранное"),
    SEARCH("Поиск"),
    SETTINGS("Настройки"),
}

data class StreamHubUiState(
    val selectedDestination: TvDestination = TvDestination.LIVE,
    val selectedSearchPlatform: Platform? = null,
    val liveStreams: List<StreamInfo> = emptyList(),
    val favorites: List<FavoriteChannel> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val isRefreshing: Boolean = false,
)

class StreamHubViewModel(
    private val favoritesRepository: FavoritesRepository,
    private val settingsRepository: SettingsRepository,
    private val providers: List<StreamPlatformProvider>,
) : ViewModel() {

    private val selectedDestination = MutableStateFlow(TvDestination.LIVE)
    private val selectedSearchPlatform = MutableStateFlow<Platform?>(null)
    private val liveStreams = MutableStateFlow<List<StreamInfo>>(emptyList())
    private val isRefreshing = MutableStateFlow(false)

    val uiState: StateFlow<StreamHubUiState> = combine(
        selectedDestination,
        selectedSearchPlatform,
        liveStreams,
        favoritesRepository.observeFavorites(),
        settingsRepository.observeSettings(),
    ) { destination, searchPlatform, streams, favorites, settings ->
        StreamHubUiState(
            selectedDestination = destination,
            selectedSearchPlatform = searchPlatform,
            liveStreams = streams,
            favorites = favorites,
            settings = settings,
            isRefreshing = isRefreshing.value,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = StreamHubUiState(),
    )

    init {
        refreshCatalog()
    }

    fun selectDestination(destination: TvDestination) {
        selectedDestination.value = destination
    }

    fun selectSearchPlatform(platform: Platform?) {
        selectedSearchPlatform.value = platform
    }

    fun refreshCatalog() {
        viewModelScope.launch {
            isRefreshing.value = true
            val aggregated = providers.flatMap { provider ->
                provider.getTopStreams().getOrDefault(emptyList())
            }
            liveStreams.value = aggregated
            isRefreshing.value = false
        }
    }

    fun addFavorite(channel: FavoriteChannel) {
        viewModelScope.launch {
            favoritesRepository.addFavorite(channel)
        }
    }

    fun removeFavorite(platform: Platform, channelId: String) {
        viewModelScope.launch {
            favoritesRepository.removeFavorite(platform, channelId)
        }
    }

    fun cycleEmotePerformanceMode() {
        val modes = EmotePerformanceMode.entries
        val next = modes[(uiState.value.settings.emotePerformanceMode.ordinal + 1) % modes.size]
        viewModelScope.launch {
            settingsRepository.setEmotePerformanceMode(next)
        }
    }

    fun cycleBufferProfile() {
        val profiles = PlayerBufferProfile.entries
        val next = profiles[(uiState.value.settings.bufferProfile.ordinal + 1) % profiles.size]
        viewModelScope.launch {
            settingsRepository.setBufferProfile(next)
        }
    }

    fun toggleChatOverlay() {
        val enabled = !uiState.value.settings.chatOverlayEnabled
        viewModelScope.launch {
            settingsRepository.setChatOverlayEnabled(enabled)
        }
    }

    fun toggleStatsForNerds() {
        val enabled = !uiState.value.settings.showStatsForNerds
        viewModelScope.launch {
            settingsRepository.setShowStatsForNerds(enabled)
        }
    }
}
