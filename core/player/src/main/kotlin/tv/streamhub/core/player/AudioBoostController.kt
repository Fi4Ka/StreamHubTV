package tv.streamhub.core.player

import android.media.audiofx.LoudnessEnhancer
import androidx.media3.common.C

/**
 * Safe wrapper around Android's system [LoudnessEnhancer] (API 19+, zero GMS)
 * for boosting quiet streams on Android TV hardware (+0..+12 dB).
 */
internal class AudioBoostController {
    private var enhancer: LoudnessEnhancer? = null
    private var boundSessionId: Int = C.AUDIO_SESSION_ID_UNSET
    private var currentBoostDb: Int = 0

    fun setBoostDb(audioSessionId: Int, boostDb: Int) {
        currentBoostDb = boostDb.coerceIn(0, MAX_BOOST_DB)
        applyToSession(audioSessionId)
    }

    fun onAudioSessionIdChanged(audioSessionId: Int) {
        applyToSession(audioSessionId)
    }

    fun release() {
        runCatching { enhancer?.release() }
        enhancer = null
        boundSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    private fun applyToSession(audioSessionId: Int) {
        if (currentBoostDb <= 0) {
            runCatching { enhancer?.enabled = false }
            return
        }
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) {
            return
        }
        if (enhancer == null || boundSessionId != audioSessionId) {
            release()
            enhancer = runCatching { LoudnessEnhancer(audioSessionId) }.getOrNull()
            boundSessionId = if (enhancer != null) audioSessionId else C.AUDIO_SESSION_ID_UNSET
        }
        val active = enhancer ?: return
        runCatching {
            active.setTargetGain(currentBoostDb * MILLIBELS_PER_DB)
            active.enabled = true
        }
    }

    companion object {
        const val MAX_BOOST_DB = 12
        private const val MILLIBELS_PER_DB = 100
    }
}
