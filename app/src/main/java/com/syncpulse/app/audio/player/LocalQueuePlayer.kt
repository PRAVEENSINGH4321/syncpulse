package com.syncpulse.app.audio.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import com.syncpulse.app.QueuedTrack
import com.syncpulse.app.network.sync.ImaAdpcmCodec
import java.nio.ByteBuffer

/**
 * Built-in local audio file player powered by Media3 ExoPlayer.
 *
 * Uses TeeAudioProcessor inside DefaultAudioSink to tap decoded PCM-16 frames cleanly
 * while keeping ExoPlayer's direct speaker output muted (volume = 0f), so the Host phone
 * and all Clients play the exact same timestamped chunks via SyncedPcmPlayer in lockstep—
 * even when third-party apps block MediaProjection audio capture.
 */
@OptIn(UnstableApi::class)
class LocalQueuePlayer(
    context: Context,
    private val onEncodedChunk: (
        stereoPcm: ShortArray,
        encodedAdpcm: ByteArray,
        frameSamples: Int,
        rms: Float
    ) -> Unit,
    private val onPlaybackChanged: (
        isPlaying: Boolean,
        trackIndex: Int,
        positionMs: Long,
        durationMs: Long
    ) -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val adpcmState = ImaAdpcmCodec.EncoderState()
    private val chunker = PcmStereoChunker { stereoSamples, rms ->
        val encoded = ImaAdpcmCodec.encodeStereo(stereoSamples, AudioConstants.FRAME_SAMPLES, adpcmState)
        onEncodedChunk(stereoSamples, encoded, AudioConstants.FRAME_SAMPLES, rms)
    }

    private var wasPlayingBeforeCall = false
    private var lastEncoding = C.ENCODING_PCM_16BIT

    private val bufferSink = object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            lastEncoding = encoding
            chunker.configure(sampleRateHz, channelCount)
            adpcmState.reset()
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            if (lastEncoding != C.ENCODING_PCM_16BIT) return
            val duplicate = buffer.asReadOnlyBuffer()
            val remaining = duplicate.remaining()
            if (remaining <= 0) return
            val pcmBytes = ByteArray(remaining)
            duplicate.get(pcmBytes)
            chunker.pushPcm16(pcmBytes, remaining)
        }
    }

    private val renderersFactory = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioOutputPlaybackParameters: Boolean
        ): AudioSink {
            return DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false) // Guarantee PCM-16 output into TeeAudioProcessor
                .setAudioProcessors(arrayOf(TeeAudioProcessor(bufferSink)))
                .build()
        }
    }

    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(context, renderersFactory).build().apply {
        // Silence direct AudioTrack output so host plays via SyncedPcmPlayer aligned with clients
        volume = 0f
        repeatMode = Player.REPEAT_MODE_ALL
        addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                emitState()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                adpcmState.reset()
                chunker.reset()
                emitState()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                emitState()
            }
        })
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (exoPlayer.isPlaying) {
                emitState()
            }
            mainHandler.postDelayed(this, 400L)
        }
    }

    init {
        mainHandler.post(progressRunnable)
    }

    fun setQueue(tracks: List<QueuedTrack>, autoPlay: Boolean = false) {
        mainHandler.post {
            val items = tracks.map { track ->
                MediaItem.Builder()
                    .setMediaId(track.id)
                    .setUri(Uri.parse(track.uriString))
                    .build()
            }
            exoPlayer.setMediaItems(items, true)
            exoPlayer.prepare()
            if (autoPlay && items.isNotEmpty()) {
                exoPlayer.play()
            }
            emitState()
        }
    }

    fun appendTracks(tracks: List<QueuedTrack>, startIfIdle: Boolean = false) {
        if (tracks.isEmpty()) return
        mainHandler.post {
            val wasEmpty = exoPlayer.mediaItemCount == 0
            tracks.forEach { track ->
                exoPlayer.addMediaItem(
                    MediaItem.Builder()
                        .setMediaId(track.id)
                        .setUri(Uri.parse(track.uriString))
                        .build()
                )
            }
            if (wasEmpty) {
                exoPlayer.prepare()
                if (startIfIdle) exoPlayer.play()
            }
            emitState()
        }
    }

    fun play() {
        mainHandler.post {
            if (exoPlayer.mediaItemCount > 0) {
                if (exoPlayer.playbackState == Player.STATE_IDLE) {
                    exoPlayer.prepare()
                }
                exoPlayer.play()
            }
        }
    }

    fun pause() {
        mainHandler.post { exoPlayer.pause() }
    }

    fun togglePlayPause() {
        mainHandler.post {
            if (exoPlayer.isPlaying) exoPlayer.pause() else play()
        }
    }

    fun skipNext() {
        mainHandler.post {
            if (exoPlayer.hasNextMediaItem()) {
                exoPlayer.seekToNextMediaItem()
            }
        }
    }

    fun skipPrevious() {
        mainHandler.post {
            if (exoPlayer.hasPreviousMediaItem()) {
                exoPlayer.seekToPreviousMediaItem()
            } else {
                exoPlayer.seekTo(0L)
            }
        }
    }

    fun selectTrack(index: Int) {
        mainHandler.post {
            if (index in 0 until exoPlayer.mediaItemCount) {
                exoPlayer.seekTo(index, 0L)
                exoPlayer.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        mainHandler.post {
            val safePos = positionMs.coerceAtLeast(0L)
            adpcmState.reset()
            chunker.reset()
            exoPlayer.seekTo(safePos)
            emitState()
        }
    }

    fun removeTrackAt(index: Int) {
        mainHandler.post {
            if (index in 0 until exoPlayer.mediaItemCount) {
                exoPlayer.removeMediaItem(index)
                emitState()
            }
        }
    }

    fun clearQueue() {
        mainHandler.post {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            adpcmState.reset()
            chunker.reset()
            emitState()
        }
    }

    fun pauseForCall() {
        mainHandler.post {
            wasPlayingBeforeCall = exoPlayer.isPlaying
            if (wasPlayingBeforeCall) {
                exoPlayer.pause()
            }
        }
    }

    fun resumeAfterCallIfNeeded() {
        mainHandler.post {
            if (wasPlayingBeforeCall) {
                wasPlayingBeforeCall = false
                exoPlayer.play()
            }
        }
    }

    fun release() {
        mainHandler.removeCallbacks(progressRunnable)
        mainHandler.post {
            exoPlayer.release()
        }
    }

    private fun emitState() {
        val duration = exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        onPlaybackChanged(
            exoPlayer.isPlaying,
            exoPlayer.currentMediaItemIndex.coerceAtLeast(0),
            exoPlayer.currentPosition.coerceAtLeast(0L),
            duration
        )
    }
}
