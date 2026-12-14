package tv.streamhub.core.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Non-blocking Media3 [BaseAudioProcessor] that taps decoded 16-bit PCM audio when
 * [isTapEnabled] is `true`, downmixes to mono, linearly resamples to 24 kHz, accumulates
 * 961-sample (~40 ms) blocks, encodes `SHAD` v1 4-bit IMA ADPCM packets, and forwards
 * unmodified PCM downstream to the audio sink.
 */
@UnstableApi
class PcmAudioTapProcessor : BaseAudioProcessor() {

    @Volatile
    var isTapEnabled: Boolean = false

    @Volatile
    var packetListener: ((ByteArray) -> Unit)? = null

    private val encoder = ImaAdpcmEncoder()
    private val sampleBlock = ShortArray(BLOCK_SAMPLES)
    private var blockCount: Int = 0
    private var resamplePhase: Double = 0.0
    private var prevMonoSample: Int = 0
    private var hasPrevSample: Boolean = false
    private var wasTapActiveOnAudioThread: Boolean = false

    fun setTap(enabled: Boolean, listener: ((ByteArray) -> Unit)? = null) {
        if (enabled) {
            if (listener != null) {
                packetListener = listener
            }
            isTapEnabled = true
        } else {
            isTapEnabled = false
            packetListener = null
        }
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.channelCount >= 1 &&
            inputAudioFormat.sampleRate > 0
        ) {
            inputAudioFormat
        } else {
            AudioFormat.NOT_SET
        }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val listener = packetListener
        val activeNow = isTapEnabled && listener != null
        if (activeNow) {
            if (!wasTapActiveOnAudioThread) {
                resetTapState()
                wasTapActiveOnAudioThread = true
            }
            runCatching {
                tapPcm16Buffer(inputBuffer, remaining, listener!!)
            }
        } else if (wasTapActiveOnAudioThread) {
            resetTapState()
            wasTapActiveOnAudioThread = false
        }

        replaceOutputBuffer(remaining).put(inputBuffer).flip()
    }

    override fun onFlush() {
        resetTapState()
    }

    override fun onReset() {
        resetTapState()
        wasTapActiveOnAudioThread = false
    }

    private fun resetTapState() {
        blockCount = 0
        resamplePhase = 0.0
        prevMonoSample = 0
        hasPrevSample = false
        encoder.reset()
    }

    private fun tapPcm16Buffer(
        inputBuffer: ByteBuffer,
        remainingBytes: Int,
        listener: (ByteArray) -> Unit,
    ) {
        val channels = inputAudioFormat.channelCount
        val inRate = inputAudioFormat.sampleRate
        if (channels <= 0 || inRate <= 0) return
        val bytesPerFrame = channels * BYTES_PER_PCM16_SAMPLE
        val frameCount = remainingBytes / bytesPerFrame
        if (frameCount <= 0) return

        val startPos = inputBuffer.position()
        if (inRate == TARGET_SAMPLE_RATE) {
            for (frameIdx in 0 until frameCount) {
                val mono = readMonoFrameLe(inputBuffer, startPos, channels, frameIdx)
                pushMonoSample(mono.toShort(), listener)
            }
            return
        }

        val step = inRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        if (!hasPrevSample) {
            prevMonoSample = readMonoFrameLe(inputBuffer, startPos, channels, 0)
            resamplePhase = 0.0
            hasPrevSample = true
        } else if (resamplePhase < -1.0) {
            resamplePhase = 0.0
        }

        val lastFrameIdx = frameCount - 1
        val maxPhase = lastFrameIdx.toDouble()
        while (resamplePhase <= maxPhase) {
            val i0 = floor(resamplePhase).toInt()
            val frac = resamplePhase - i0.toDouble()
            val s0 = if (i0 < 0) {
                prevMonoSample
            } else {
                readMonoFrameLe(inputBuffer, startPos, channels, i0)
            }
            val sample = if (frac <= EPSILON || i0 + 1 > lastFrameIdx) {
                s0
            } else {
                val s1 = readMonoFrameLe(inputBuffer, startPos, channels, i0 + 1)
                (s0 + ((s1 - s0) * frac)).roundToInt()
            }
            val clamped = sample.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            pushMonoSample(clamped, listener)
            resamplePhase += step
        }

        prevMonoSample = readMonoFrameLe(inputBuffer, startPos, channels, lastFrameIdx)
        resamplePhase -= frameCount.toDouble()
    }

    private fun pushMonoSample(sample: Short, listener: (ByteArray) -> Unit) {
        sampleBlock[blockCount] = sample
        blockCount += 1
        if (blockCount >= BLOCK_SAMPLES) {
            val packet = encoder.encodeBlock(
                samples = sampleBlock,
                sampleCount = BLOCK_SAMPLES,
                sampleRate = TARGET_SAMPLE_RATE,
            )
            blockCount = 0
            if (packet.isNotEmpty()) {
                runCatching { listener.invoke(packet) }
            }
        }
    }

    private fun readMonoFrameLe(
        buffer: ByteBuffer,
        startPos: Int,
        channels: Int,
        frameIndex: Int,
    ): Int {
        val baseOffset = startPos + frameIndex * channels * BYTES_PER_PCM16_SAMPLE
        return when (channels) {
            1 -> readShortLe(buffer, baseOffset)
            2 -> {
                val left = readShortLe(buffer, baseOffset)
                val right = readShortLe(buffer, baseOffset + BYTES_PER_PCM16_SAMPLE)
                (left + right) shr 1
            }
            else -> {
                var sum = 0
                for (ch in 0 until channels) {
                    sum += readShortLe(buffer, baseOffset + ch * BYTES_PER_PCM16_SAMPLE)
                }
                sum / channels
            }
        }
    }

    private fun readShortLe(buffer: ByteBuffer, index: Int): Int {
        val low = buffer.get(index).toInt() and 0xFF
        val high = buffer.get(index + 1).toInt() // sign-extended
        return (high shl 8) or low
    }

    companion object {
        const val TARGET_SAMPLE_RATE: Int = ImaAdpcmEncoder.DEFAULT_SAMPLE_RATE
        const val BLOCK_SAMPLES: Int = ImaAdpcmEncoder.DEFAULT_BLOCK_SAMPLES
        private const val BYTES_PER_PCM16_SAMPLE: Int = 2
        private const val EPSILON: Double = 1e-9
    }
}
