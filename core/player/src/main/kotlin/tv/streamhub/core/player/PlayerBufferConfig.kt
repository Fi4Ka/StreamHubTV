package tv.streamhub.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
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
    const val LOW_RAM_TARGET_BUFFER_BYTES: Int = 12 * 1024 * 1024

    fun parametersFor(profile: PlayerBufferProfile): BufferParameters = when (profile) {
        PlayerBufferProfile.LOW_RAM_1_5GB -> BufferParameters(
            minBufferMs = 8_000,
            maxBufferMs = 15_000,
            bufferForPlaybackMs = 1_500,
            bufferForPlaybackAfterRebufferMs = 3_000,
            backBufferMs = 0,
            targetBufferBytes = LOW_RAM_TARGET_BUFFER_BYTES,
        )

        PlayerBufferProfile.BALANCED -> BufferParameters(
            minBufferMs = 15_000,
            maxBufferMs = 30_000,
            bufferForPlaybackMs = 2_000,
            bufferForPlaybackAfterRebufferMs = 4_000,
            backBufferMs = 0,
            targetBufferBytes = C.LENGTH_UNSET,
        )

        PlayerBufferProfile.LOW_LATENCY -> BufferParameters(
            minBufferMs = 4_000,
            maxBufferMs = 10_000,
            bufferForPlaybackMs = 1_000,
            bufferForPlaybackAfterRebufferMs = 2_000,
            backBufferMs = 0,
            targetBufferBytes = C.LENGTH_UNSET,
        )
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
            .setBackBuffer(params.backBufferMs, false)
            .setTargetBufferBytes(params.targetBufferBytes)
            .setPrioritizeTimeOverSizeThresholds(params.targetBufferBytes == C.LENGTH_UNSET)
            .build()
    }
}

object StreamPlayerFactory {
    @OptIn(UnstableApi::class)
    fun create(
        context: Context,
        profile: PlayerBufferProfile = PlayerBufferProfile.BALANCED,
    ): ExoPlayer = ExoPlayer.Builder(context)
        .setLoadControl(PlayerBufferConfig.createLoadControl(profile))
        .build()
}
