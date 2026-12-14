package tv.streamhub.core.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class PrivateAudioAdpcmTest {

    @Test
    fun `SHAD v1 packet header and nibble layout match binary specification`() {
        val samples = ShortArray(ImaAdpcmEncoder.DEFAULT_BLOCK_SAMPLES) { idx ->
            (12_000.0 * sin(2.0 * PI * 440.0 * idx / 24_000.0) - 1_234.0).roundToInt().toShort()
        }

        val packet = ImaAdpcmEncoder.encodePacket(
            samples = samples,
            sampleRate = 24_000,
            initialStepIndex = 12,
        )

        // 12-byte header + 960 nibbles (480 bytes) = 492 bytes
        assertEquals(492, packet.size)
        assertEquals('S'.code.toByte(), packet[0])
        assertEquals('H'.code.toByte(), packet[1])
        assertEquals('A'.code.toByte(), packet[2])
        assertEquals('D'.code.toByte(), packet[3])

        val headerBuf = ByteBuffer.wrap(packet, 0, ImaAdpcmEncoder.HEADER_SIZE_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(24_000, headerBuf.getShort(4).toInt() and 0xFFFF)
        assertEquals(samples[0], headerBuf.getShort(6))
        assertEquals(12, packet[8].toInt() and 0xFF)
        assertEquals(1, packet[9].toInt() and 0xFF)
        assertEquals(960, headerBuf.getShort(10).toInt() and 0xFFFF)
    }

    @Test
    fun `ImaAdpcmEncoder round-trip decodePacket achieves high SNR across multiple blocks`() {
        val encoder = ImaAdpcmEncoder()
        val totalBlocks = 4
        val blockLen = ImaAdpcmEncoder.DEFAULT_BLOCK_SAMPLES
        var signalEnergy = 0.0
        var noiseEnergy = 0.0

        for (blockIdx in 0 until totalBlocks) {
            val offset = blockIdx * blockLen
            val input = ShortArray(blockLen) { i ->
                val t = (offset + i).toDouble() / 24_000.0
                val wave = 14_000.0 * sin(2.0 * PI * 440.0 * t) +
                    5_000.0 * sin(2.0 * PI * 1_100.0 * t)
                wave.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            val packet = encoder.encodeBlock(input)
            val decoded = ImaAdpcmEncoder.decodePacket(packet)

            assertEquals(blockLen, decoded.size)
            assertEquals(input[0], decoded[0])
            for (i in 0 until blockLen) {
                val orig = input[i].toDouble()
                val err = orig - decoded[i].toDouble()
                signalEnergy += orig * orig
                noiseEnergy += err * err
            }
        }

        val snrDb = 10.0 * log10(signalEnergy / noiseEnergy.coerceAtLeast(1.0))
        assertTrue("Expected IMA ADPCM round-trip SNR > 26 dB, got $snrDb dB", snrDb > 26.0)
    }

    @Test
    fun `PcmAudioTapProcessor passes audio unmodified when disabled and emits 24kHz SHAD packets when enabled`() {
        val processor = PcmAudioTapProcessor()
        val configured = processor.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        processor.flush()
        assertEquals(48_000, configured.sampleRate)
        assertTrue(processor.isActive)

        // 1922 stereo frames @ 48 kHz == 961 mono samples @ 24 kHz
        val frameCount = 1922
        val rawBytes = ByteArray(frameCount * 4)
        val writer = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (f in 0 until frameCount) {
            val t = f.toDouble() / 48_000.0
            val left = (16_000.0 * sin(2.0 * PI * 440.0 * t)).roundToInt().toShort()
            val right = (12_000.0 * sin(2.0 * PI * 440.0 * t)).roundToInt().toShort()
            writer.putShort(left)
            writer.putShort(right)
        }

        val capturedPackets = mutableListOf<ByteArray>()
        // Disabled mode -> zero packets, exact passthrough
        processor.queueInput(ByteBuffer.wrap(rawBytes.copyOf()))
        val passthroughOut = processor.output
        val passthroughCopy = ByteArray(passthroughOut.remaining())
        passthroughOut.get(passthroughCopy)
        assertArrayEquals(rawBytes, passthroughCopy)
        assertTrue(capturedPackets.isEmpty())

        // Enabled mode -> feed in irregular odd-sized chunks to test phase continuity across boundaries
        processor.setTap(enabled = true) { packet ->
            capturedPackets += packet
        }
        val chunkFrames = intArrayOf(503, 709, 710) // sum = 1922 frames
        var byteCursor = 0
        for (frames in chunkFrames) {
            val chunkLen = frames * 4
            val slice = ByteBuffer.wrap(rawBytes, byteCursor, chunkLen)
            processor.queueInput(slice)
            val out = processor.output
            val outBytes = ByteArray(out.remaining())
            out.get(outBytes)
            assertArrayEquals(rawBytes.copyOfRange(byteCursor, byteCursor + chunkLen), outBytes)
            byteCursor += chunkLen
        }

        assertEquals(1, capturedPackets.size)
        val decoded = ImaAdpcmEncoder.decodePacket(capturedPackets.single())
        assertEquals(961, decoded.size)

        // Expected downmixed mono amplitude is (16000 + 12000) / 2 = 14000 @ 440 Hz, 24 kHz
        var sig = 0.0
        var err = 0.0
        for (i in decoded.indices) {
            val expected = 14_000.0 * sin(2.0 * PI * 440.0 * (i.toDouble() / 24_000.0))
            val diff = expected - decoded[i].toDouble()
            sig += expected * expected
            err += diff * diff
        }
        val snrDb = 10.0 * log10(sig / err.coerceAtLeast(1.0))
        assertTrue("Expected resampled + ADPCM SNR > 24 dB, got $snrDb dB", snrDb > 24.0)
    }

    @Test
    fun `PcmAudioTapProcessor resamples 44_1kHz stereo and isolates listener exceptions`() {
        val processor = PcmAudioTapProcessor()
        processor.configure(AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT))
        processor.flush()

        var packetCount = 0
        processor.setTap(enabled = true) {
            packetCount += 1
            error("Simulated WebSocket listener error")
        }

        // 1800 frames @ 44.1 kHz -> ~979 samples @ 24 kHz (>= 961 for 1 full packet)
        val inputBytes = ByteArray(1800 * 4)
        processor.queueInput(ByteBuffer.wrap(inputBytes))
        val out = processor.output
        assertEquals(inputBytes.size, out.remaining())
        assertEquals(1, packetCount)
    }
}
