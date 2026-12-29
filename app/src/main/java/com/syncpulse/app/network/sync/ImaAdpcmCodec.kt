package com.syncpulse.app.network.sync

/**
 * Pure-Kotlin 4:1 stereo/mono IMA-ADPCM codec.
 *
 * Compresses 48 kHz 16-bit stereo PCM (1.536 Mbps) to ~384 kbps so a 20 ms
 * chunk fits cleanly in a single UDP datagram (~990 bytes) with zero IP
 * fragmentation and zero native CMake/NDK dependency.
 *
 * Block layout for stereo (2 channels):
 *   Byte 0..1 : Left initial sample (PCM-16 LE)
 *   Byte 2    : Left initial step index (0..88)
 *   Byte 3    : Reserved (0)
 *   Byte 4..5 : Right initial sample (PCM-16 LE)
 *   Byte 6    : Right initial step index (0..88)
 *   Byte 7    : Reserved (0)
 *   Byte 8..  : One byte per subsequent frame (low nibble = L, high nibble = R)
 */
object ImaAdpcmCodec {

    private val INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    )

    private val STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    class EncoderState {
        var leftPredictor = 0
        var leftStepIndex = 0
        var rightPredictor = 0
        var rightStepIndex = 0

        fun reset() {
            leftPredictor = 0
            leftStepIndex = 0
            rightPredictor = 0
            rightStepIndex = 0
        }
    }

    fun encodeStereo(pcmSamples: ShortArray, frameCount: Int, state: EncoderState? = null): ByteArray {
        if (frameCount <= 0) return ByteArray(0)
        val out = ByteArray(8 + (frameCount - 1))

        var lp = pcmSamples[0].toInt()
        var li = state?.leftStepIndex ?: 0
        var rp = pcmSamples[1].toInt()
        var ri = state?.rightStepIndex ?: 0

        // Write header
        out[0] = (lp and 0xFF).toByte()
        out[1] = ((lp ushr 8) and 0xFF).toByte()
        out[2] = li.toByte()
        out[3] = 0
        out[4] = (rp and 0xFF).toByte()
        out[5] = ((rp ushr 8) and 0xFF).toByte()
        out[6] = ri.toByte()
        out[7] = 0

        var outIdx = 8
        for (frame in 1 until frameCount) {
            val leftSample = pcmSamples[frame * 2].toInt()
            val rightSample = pcmSamples[frame * 2 + 1].toInt()

            val leftRes = encodeSample(leftSample, lp, li)
            lp = leftRes.first
            li = leftRes.second
            val leftNibble = leftRes.third

            val rightRes = encodeSample(rightSample, rp, ri)
            rp = rightRes.first
            ri = rightRes.second
            val rightNibble = rightRes.third

            out[outIdx++] = ((leftNibble and 0x0F) or ((rightNibble and 0x0F) shl 4)).toByte()
        }

        state?.let {
            it.leftPredictor = lp
            it.leftStepIndex = li
            it.rightPredictor = rp
            it.rightStepIndex = ri
        }
        return out
    }

    fun decodeStereo(data: ByteArray, frameCount: Int): ShortArray {
        if (frameCount <= 0 || data.size < 8) return ShortArray(0)
        val out = ShortArray(frameCount * 2)

        var lp = ((data[0].toInt() and 0xFF) or (data[1].toInt() shl 8)).toShort().toInt()
        var li = (data[2].toInt() and 0xFF).coerceIn(0, 88)
        var rp = ((data[4].toInt() and 0xFF) or (data[5].toInt() shl 8)).toShort().toInt()
        var ri = (data[6].toInt() and 0xFF).coerceIn(0, 88)

        out[0] = lp.toShort()
        out[1] = rp.toShort()

        val maxFrames = minOf(frameCount, 1 + (data.size - 8))
        var inIdx = 8
        for (frame in 1 until maxFrames) {
            val packed = data[inIdx++].toInt() and 0xFF
            val leftNibble = packed and 0x0F
            val rightNibble = (packed ushr 4) and 0x0F

            val leftRes = decodeSample(leftNibble, lp, li)
            lp = leftRes.first
            li = leftRes.second

            val rightRes = decodeSample(rightNibble, rp, ri)
            rp = rightRes.first
            ri = rightRes.second

            out[frame * 2] = lp.toShort()
            out[frame * 2 + 1] = rp.toShort()
        }
        return out
    }

    private fun encodeSample(sample: Int, predictorIn: Int, indexIn: Int): Triple<Int, Int, Int> {
        var predictor = predictorIn
        var index = indexIn.coerceIn(0, 88)
        val step = STEP_TABLE[index]
        var diff = sample - predictor
        var nibble = 0
        if (diff < 0) {
            nibble = 8
            diff = -diff
        }

        var delta = step shr 3
        var tempStep = step
        if (diff >= tempStep) {
            nibble = nibble or 4
            diff -= tempStep
            delta += tempStep
        }
        tempStep = tempStep shr 1
        if (diff >= tempStep) {
            nibble = nibble or 2
            diff -= tempStep
            delta += tempStep
        }
        tempStep = tempStep shr 1
        if (diff >= tempStep) {
            nibble = nibble or 1
            delta += tempStep
        }

        predictor = if ((nibble and 8) != 0) predictor - delta else predictor + delta
        predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        index = (index + INDEX_TABLE[nibble and 0x0F]).coerceIn(0, 88)
        return Triple(predictor, index, nibble)
    }

    private fun decodeSample(nibble: Int, predictorIn: Int, indexIn: Int): Pair<Int, Int> {
        var predictor = predictorIn
        var index = indexIn.coerceIn(0, 88)
        val step = STEP_TABLE[index]

        var delta = step shr 3
        if ((nibble and 4) != 0) delta += step
        if ((nibble and 2) != 0) delta += step shr 1
        if ((nibble and 1) != 0) delta += step shr 2

        predictor = if ((nibble and 8) != 0) predictor - delta else predictor + delta
        predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        index = (index + INDEX_TABLE[nibble and 0x0F]).coerceIn(0, 88)
        return Pair(predictor, index)
    }

    fun pcm16BytesToShorts(bytes: ByteArray, length: Int = bytes.size): ShortArray {
        val sampleCount = length / 2
        val out = ShortArray(sampleCount)
        var i = 0
        var s = 0
        while (s < sampleCount) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            out[s] = ((hi shl 8) or lo).toShort()
            i += 2
            s++
        }
        return out
    }

    fun shortsToPcm16Bytes(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        var i = 0
        for (sample in samples) {
            val v = sample.toInt()
            out[i++] = (v and 0xFF).toByte()
            out[i++] = ((v ushr 8) and 0xFF).toByte()
        }
        return out
    }
}
