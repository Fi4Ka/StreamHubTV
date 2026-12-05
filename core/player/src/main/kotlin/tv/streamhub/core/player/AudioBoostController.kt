package tv.streamhub.core.player

import android.annotation.TargetApi
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import androidx.media3.common.C

/**
 * Safe wrapper around Android's system [DynamicsProcessing] limiter+gain (API 28+, prevents loud
 * scream clipping while boosting quiet voices) with automatic [LoudnessEnhancer] fallback (API 23-27).
 * 100% GMS-free, zero third-party audio dependencies.
 */
internal class AudioBoostController {
    private var dynamicsProcessing: DynamicsProcessing? = null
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { dynamicsProcessing?.release() }
        }
        dynamicsProcessing = null
        runCatching { enhancer?.release() }
        enhancer = null
        boundSessionId = C.AUDIO_SESSION_ID_UNSET
    }

    private fun applyToSession(audioSessionId: Int) {
        if (currentBoostDb <= 0) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { dynamicsProcessing?.enabled = false }
            }
            runCatching { enhancer?.enabled = false }
            return
        }
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) {
            return
        }
        if (boundSessionId != audioSessionId || (dynamicsProcessing == null && enhancer == null)) {
            release()
            bindEffectForSession(audioSessionId)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dynamicsProcessing != null) {
            applyDynamicsGain(requireNotNull(dynamicsProcessing), currentBoostDb.toFloat())
            return
        }
        val activeEnhancer = enhancer ?: return
        runCatching {
            activeEnhancer.setTargetGain(currentBoostDb * MILLIBELS_PER_DB)
            activeEnhancer.enabled = true
        }
    }

    private fun bindEffectForSession(audioSessionId: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val dp = createDynamicsLimiter(audioSessionId)
            if (dp != null) {
                dynamicsProcessing = dp
                boundSessionId = audioSessionId
                return
            }
        }
        enhancer = runCatching { LoudnessEnhancer(audioSessionId) }.getOrNull()
        boundSessionId = if (enhancer != null) audioSessionId else C.AUDIO_SESSION_ID_UNSET
    }

    @TargetApi(Build.VERSION_CODES.P)
    private fun createDynamicsLimiter(audioSessionId: Int): DynamicsProcessing? = runCatching {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            STEREO_CHANNELS,
            false,
            0,
            false,
            0,
            false,
            0,
            true,
        ).build()
        DynamicsProcessing(0, audioSessionId, config).apply {
            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,
                LIMITER_ATTACK_MS,
                LIMITER_RELEASE_MS,
                LIMITER_RATIO,
                LIMITER_THRESHOLD_DB,
                0f,
            )
            setLimiterAllChannelsTo(limiter)
        }
    }.getOrNull()

    @TargetApi(Build.VERSION_CODES.P)
    private fun applyDynamicsGain(dp: DynamicsProcessing, gainDb: Float) {
        runCatching {
            dp.setInputGainAllChannelsTo(gainDb)
            dp.enabled = true
        }
    }

    companion object {
        const val MAX_BOOST_DB = 12
        private const val MILLIBELS_PER_DB = 100
        private const val STEREO_CHANNELS = 2
        private const val LIMITER_ATTACK_MS = 2f
        private const val LIMITER_RELEASE_MS = 60f
        private const val LIMITER_RATIO = 10f
        private const val LIMITER_THRESHOLD_DB = -2f
    }
}
