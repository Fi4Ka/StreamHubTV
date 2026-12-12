package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import tv.streamhub.core.domain.model.VideoRenderSurfaceMode

fun StreamHubViewModel.toggleTunneledPlayback() {
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            current.copy(tunneledPlaybackEnabled = !current.tunneledPlaybackEnabled)
        }
    }
}

fun StreamHubViewModel.cycleVideoRenderSurfaceMode() {
    val modes = VideoRenderSurfaceMode.entries
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = modes[(current.videoRenderSurfaceMode.ordinal + 1) % modes.size]
            current.copy(videoRenderSurfaceMode = next)
        }
    }
}
