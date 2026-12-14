@file:Suppress("MatchingDeclarationName")

package tv.streamhub.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import tv.streamhub.app.MainActivity
import tv.streamhub.core.player.StreamPlayerController
import tv.streamhub.feature.companion.CompanionServerController

/** Extra player state added on top of [PlayerControlsModel]: PiP, phone-audio tap, VOD scrubbing, HUD actions. */
@Stable
internal data class PlayerExtrasModel(
    val isInPipMode: Boolean = false,
    val phoneAudio: PhoneAudioController? = null,
    val companion: CompanionServerController? = null,
    val scrubber: VodScrubber? = null,
    val hooks: PlayerRuntimeHooks = PlayerRuntimeHooks(),
    val callbacks: PlayerScreenCallbacks? = null,
) {
    val phoneAudioActive: Boolean
        get() = phoneAudio?.active == true
}

@Composable
internal fun rememberPlayerExtras(
    controller: StreamPlayerController,
    hooks: PlayerRuntimeHooks,
    callbacks: PlayerScreenCallbacks,
    pipOnHomeEnabled: Boolean,
    isInPipMode: Boolean,
): PlayerExtrasModel {
    val pipActive = rememberActivityPipState(pipOnHomeEnabled)
    val phoneAudio = rememberPhoneAudioController(controller, hooks.companionController)
    val scrubber = rememberVodScrubber(controller)
    return remember(isInPipMode, pipActive, phoneAudio, hooks, scrubber, callbacks) {
        PlayerExtrasModel(isInPipMode || pipActive, phoneAudio, hooks.companionController, scrubber, hooks, callbacks)
    }
}

/** Publishes "player is active" to [MainActivity] (for onUserLeaveHint PiP) and reads back the PiP mode. */
@Composable
private fun rememberActivityPipState(pipOnHomeEnabled: Boolean): Boolean {
    val activity = LocalContext.current.findActivity() as? MainActivity
    DisposableEffect(activity, pipOnHomeEnabled) {
        activity?.setPlayerActive(active = true, pipOnHome = pipOnHomeEnabled)
        onDispose { activity?.setPlayerActive(active = false, pipOnHome = false) }
    }
    return activity?.pipActive?.value == true
}
