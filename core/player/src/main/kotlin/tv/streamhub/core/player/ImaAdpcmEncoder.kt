package tv.streamhub.core.player

/**
 * Pure-Kotlin 4-bit IMA ADPCM encoder and decoder using the self-contained `SHAD` v1 packet format:
 * - Bytes `0..3`: ASCII `"SHAD"` (`0x53, 0x48, 0x41, 0x44`)
 * - Bytes `4..5`: `uint16` LE `sampleRate` (default `24000`)
 * - Bytes `6..7`: `int16` LE `predictor` (first PCM sample of the block)
 * - Byte `8`: `uint8` `stepIndex` (`0..88`)
 * - Byte `9`: `uint8` `channels` (`1`)
 * - Bytes `10..11`: `uint16` LE `encodedSampleCount` (number of ADPCM samples following predictor)
 * - Bytes `12..`: packed 4-bit IMA ADPCM nibbles (low nibble = even sample, high nibble = odd sample)
 */
class ImaAdpcmEncoder {

    private var currentStepIndex: Int = 0

    fun reset() {
        currentStepIndex = 0
    }

    fun encodeBlock(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): ByteArray {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count == 0) return ByteArray(0)
        val (packet, nextStepIndex) = encodeInternal(
            samples = samples,
            sampleCount = count,
            sampleRate = sampleRate,
            initialStepIndex = currentStepIndex,
        )
        currentStepIndex = nextStepIndex
        return packet
    }

    companion object {
        const val HEADER_SIZE_BYTES: Int = 12
        const val DEFAULT_SAMPLE_RATE: Int = 24_000
        const val DEFAULT_BLOCK_SAMPLES: Int = 961
        private const val CHANNELS_MONO: Int = 1
        private const val MAGIC_0: Byte = 0x53 // 'S'
        private const val MAGIC_1: Byte = 0x48 // 'H'
        private const val MAGIC_2: Byte = 0x41 // 'A'
        private const val MAGIC_3: Byte = 0x44 // 'D'

        val INDEX_TABLE: IntArray = intArrayOf(
            -1, -1, -1, -1, 2, 4, 6, 8,
            -1, -1, -1, -1, 2, 4, 6, 8,
        )

        val STEP_TABLE: IntArray = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
            19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
            130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
            337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
            876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
            5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
            15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
        )

        fun encodePacket(
            samples: ShortArray,
            sampleCount: Int = samples.size,
            sampleRate: Int = DEFAULT_SAMPLE_RATE,
            initialStepIndex: Int = 0,
        ): ByteArray {
            val count = sampleCount.coerceIn(0, samples.size)
            if (count == 0) return ByteArray(0)
            return encodeInternal(
                samples = samples,
                sampleCount = count,
                sampleRate = sampleRate,
                initialStepIndex = initialStepIndex,
            ).first
        }

        fun decodePacket(packet: ByteArray): ShortArray {
            require(packet.size >= HEADER_SIZE_BYTES) {
                "SHAD packet too short: ${packet.size}"
            }
            require(
                packet[0] == MAGIC_0 &&
                    packet[1] == MAGIC_1 &&
                    packet[2] == MAGIC_2 &&
                    packet[3] == MAGIC_3,
            ) {
                "Invalid SHAD packet magic"
            }

            var predictor = readInt16Le(packet, 6)
            var stepIndex = (packet[8].toInt() and 0xFF).coerceIn(0, STEP_TABLE.lastIndex)
            val encodedSampleCount = readUint16Le(packet, 10)
            val requiredPayloadBytes = (encodedSampleCount + 1) shr 1
            require(packet.size >= HEADER_SIZE_BYTES + requiredPayloadBytes) {
                "SHAD payload truncated: expected ${HEADER_SIZE_BYTES + requiredPayloadBytes}, got ${packet.size}"
            }

            val output = ShortArray(1 + encodedSampleCount)
            output[0] = predictor.toShort()
            for (i in 0 until encodedSampleCount) {
                val packed = packet[HEADER_SIZE_BYTES + (i shr 1)].toInt() and 0xFF
                val nibble = if ((i and 1) == 0) {
                    packed and 0x0F
                } else {
                    (packed ushr 4) and 0x0F
                }
                val step = STEP_TABLE[stepIndex]
                var vpdiff = step shr 3
                if ((nibble and 4) != 0) vpdiff += step
                if ((nibble and 2) != 0) vpdiff += step shr 1
                if ((nibble and 1) != 0) vpdiff += step shr 2
                predictor = if ((nibble and 8) != 0) {
                    predictor - vpdiff
                } else {
                    predictor + vpdiff
                }
                predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                stepIndex = (stepIndex + INDEX_TABLE[nibble]).coerceIn(0, STEP_TABLE.lastIndex)
                output[1 + i] = predictor.toShort()
            }
            return output
        }

        private fun encodeInternal(
            samples: ShortArray,
            sampleCount: Int,
            sampleRate: Int,
            initialStepIndex: Int,
        ): Pair<ByteArray, Int> {
            var predictor = samples[0].toInt()
            var stepIndex = initialStepIndex.coerceIn(0, STEP_TABLE.lastIndex)
            val encodedSampleCount = (sampleCount - 1).coerceIn(0, 0xFFFF)
            val payloadBytes = (encodedSampleCount + 1) shr 1
            val packet = ByteArray(HEADER_SIZE_BYTES + payloadBytes)

            packet[0] = MAGIC_0
            packet[1] = MAGIC_1
            packet[2] = MAGIC_2
            packet[3] = MAGIC_3
            writeUint16Le(packet, 4, sampleRate)
            writeInt16Le(packet, 6, predictor)
            packet[8] = stepIndex.toByte()
            packet[9] = CHANNELS_MONO.toByte()
            writeUint16Le(packet, 10, encodedSampleCount)

            for (i in 0 until encodedSampleCount) {
                val sample = samples[1 + i].toInt()
                val step = STEP_TABLE[stepIndex]
                var diff = sample - predictor
                var nibble = 0
                if (diff < 0) {
                    nibble = 8
                    diff = -diff
                }
                var vpdiff = step shr 3
                if (diff >= step) {
                    nibble = nibble or 4
                    diff -= step
                    vpdiff += step
                }
                val halfStep = step shr 1
                if (diff >= halfStep) {
                    nibble = nibble or 2
                    diff -= halfStep
                    vpdiff += halfStep
                }
                val quarterStep = step shr 2
                if (diff >= quarterStep) {
                    nibble = nibble or 1
                    vpdiff += quarterStep
                }

                predictor = if ((nibble and 8) != 0) {
                    predictor - vpdiff
                } else {
                    predictor + vpdiff
                }
                predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                stepIndex = (stepIndex + INDEX_TABLE[nibble]).coerceIn(0, STEP_TABLE.lastIndex)

                val byteIdx = HEADER_SIZE_BYTES + (i shr 1)
                if ((i and 1) == 0) {
                    packet[byteIdx] = (nibble and 0x0F).toByte()
                } else {
                    val low = packet[byteIdx].toInt() and 0x0F
                    packet[byteIdx] = (low or ((nibble and 0x0F) shl 4)).toByte()
                }
            }
            return packet to stepIndex
        }

        private fun writeUint16Le(target: ByteArray, offset: Int, value: Int) {
            target[offset] = (value and 0xFF).toByte()
            target[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        }

        private fun writeInt16Le(target: ByteArray, offset: Int, value: Int) {
            target[offset] = (value and 0xFF).toByte()
            target[offset + 1] = ((value shr 8) and 0xFF).toByte()
        }

        private fun readUint16Le(source: ByteArray, offset: Int): Int =
            (source[offset].toInt() and 0xFF) or
                ((source[offset + 1].toInt() and 0xFF) shl 8)

        private fun readInt16Le(source: ByteArray, offset: Int): Int {
            val low = source[offset].toInt() and 0xFF
            val high = source[offset + 1].toInt() // sign-extended
            return (high shl 8) or low
        }
    }
}
