package com.syncpulse.app.audio.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.annotation.RequiresApi
import com.syncpulse.app.audio.player.AudioConstants
import com.syncpulse.app.network.sync.ImaAdpcmCodec
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures non-DRM internal media/game audio on Android 10+ (API 29+) using
 * MediaProjection + AudioPlaybackCaptureConfiguration.
 *
 * Strictly EXCLUDES voice call usages by matching ONLY USAGE_MEDIA and USAGE_GAME.
 * Detects blocked/DRM silence while media is active and notifies the UI so the host
 * can switch cleanly to the built-in Local Song Queue fallback.
 */
@RequiresApi(Build.VERSION_CODES.Q)
class MediaAudioCaptureEngine(
    private val context: Context,
    private val onEncodedChunk: (encodedPayload: ByteArray, frameSamples: Int, rms: Float) -> Unit,
    private val onStatusChanged: (CaptureStatus) -> Unit
) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val running = AtomicBoolean(false)
    private val pausedForCall = AtomicBoolean(false)

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var audioRecord: AudioRecord? = null
    private var workerThread: Thread? = null
    private val adpcmState = ImaAdpcmCodec.EncoderState()

    fun setPausedForCall(paused: Boolean) {
        val prev = pausedForCall.getAndSet(paused)
        if (prev != paused && running.get()) {
            if (paused) {
                onStatusChanged(CaptureStatus.PausedForCall)
            } else {
                adpcmState.reset()
                onStatusChanged(CaptureStatus.Capturing)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(projection: MediaProjection) {
        stop()
        mediaProjection = projection
        adpcmState.reset()

        // Android 14+ requires registering a MediaProjection.Callback BEFORE capture
        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                if (running.get()) {
                    onStatusChanged(CaptureStatus.Error("Screen/audio capture permission was stopped."))
                    stop()
                }
            }
        }
        projectionCallback = cb
        projection.registerCallback(cb, Handler(Looper.getMainLooper()))

        val captureConfig = try {
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()
        } catch (e: Exception) {
            onStatusChanged(CaptureStatus.Error("Unable to configure audio capture: ${e.message}"))
            stop()
            return
        }

        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(AudioConstants.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        val chunkBytes = AudioConstants.CHUNK_BYTES_PCM16
        val minBuffer = AudioRecord.getMinBufferSize(
            AudioConstants.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(chunkBytes)

        val record = try {
            AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer * 2, chunkBytes * 4))
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()
        } catch (e: Exception) {
            onStatusChanged(CaptureStatus.Error("AudioRecord initialization failed: ${e.message}"))
            stop()
            return
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            onStatusChanged(CaptureStatus.Error("Device audio capture could not initialize. Try Local Song Queue."))
            stop()
            return
        }

        audioRecord = record
        running.set(true)

        workerThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            captureLoop(record)
        }, "SyncPulse-MediaCapture").apply { start() }
    }

    private fun captureLoop(record: AudioRecord) {
        val pcmBytes = ByteArray(AudioConstants.CHUNK_BYTES_PCM16)
        var silentDurationMs = 0L
        var drmFlagged = false
        var wasPaused = false

        try {
            record.startRecording()
            onStatusChanged(
                if (pausedForCall.get()) CaptureStatus.PausedForCall else CaptureStatus.Capturing
            )

            while (running.get()) {
                // Strictly pause outgoing stream during host phone calls
                if (pausedForCall.get()) {
                    wasPaused = true
                    Thread.sleep(40)
                    continue
                }
                if (wasPaused) {
                    wasPaused = false
                    silentDurationMs = 0L
                    drmFlagged = false
                }

                var filled = 0
                while (filled < pcmBytes.size && running.get() && !pausedForCall.get()) {
                    val read = record.read(pcmBytes, filled, pcmBytes.size - filled, AudioRecord.READ_BLOCKING)
                    if (read > 0) {
                        filled += read
                    } else if (read < 0) {
                        break
                    }
                }
                if (filled < pcmBytes.size || !running.get() || pausedForCall.get()) continue

                val samples = ImaAdpcmCodec.pcm16BytesToShorts(pcmBytes, pcmBytes.size)
                val rms = AudioConstants.computeNormalizedRms(samples)

                // Detect DRM / restricted third-party capture blocking:
                // silence sustained for ~2.8s while device media output reports active playback
                if (rms < 0.0005f) {
                    if (audioManager.isMusicActive) {
                        silentDurationMs += AudioConstants.FRAME_DURATION_MS
                        if (silentDurationMs >= 2800L && !drmFlagged) {
                            drmFlagged = true
                            onStatusChanged(
                                CaptureStatus.DrmOrSilence(
                                    "This app appears to block internal audio capture (DRM/policy). Switch to Local Song Queue to keep syncing."
                                )
                            )
                        }
                    }
                } else {
                    silentDurationMs = 0L
                    if (drmFlagged) {
                        drmFlagged = false
                        onStatusChanged(CaptureStatus.Capturing)
                    }
                }

                val encoded = ImaAdpcmCodec.encodeStereo(samples, AudioConstants.FRAME_SAMPLES, adpcmState)
                onEncodedChunk(encoded, AudioConstants.FRAME_SAMPLES, rms)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            if (running.get()) {
                onStatusChanged(CaptureStatus.Error("Capture interrupted: ${e.message}"))
            }
        } finally {
            try {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    record.stop()
                }
            } catch (_: Exception) {
            }
            try {
                record.release()
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        workerThread?.interrupt()
        workerThread = null
        audioRecord = null

        val proj = mediaProjection
        val cb = projectionCallback
        projectionCallback = null
        mediaProjection = null
        if (proj != null) {
            if (cb != null) {
                try {
                    proj.unregisterCallback(cb)
                } catch (_: Exception) {
                }
            }
            try {
                proj.stop()
            } catch (_: Exception) {
            }
        }
        if (wasRunning) {
            onStatusChanged(CaptureStatus.Idle)
        }
    }
}
