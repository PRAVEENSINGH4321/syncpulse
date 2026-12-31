package com.syncpulse.app.audio.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Process
import android.os.SystemClock
import com.syncpulse.app.ClientSyncStatus
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Low-latency synchronized PCM AudioTrack player with a timestamped jitter buffer,
 * gentle drift correction (playback-rate nudge + crossfaded micro frame trim/pad fallback),
 * manual per-device latency offset (-200 ms..+200 ms), and instant call-mute gating.
 */
class SyncedPcmPlayer(
    private val sampleRate: Int = AudioConstants.SAMPLE_RATE,
    private val channels: Int = AudioConstants.CHANNELS,
    private val onMetrics: (driftMs: Int, status: ClientSyncStatus, amplitude: Float) -> Unit
) {

    private data class QueuedChunk(
        val targetPlayAtHostUs: Long,
        val clockOffsetUs: Double,
        val samples: ShortArray
    )

    private val bufferLock = Object()
    private val jitterBuffer = TreeMap<Long, QueuedChunk>()
    private val running = AtomicBoolean(false)

    private var audioTrack: AudioTrack? = null
    private var playbackThread: Thread? = null
    private var writtenFrames = 0L
    private var currentPlaybackRate = 1.0f
    private var supportsRateParams = true
    private var lastAppliedGain = 0f

    @Volatile
    var manualOffsetMs: Int = 0

    @Volatile
    var volume: Float = 0.9f

    @Volatile
    var isUserMuted: Boolean = false

    @Volatile
    var isCallMuted: Boolean = false

    @Volatile
    var isHostPaused: Boolean = false

    fun start() {
        if (!running.compareAndSet(false, true)) return
        writtenFrames = 0L
        currentPlaybackRate = 1.0f
        lastAppliedGain = 0f

        val channelOut = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelOut, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(AudioConstants.CHUNK_BYTES_PCM16)
        val bufferBytes = maxOf(minBuf * 2, AudioConstants.CHUNK_BYTES_PCM16 * 6)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelOut)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack = track
        playbackThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            playbackLoop(track)
        }, "SyncPulse-SyncedPlayer").apply { start() }
    }

    fun enqueue(targetPlayAtHostUs: Long, clockOffsetUs: Double, stereoSamples: ShortArray) {
        if (!running.get()) return
        synchronized(bufferLock) {
            // Prevent unbounded growth if network delivers a burst
            while (jitterBuffer.size >= 40) {
                jitterBuffer.pollFirstEntry()
            }
            jitterBuffer[targetPlayAtHostUs] = QueuedChunk(
                targetPlayAtHostUs = targetPlayAtHostUs,
                clockOffsetUs = clockOffsetUs,
                samples = stereoSamples
            )
            bufferLock.notifyAll()
        }
    }

    fun clearBuffer() {
        synchronized(bufferLock) {
            jitterBuffer.clear()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        synchronized(bufferLock) {
            jitterBuffer.clear()
            bufferLock.notifyAll()
        }
        playbackThread?.interrupt()
        playbackThread = null
        audioTrack = null
    }

    private fun playbackLoop(track: AudioTrack) {
        var lastMetricsEmitMs = 0L
        var smoothedAmp = 0f

        try {
            track.play()
            while (running.get()) {
                val chunk = synchronized(bufferLock) {
                    if (jitterBuffer.isEmpty()) {
                        bufferLock.wait(80L)
                        return@synchronized null
                    }
                    jitterBuffer.pollFirstEntry()?.value
                } ?: continue

                if (isHostPaused) {
                    smoothedAmp *= 0.8f
                    val status = if (isCallMuted) ClientSyncStatus.CALL_MUTED else ClientSyncStatus.SYNCED
                    onMetrics(0, status, smoothedAmp)
                    continue
                }

                val nowClientUs = SystemClock.elapsedRealtimeNanos() / 1_000L
                val scheduledClientUs = chunk.targetPlayAtHostUs -
                    chunk.clockOffsetUs.toLong() +
                    (manualOffsetMs * 1_000L)

                val headFrames = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                val queuedFrames = (writtenFrames - headFrames).coerceAtLeast(0L)
                val queuedInTrackUs = (queuedFrames * 1_000_000L) / sampleRate

                val expectedPlayClientUs = nowClientUs + queuedInTrackUs
                val driftUs = expectedPlayClientUs - scheduledClientUs
                val driftMs = (driftUs / 1_000L).toInt()

                // Very late chunk (>150 ms behind schedule): skip cleanly to catch up
                if (driftMs > 150) {
                    continue
                }

                // Very early chunk (>150 ms ahead of schedule): wait briefly before writing
                if (driftMs < -150) {
                    val sleepMs = ((abs(driftMs) - 60)).coerceIn(1, 120).toLong()
                    Thread.sleep(sleepMs)
                }

                val rawSamples = chunk.samples
                val rawRms = AudioConstants.computeNormalizedRms(rawSamples)
                smoothedAmp = if (rawRms > smoothedAmp) {
                    smoothedAmp * 0.45f + rawRms * 0.55f
                } else {
                    smoothedAmp * 0.86f + rawRms * 0.14f
                }

                val absDrift = abs(driftMs)
                val adjustedSamples = applyDriftCorrection(track, rawSamples, driftMs, absDrift)

                val targetGain = if (isCallMuted || isUserMuted) 0f else volume.coerceIn(0f, 1f)
                val outputSamples = applySmoothGain(adjustedSamples, targetGain)

                val written = track.write(outputSamples, 0, outputSamples.size, AudioTrack.WRITE_BLOCKING)
                if (written > 0) {
                    writtenFrames += (written / channels)
                }

                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastMetricsEmitMs >= 100L) {
                    lastMetricsEmitMs = nowMs
                    val syncStatus = when {
                        isCallMuted -> ClientSyncStatus.CALL_MUTED
                        absDrift < 12 -> ClientSyncStatus.TIGHTLY_LOCKED
                        absDrift <= 45 -> ClientSyncStatus.SYNCED
                        else -> ClientSyncStatus.SYNCING
                    }
                    onMetrics(driftMs.coerceIn(-999, 999), syncStatus, if (isCallMuted) 0f else smoothedAmp)
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Exception) {
        } finally {
            try {
                track.pause()
                track.flush()
                track.release()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Gentle drift correction with hysteresis so audio stays smoothly locked with no blips:
     * 1) Within 10 ms: relax speed back to 1.0f.
     * 2) 15..30 ms: gentle 0.8% playback speed nudge.
     * 3) 30..150 ms: subtle 2.4% playback speed nudge; if PlaybackParams is unsupported,
     *    falls back to crossfaded micro frame trim/pad (~2 ms per chunk).
     */
    private fun applyDriftCorrection(
        track: AudioTrack,
        samples: ShortArray,
        driftMs: Int,
        absDrift: Int
    ): ShortArray {
        val desiredRate = when {
            absDrift < 10 -> 1.0f
            absDrift <= 15 && currentPlaybackRate == 1.0f -> 1.0f // hysteresis deadband
            absDrift <= 30 -> if (driftMs > 0) 1.008f else 0.992f
            absDrift <= 150 -> if (driftMs > 0) 1.024f else 0.976f
            else -> 1.0f
        }

        if (supportsRateParams && track.playState == AudioTrack.PLAYSTATE_PLAYING) {
            if (abs(desiredRate - currentPlaybackRate) >= 0.004f) {
                try {
                    val params = PlaybackParams().setSpeed(desiredRate).setPitch(1.0f)
                    track.playbackParams = params
                    currentPlaybackRate = desiredRate
                } catch (_: Exception) {
                    supportsRateParams = false
                }
            }
            if (supportsRateParams) return samples
        }

        // Fallback: micro frame trim/pad (~2 ms) only when drift exceeds 30 ms
        if (absDrift <= 30) return samples
        val totalFrames = samples.size / channels
        val deltaFrames = minOf(96, totalFrames / 8) // ~2 ms at 48 kHz
        return if (driftMs > 0) {
            trimFramesSmooth(samples, totalFrames, deltaFrames)
        } else {
            padFramesSmooth(samples, totalFrames, deltaFrames)
        }
    }

    private fun trimFramesSmooth(src: ShortArray, totalFrames: Int, dropFrames: Int): ShortArray {
        val keep = (totalFrames - dropFrames).coerceAtLeast(1)
        val out = ShortArray(keep * channels)
        val crossfadeFrames = minOf(32, dropFrames)
        val cutStart = keep - crossfadeFrames
        System.arraycopy(src, 0, out, 0, keep * channels)
        for (f in 0 until crossfadeFrames) {
            val alpha = f.toFloat() / crossfadeFrames.toFloat()
            val outBase = (cutStart + f) * channels
            val tailBase = (totalFrames - crossfadeFrames + f) * channels
            for (c in 0 until channels) {
                val a = src[outBase + c].toFloat()
                val b = src[tailBase + c].toFloat()
                out[outBase + c] = (a * (1f - alpha) + b * alpha).toInt().toShort()
            }
        }
        return out
    }

    private fun padFramesSmooth(src: ShortArray, totalFrames: Int, extraFrames: Int): ShortArray {
        val out = ShortArray((totalFrames + extraFrames) * channels)
        System.arraycopy(src, 0, out, 0, src.size)
        val lastBase = (totalFrames - 1) * channels
        // Smooth cosine-like decay from exact last sample (avoids discontinuous 0.5x step click)
        for (f in 0 until extraFrames) {
            val t = (f + 1).toFloat() / (extraFrames + 1).toFloat()
            val gain = 1f - (t * t)
            val dstBase = (totalFrames + f) * channels
            for (c in 0 until channels) {
                out[dstBase + c] = (src[lastBase + c] * gain).toInt().toShort()
            }
        }
        return out
    }

    private fun applySmoothGain(src: ShortArray, targetGain: Float): ShortArray {
        val startGain = lastAppliedGain
        lastAppliedGain = targetGain
        if (startGain == 1f && targetGain == 1f) return src
        if (startGain == 0f && targetGain == 0f) return ShortArray(src.size)

        val out = ShortArray(src.size)
        val frames = src.size / channels
        val invFrames = if (frames > 0) 1f / frames.toFloat() else 1f
        for (f in 0 until frames) {
            val gain = startGain + (targetGain - startGain) * (f * invFrames)
            val base = f * channels
            for (c in 0 until channels) {
                out[base + c] = (src[base + c] * gain).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
        return out
    }
}
