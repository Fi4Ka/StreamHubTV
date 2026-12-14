package tv.streamhub.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import tv.streamhub.core.domain.model.PlayerBufferProfile

data class BufferParameters(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val backBufferMs: Int = 0,
    val targetBufferBytes: Int = C.LENGTH_UNSET,
)

object PlayerBufferConfig {
    const val LOW_RAM_TARGET_BUFFER_BYTES: Int = 20 * 1024 * 1024
    const val BALANCED_TARGET_BUFFER_BYTES: Int = 36 * 1024 * 1024
    const val LOW_LATENCY_TARGET_BUFFER_BYTES: Int = 16 * 1024 * 1024
    const val INITIAL_BITRATE_STANDARD_BPS: Long = 12_000_000L
    const val INITIAL_BITRATE_LOW_RAM_BPS: Long = 6_000_000L

    fun parametersFor(profile: PlayerBufferProfile): BufferParameters = when (profile) {
        PlayerBufferProfile.LOW_RAM_1_5GB -> BufferParameters(
            minBufferMs = 8_000,
            maxBufferMs = 15_000,
            bufferForPlaybackMs = 1_500,
            bufferForPlaybackAfterRebufferMs = 3_000,
            backBufferMs = 12_000,
            targetBufferBytes = LOW_RAM_TARGET_BUFFER_BYTES,
        )

        PlayerBufferProfile.BALANCED -> BufferParameters(
            minBufferMs = 15_000,
            maxBufferMs = 20_000,
            bufferForPlaybackMs = 2_000,
            bufferForPlaybackAfterRebufferMs = 4_000,
            backBufferMs = 30_000,
            targetBufferBytes = BALANCED_TARGET_BUFFER_BYTES,
        )

        PlayerBufferProfile.LOW_LATENCY -> BufferParameters(
            minBufferMs = 4_000,
            maxBufferMs = 10_000,
            bufferForPlaybackMs = 1_000,
            bufferForPlaybackAfterRebufferMs = 2_000,
            backBufferMs = 8_000,
            targetBufferBytes = LOW_LATENCY_TARGET_BUFFER_BYTES,
        )
    }

    fun initialBitrateEstimateBpsFor(profile: PlayerBufferProfile): Long = when (profile) {
        PlayerBufferProfile.LOW_RAM_1_5GB -> INITIAL_BITRATE_LOW_RAM_BPS
        PlayerBufferProfile.BALANCED,
        PlayerBufferProfile.LOW_LATENCY,
        -> INITIAL_BITRATE_STANDARD_BPS
    }

    @OptIn(UnstableApi::class)
    fun createLoadControl(profile: PlayerBufferProfile): LoadControl {
        val params = parametersFor(profile)
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                params.minBufferMs,
                params.maxBufferMs,
                params.bufferForPlaybackMs,
                params.bufferForPlaybackAfterRebufferMs,
            )
            .setBackBuffer(params.backBufferMs, true)
            .setTargetBufferBytes(params.targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
    }
    fun liveTargetOffsetMsFor(profile: PlayerBufferProfile): Long = when (profile) {
        PlayerBufferProfile.LOW_LATENCY -> LIVE_OFFSET_LOW_LATENCY_MS
        PlayerBufferProfile.BALANCED -> LIVE_OFFSET_BALANCED_MS
        PlayerBufferProfile.LOW_RAM_1_5GB -> LIVE_OFFSET_LOW_RAM_MS
    }

    const val LIVE_OFFSET_LOW_LATENCY_MS: Long = 2_500L
    const val LIVE_OFFSET_BALANCED_MS: Long = 5_000L
    const val LIVE_OFFSET_LOW_RAM_MS: Long = 6_000L
    const val LIVE_CATCHUP_MIN_SPEED: Float = 0.97f
    const val LIVE_CATCHUP_MAX_SPEED: Float = 1.04f
}

object StreamPlayerFactory {
    @OptIn(UnstableApi::class)
    fun create(
        context: Context,
        profile: PlayerBufferProfile = PlayerBufferProfile.BALANCED,
        handleAudioFocus: Boolean = true,
        audioTapProcessor: PcmAudioTapProcessor? = null,
    ): ExoPlayer {
        val appContext = context.applicationContext
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val builder = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                if (audioTapProcessor != null) {
                    builder.setAudioProcessors(arrayOf(audioTapProcessor))
                }
                return builder.build()
            }
        }.setEnableDecoderFallback(true)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val adaptiveFactory = AdaptiveTrackSelection.Factory(
            ABR_MIN_DURATION_FOR_QUALITY_INCREASE_MS,
            ABR_MAX_DURATION_FOR_QUALITY_DECREASE_MS,
            ABR_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS,
            ABR_BANDWIDTH_FRACTION,
        )
        val trackSelector = DefaultTrackSelector(appContext, adaptiveFactory).apply {
            parameters = buildUponParameters()
                .clearViewportSizeConstraints()
                .setExceedVideoConstraintsIfNecessary(true)
                .build()
        }
        val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext)
            .setInitialBitrateEstimate(PlayerBufferConfig.initialBitrateEstimateBpsFor(profile))
            .build()
        return ExoPlayer.Builder(appContext, renderersFactory)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .setLoadControl(PlayerBufferConfig.createLoadControl(profile))
            .setAudioAttributes(audioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private const val ABR_MIN_DURATION_FOR_QUALITY_INCREASE_MS = 3_000
    private const val ABR_MAX_DURATION_FOR_QUALITY_DECREASE_MS = 10_000
    private const val ABR_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS = 10_000
    private const val ABR_BANDWIDTH_FRACTION = 0.75f
}
