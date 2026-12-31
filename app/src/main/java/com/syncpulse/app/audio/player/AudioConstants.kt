package com.syncpulse.app.audio.player

import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

object AudioConstants {
    const val SAMPLE_RATE = 48_000
    const val CHANNELS = 2
    const val FRAME_SAMPLES = 960 // 20 ms at 48 kHz
    const val FRAME_DURATION_MS = 20L
    const val BYTES_PER_SAMPLE = 2 // PCM-16
    const val CHUNK_SHORTS = FRAME_SAMPLES * CHANNELS
    const val CHUNK_BYTES_PCM16 = CHUNK_SHORTS * BYTES_PER_SAMPLE // 3840 bytes -> 967 bytes IMA-ADPCM

    // Fixed lead time added to targetPlayAtHostUs so outdoor Wi-Fi jitter is absorbed smoothly
    const val TARGET_SYNC_LEAD_MS = 160
    const val TARGET_SYNC_LEAD_US = TARGET_SYNC_LEAD_MS * 1_000L

    fun computeNormalizedRms(samples: ShortArray, count: Int = samples.size): Float {
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble() / 32768.0
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count).toFloat()
        // Mild boost curve for pleasant visual orb movement at normal listening levels
        return (rms * 3.1f).coerceIn(0f, 1f)
    }
}

/**
 * Converts arbitrary PCM-16 mono/stereo buffers at any common sample rate (44.1 kHz, 48 kHz, etc.)
 * into fixed 960-frame (20 ms) 48 kHz stereo PCM-16 chunks with zero-click linear interpolation.
 */
class PcmStereoChunker(
    private val targetSampleRate: Int = AudioConstants.SAMPLE_RATE,
    private val chunkFrames: Int = AudioConstants.FRAME_SAMPLES,
    private val onChunk: (stereoSamples: ShortArray, rms: Float) -> Unit
) {
    private val outBuf = ShortArray(chunkFrames * 2)
    private var outFramePos = 0

    private var inputSampleRate = targetSampleRate
    private var inputChannels = 2
    private var fracPos = 0.0
    private var prevLeft = 0f
    private var prevRight = 0f

    fun configure(sampleRateHz: Int, channelCount: Int) {
        if (sampleRateHz <= 0 || channelCount <= 0) return
        if (sampleRateHz != inputSampleRate || channelCount != inputChannels) {
            inputSampleRate = sampleRateHz
            inputChannels = channelCount
            fracPos = 0.0
            prevLeft = 0f
            prevRight = 0f
            outFramePos = 0
        }
    }

    fun reset() {
        fracPos = 0.0
        prevLeft = 0f
        prevRight = 0f
        outFramePos = 0
    }

    fun pushPcm16(bytes: ByteArray, length: Int = bytes.size) {
        val sampleCount = length / 2
        val inFrames = sampleCount / inputChannels
        if (inFrames <= 0) return

        // Fast path: already 48 kHz stereo
        if (inputSampleRate == targetSampleRate && inputChannels == 2) {
            var byteIdx = 0
            for (f in 0 until inFrames) {
                val loL = bytes[byteIdx].toInt() and 0xFF
                val hiL = bytes[byteIdx + 1].toInt()
                val loR = bytes[byteIdx + 2].toInt() and 0xFF
                val hiR = bytes[byteIdx + 3].toInt()
                byteIdx += 4
                writeFrame(
                    ((hiL shl 8) or loL).toShort(),
                    ((hiR shl 8) or loR).toShort()
                )
            }
            return
        }

        // General path: upmix mono/multichannel to stereo and linearly resample to 48 kHz
        val left = FloatArray(inFrames)
        val right = FloatArray(inFrames)
        var byteIdx = 0
        for (f in 0 until inFrames) {
            val l = readShortLe(bytes, byteIdx).toFloat()
            val r = if (inputChannels >= 2) readShortLe(bytes, byteIdx + 2).toFloat() else l
            left[f] = l
            right[f] = r
            byteIdx += inputChannels * 2
        }

        val step = inputSampleRate.toDouble() / targetSampleRate.toDouble()
        var pos = fracPos
        while (pos < inFrames.toDouble()) {
            val idx0 = pos.toInt()
            val frac = (pos - idx0).toFloat()
            val l0 = if (idx0 == 0) prevLeft else left[idx0 - 1]
            val r0 = if (idx0 == 0) prevRight else right[idx0 - 1]
            val l1 = left[idx0]
            val r1 = right[idx0]
            val outL = (l0 + (l1 - l0) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            val outR = (r0 + (r1 - r0) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            writeFrame(outL, outR)
            pos += step
        }
        fracPos = pos - inFrames.toDouble()
        prevLeft = left[inFrames - 1]
        prevRight = right[inFrames - 1]
    }

    private fun writeFrame(left: Short, right: Short) {
        val base = outFramePos * 2
        outBuf[base] = left
        outBuf[base + 1] = right
        outFramePos++
        if (outFramePos >= chunkFrames) {
            val chunkCopy = outBuf.copyOf()
            val rms = AudioConstants.computeNormalizedRms(chunkCopy)
            outFramePos = 0
            onChunk(chunkCopy, rms)
        }
    }

    private fun readShortLe(bytes: ByteArray, offset: Int): Short {
        val lo = bytes[offset].toInt() and 0xFF
        val hi = bytes[offset + 1].toInt()
        return ((hi shl 8) or lo).toShort()
    }
}

/**
 * Generates a soft, musical 240 ms (12 chunks × 20 ms) stereo sync calibration chime
 * (A4 440 Hz -> A5 880 Hz double pulse with smooth envelope) played simultaneously on
 * Host and all Clients so users can dial in Bluetooth offset accurately by ear outdoors.
 */
object SyncChimeGenerator {
    fun generateChunks(
        chunkCount: Int = 12,
        frameSamples: Int = AudioConstants.FRAME_SAMPLES,
        sampleRate: Int = AudioConstants.SAMPLE_RATE
    ): List<ShortArray> {
        val totalFrames = chunkCount * frameSamples
        val chunks = ArrayList<ShortArray>(chunkCount)
        for (c in 0 until chunkCount) {
            val pcm = ShortArray(frameSamples * 2)
            for (f in 0 until frameSamples) {
                val globalFrame = c * frameSamples + f
                val tSec = globalFrame.toDouble() / sampleRate.toDouble()
                val progress = globalFrame.toDouble() / totalFrames.toDouble()
                // Crisp double chime: soft clickless transient at start & octave chime halfway
                val freq = if (progress < 0.45) 523.25 else 783.99 // C5 -> G5
                val localProgress = if (progress < 0.45) progress / 0.45 else (progress - 0.45) / 0.55
                val attack = (localProgress / 0.06).coerceIn(0.0, 1.0)
                val decay = (1.0 - localProgress) * (1.0 - localProgress)
                val env = attack * decay
                val sample = (sin(2.0 * PI * freq * tSec) * env * 14_000.0).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
                pcm[f * 2] = sample
                pcm[f * 2 + 1] = sample
            }
            chunks.add(pcm)
        }
        return chunks
    }
}
