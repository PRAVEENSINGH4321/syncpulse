package com.syncpulse.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.syncpulse.app.CaptureMode
import com.syncpulse.app.HostUiState
import com.syncpulse.app.MainActivity
import com.syncpulse.app.NetworkTransportMode
import com.syncpulse.app.QueuedTrack
import com.syncpulse.app.R
import com.syncpulse.app.SyncPulseApp
import com.syncpulse.app.audio.capture.CaptureStatus
import com.syncpulse.app.audio.capture.MediaAudioCaptureEngine
import com.syncpulse.app.audio.player.AudioConstants
import com.syncpulse.app.audio.player.LocalQueuePlayer
import com.syncpulse.app.audio.player.SyncChimeGenerator
import com.syncpulse.app.audio.player.SyncedPcmPlayer
import com.syncpulse.app.callguard.CallGuardMonitor
import com.syncpulse.app.network.sync.ImaAdpcmCodec
import com.syncpulse.app.network.sync.LocalHotspotManager
import com.syncpulse.app.network.sync.RoomHostServer
import com.syncpulse.app.network.sync.SyncProtocol
import java.util.concurrent.Executors

/**
 * Foreground service keeping Host Room discovery, UDP broadcasting, MediaProjection capture,
 * Local Song Queue (Media3 ExoPlayer), and Call Guard active outdoors with the screen locked.
 *
 * Strictly complies with Android 14+ foreground service type rules:
 * - Starts with FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK.
 * - Promotes to MEDIA_PROJECTION | MEDIA_PLAYBACK ONLY after user grants MediaProjection consent.
 */
class SyncPulseHostService : Service() {

    inner class LocalBinder : Binder() {
        val service: SyncPulseHostService
            get() = this@SyncPulseHostService
    }

    private val binder = LocalBinder()
    private val app: SyncPulseApp
        get() = application as SyncPulseApp

    private val sendExecutor = Executors.newSingleThreadExecutor()

    private lateinit var hotspotManager: LocalHotspotManager
    private lateinit var callGuard: CallGuardMonitor
    private var wakeLock: PowerManager.WakeLock? = null

    private var roomServer: RoomHostServer? = null
    private var captureEngine: MediaAudioCaptureEngine? = null
    private var localQueuePlayer: LocalQueuePlayer? = null
    private var hostSpeakerPlayer: SyncedPcmPlayer? = null

    @Volatile
    private var targetLeadMs: Int = 180

    private var roomCode: String = ""
    private var sessionToken: String = ""
    private var isMediaProjectionActive = false
    private val trackQueue = mutableListOf<QueuedTrack>()

    override fun onCreate() {
        super.onCreate()
        hotspotManager = LocalHotspotManager(this)
        callGuard = CallGuardMonitor(this) { isInterrupted, reason ->
            handleHostCallStateChanged(isInterrupted, reason)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_HOST -> {
                promoteForeground(includeMediaProjection = isMediaProjectionActive)
                ensureHostStarted()
            }
            ACTION_START_LIVE_CAPTURE -> {
                val resultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, android.app.Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                }
                if (resultData != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ensureHostStarted()
                    startLiveMediaCapture(resultCode, resultData)
                }
            }
            ACTION_STOP_HOST -> {
                stopEverything()
                stopSelf()
            }
            else -> {
                if (roomServer == null) {
                    promoteForeground(includeMediaProjection = false)
                    ensureHostStarted()
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Crucial: releasing LocalOnlyHotspotReservation when user swipes SyncPulse away
        // prevents Android's SoftAP driver from getting wedged until reboot!
        stopEverything()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopEverything()
        sendExecutor.shutdownNow()
        super.onDestroy()
    }

    fun startOrRestartHotspot() {
        val wifiOn = hotspotManager.isWifiEnabled()
        if (!wifiOn && !hotspotManager.isApInterfaceActive()) {
            app.updateHostState {
                it.copy(
                    isWifiEnabled = false,
                    needsWifiPanel = true,
                    isStartingHotspot = false,
                    hotspotError = "Turn on Wi-Fi first so Android can start Local Hotspot, or enable Personal Hotspot."
                )
            }
            return
        }
        app.updateHostState {
            it.copy(
                isWifiEnabled = wifiOn,
                needsWifiPanel = false,
                isStartingHotspot = true,
                hotspotError = null,
                statusMessage = "Starting Local Hotspot..."
            )
        }
        hotspotManager.startLocalOnlyHotspot { info ->
            val initialIp = hotspotManager.findBestLocalIpv4()
            app.updateHostState { state ->
                state.copy(
                    hostIp = initialIp,
                    isWifiEnabled = hotspotManager.isWifiEnabled(),
                    needsWifiPanel = info.needsWifiOn,
                    isStartingHotspot = false,
                    transportMode = if (info.active) NetworkTransportMode.LOCAL_HOTSPOT else NetworkTransportMode.LOCAL_WIFI,
                    hotspotActive = info.active,
                    hotspotSsid = info.ssid,
                    hotspotPassphrase = info.passphrase,
                    hotspotError = info.error,
                    statusMessage = when {
                        info.active -> "Local Hotspot active • Share QR or 4-digit code"
                        info.needsWifiOn -> "Turn on Wi-Fi first"
                        info.error != null -> "Using local Wi-Fi / Personal Hotspot"
                        else -> "Hotspot stopped • Using local Wi-Fi"
                    }
                )
            }
            if (info.active) {
                // SoftAP interfaces often receive their IPv4 address 500–2000ms after onStarted()
                safeSend {
                    repeat(12) {
                        val apIp = hotspotManager.findBestLocalIpv4(preferApOnly = true)
                        if (apIp.isNotBlank()) {
                            app.updateHostState { it.copy(hostIp = apIp) }
                            return@safeSend
                        }
                        try {
                            Thread.sleep(350)
                        } catch (_: InterruptedException) {
                            return@safeSend
                        }
                    }
                    val fallbackIp = hotspotManager.findBestLocalIpv4()
                    if (fallbackIp != "127.0.0.1") {
                        app.updateHostState { it.copy(hostIp = fallbackIp) }
                    }
                }
            }
        }
    }

    fun consumeWifiPanelRequest() {
        app.updateHostState { it.copy(needsWifiPanel = false) }
    }

    fun stopHotspotAndUseWifi() {
        hotspotManager.stopLocalOnlyHotspot()
        val ip = hotspotManager.findBestLocalIpv4()
        app.updateHostState {
            it.copy(
                hostIp = ip,
                transportMode = NetworkTransportMode.LOCAL_WIFI,
                hotspotActive = false,
                hotspotSsid = null,
                hotspotPassphrase = null,
                hotspotError = null,
                statusMessage = "Using local Wi-Fi / Personal Hotspot ($ip)"
            )
        }
    }

    fun refreshLocalIp() {
        val ip = hotspotManager.findBestLocalIpv4()
        val wifiOn = hotspotManager.isWifiEnabled()
        val apOn = hotspotManager.isApInterfaceActive()
        app.updateHostState {
            it.copy(
                hostIp = ip,
                isWifiEnabled = wifiOn,
                statusMessage = when {
                    it.hotspotActive -> "Local Hotspot active ($ip)"
                    apOn -> "Personal Hotspot active ($ip)"
                    wifiOn -> "Local Wi-Fi ready ($ip)"
                    else -> "Wi-Fi & Hotspot are OFF"
                }
            )
        }
    }

    fun switchToLocalSongQueue() {
        stopLiveMediaCapture()
        roomServer?.captureMode = CaptureMode.LOCAL_SONG_QUEUE
        roomServer?.isDrmBlocked = false
        safeSend { roomServer?.broadcastHostState() }
        app.updateHostState {
            it.copy(
                captureMode = CaptureMode.LOCAL_SONG_QUEUE,
                isLiveCaptureActive = false,
                isDrmOrSilenceDetected = false,
                statusMessage = if (trackQueue.isEmpty()) {
                    "Local Song Queue ready • Add songs to sync"
                } else {
                    "Playing from Local Song Queue"
                }
            )
        }
    }

    fun addTracksToQueue(tracks: List<QueuedTrack>) {
        if (tracks.isEmpty()) return
        val wasEmpty = trackQueue.isEmpty()
        trackQueue.addAll(tracks)
        app.updateHostState { state ->
            state.copy(
                queue = trackQueue.toList(),
                statusMessage = "Added ${tracks.size} track(s) to queue"
            )
        }
        ensureLocalQueueInitialized()
        localQueuePlayer?.appendTracks(tracks, startIfIdle = wasEmpty && app.hostState.value.captureMode == CaptureMode.LOCAL_SONG_QUEUE)
    }

    fun toggleQueuePlayPause() {
        if (app.hostState.value.captureMode != CaptureMode.LOCAL_SONG_QUEUE) {
            switchToLocalSongQueue()
        }
        ensureLocalQueueInitialized()
        localQueuePlayer?.togglePlayPause()
    }

    fun skipNextTrack() {
        localQueuePlayer?.skipNext()
    }

    fun skipPreviousTrack() {
        localQueuePlayer?.skipPrevious()
    }

    fun setTargetLeadMs(ms: Int) {
        val clamped = ms.coerceIn(100, 350)
        targetLeadMs = clamped
        app.savedTargetLeadMs = clamped
        app.updateHostState { it.copy(targetLeadMs = clamped) }
    }

    fun seekQueueTo(positionMs: Long) {
        hostSpeakerPlayer?.clearBuffer()
        localQueuePlayer?.seekTo(positionMs)
    }

    /**
     * Broadcasts a soft 240 ms stereo sync calibration chime (C5 -> G5) scheduled
     * identically on Host and all Clients so users can verify alignment by ear outdoors.
     */
    fun playSyncTestChime() {
        val startHostUs = RoomHostServer.monotonicUs() + (targetLeadMs * 1_000L)
        safeSend {
            val chunks = SyncChimeGenerator.generateChunks()
            val adpcmState = ImaAdpcmCodec.EncoderState()
            val server = roomServer
            chunks.forEachIndexed { idx, pcm ->
                val targetUs = startHostUs + (idx * AudioConstants.FRAME_DURATION_MS * 1_000L)
                hostSpeakerPlayer?.enqueue(targetUs, 0.0, pcm)
                if (server != null && server.clientCount > 0) {
                    val encoded = ImaAdpcmCodec.encodeStereo(pcm, AudioConstants.FRAME_SAMPLES, adpcmState)
                    server.broadcastAudioChunk(
                        encodedPayload = encoded,
                        targetPlayAtHostUs = targetUs,
                        chunkFrameSamples = AudioConstants.FRAME_SAMPLES
                    )
                }
            }
            app.setHostAmplitude(0.85f)
        }
        app.updateHostState { it.copy(statusMessage = "Played sync test chime") }
    }

    fun removeTrackAt(index: Int) {
        if (index !in trackQueue.indices) return
        trackQueue.removeAt(index)
        localQueuePlayer?.removeTrackAt(index)
        app.updateHostState {
            it.copy(
                queue = trackQueue.toList(),
                currentTrackIndex = it.currentTrackIndex.coerceIn(0, (trackQueue.size - 1).coerceAtLeast(0))
            )
        }
    }

    fun clearQueue() {
        trackQueue.clear()
        localQueuePlayer?.clearQueue()
        hostSpeakerPlayer?.clearBuffer()
        app.updateHostState {
            it.copy(
                queue = emptyList(),
                currentTrackIndex = 0,
                isQueuePlaying = false,
                currentPositionMs = 0L,
                currentDurationMs = 0L,
                statusMessage = "Song queue cleared"
            )
        }
    }

    fun selectTrack(index: Int) {
        if (app.hostState.value.captureMode != CaptureMode.LOCAL_SONG_QUEUE) {
            switchToLocalSongQueue()
        }
        ensureLocalQueueInitialized()
        localQueuePlayer?.selectTrack(index)
    }

    fun stopLiveMediaCapture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            captureEngine?.stop()
        }
        captureEngine = null
        if (isMediaProjectionActive) {
            isMediaProjectionActive = false
            promoteForeground(includeMediaProjection = false)
        }
        app.updateHostState {
            it.copy(isLiveCaptureActive = false, isDrmOrSilenceDetected = false)
        }
    }

    private fun ensureHostStarted() {
        if (roomServer != null) return

        acquireWakeLock()
        hotspotManager.acquireMulticastLock()

        val generated = SyncProtocol.generateRoomCode(4)
        targetLeadMs = app.savedTargetLeadMs
        roomCode = generated
        sessionToken = generated
        val ip = hotspotManager.findBestLocalIpv4()

        val server = RoomHostServer(
            hostName = app.deviceName,
            roomCode = roomCode,
            sessionToken = sessionToken,
            udpPort = SyncProtocol.DEFAULT_UDP_PORT,
            tcpPort = SyncProtocol.DEFAULT_TCP_PORT,
            sampleRate = AudioConstants.SAMPLE_RATE,
            channels = AudioConstants.CHANNELS,
            frameSamples = AudioConstants.FRAME_SAMPLES,
            codec = SyncProtocol.CODEC_IMA_ADPCM,
            targetLeadMs = AudioConstants.TARGET_SYNC_LEAD_MS,
            onClientsChanged = { clients ->
                app.updateHostState { it.copy(clients = clients) }
                updateNotification(clients.size)
            }
        )
        server.start()
        roomServer = server

        // Host's own speaker output for Local Song Queue stays time-locked with all clients
        hostSpeakerPlayer = SyncedPcmPlayer(
            sampleRate = AudioConstants.SAMPLE_RATE,
            channels = AudioConstants.CHANNELS,
            onMetrics = { _, _, _ -> }
        ).apply { start() }

        ensureLocalQueueInitialized()
        callGuard.start(requestAudioFocus = false)

        app.updateHostState {
            HostUiState(
                isHosting = true,
                hostName = app.deviceName,
                roomCode = roomCode,
                sessionToken = sessionToken,
                hostIp = ip,
                udpPort = SyncProtocol.DEFAULT_UDP_PORT,
                tcpPort = SyncProtocol.DEFAULT_TCP_PORT,
                transportMode = NetworkTransportMode.LOCAL_WIFI,
                captureMode = CaptureMode.LOCAL_SONG_QUEUE,
                queue = trackQueue.toList(),
                targetLeadMs = targetLeadMs,
                statusMessage = "Room ${SyncProtocol.formatRoomCode(roomCode)} live • Share QR to join"
            )
        }
    }

    private fun ensureLocalQueueInitialized() {
        if (localQueuePlayer != null) return
        localQueuePlayer = LocalQueuePlayer(
            context = this,
            onEncodedChunk = { stereoPcm, encodedAdpcm, frameSamples, rms ->
                if (app.hostState.value.captureMode != CaptureMode.LOCAL_SONG_QUEUE) return@LocalQueuePlayer
                if (callGuard.isInterrupted) return@LocalQueuePlayer

                val targetPlayAtHostUs = RoomHostServer.monotonicUs() + (targetLeadMs * 1_000L)
                hostSpeakerPlayer?.enqueue(targetPlayAtHostUs, 0.0, stereoPcm)
                roomServer?.hostAmplitude = rms
                // Emit to dedicated throttled flow (avoids recomposing whole HostRoomScreen 50x/sec!)
                app.setHostAmplitude(rms)

                // Skip UDP broadcast scheduling entirely when no clients are connected
                val server = roomServer
                if (server != null && server.clientCount > 0) {
                    safeSend {
                        server.broadcastAudioChunk(
                            encodedPayload = encodedAdpcm,
                            targetPlayAtHostUs = targetPlayAtHostUs,
                            chunkFrameSamples = frameSamples
                        )
                    }
                }
            },
            onPlaybackChanged = { isPlaying, trackIndex, posMs, durMs ->
                val title = trackQueue.getOrNull(trackIndex)?.title ?: ""
                roomServer?.trackTitle = title
                app.updateHostState {
                    it.copy(
                        isQueuePlaying = isPlaying,
                        currentTrackIndex = trackIndex,
                        currentPositionMs = posMs,
                        currentDurationMs = durMs
                    )
                }
                // Dispatch network send OFF the main thread (fixes NetworkOnMainThreadException / UI lag!)
                safeSend {
                    roomServer?.broadcastHostState()
                }
            }
        )
    }

    private fun startLiveMediaCapture(resultCode: Int, resultData: Intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            app.updateHostState {
                it.copy(errorMessage = "Live Device Audio capture requires Android 10+. Use Local Song Queue.")
            }
            return
        }

        // Pause local song queue when switching to live device audio
        localQueuePlayer?.pause()
        hostSpeakerPlayer?.clearBuffer()

        // Android 14+: MUST promote foreground service type BEFORE calling getMediaProjection
        isMediaProjectionActive = true
        promoteForeground(includeMediaProjection = true)

        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            projectionManager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            isMediaProjectionActive = false
            promoteForeground(includeMediaProjection = false)
            app.updateHostState {
                it.copy(errorMessage = "Could not start live capture: ${e.message}")
            }
            return
        }

        if (projection == null) {
            isMediaProjectionActive = false
            promoteForeground(includeMediaProjection = false)
            app.updateHostState { it.copy(errorMessage = "Screen/audio capture consent was denied.") }
            return
        }

        captureEngine?.stop()
        val engine = MediaAudioCaptureEngine(
            context = this,
            onEncodedChunk = { encodedPayload, frameSamples, rms ->
                val targetPlayAtHostUs = RoomHostServer.monotonicUs() + (targetLeadMs * 1_000L)
                roomServer?.hostAmplitude = rms
                app.setHostAmplitude(rms)
                val server = roomServer
                if (server != null && server.clientCount > 0) {
                    safeSend {
                        server.broadcastAudioChunk(
                            encodedPayload = encodedPayload,
                            targetPlayAtHostUs = targetPlayAtHostUs,
                            chunkFrameSamples = frameSamples
                        )
                    }
                }
            },
            onStatusChanged = { status ->
                when (status) {
                    is CaptureStatus.Capturing -> {
                        roomServer?.captureMode = CaptureMode.LIVE_DEVICE_AUDIO
                        roomServer?.isDrmBlocked = false
                        roomServer?.trackTitle = "Live Device Audio"
                        roomServer?.broadcastHostState()
                        app.updateHostState {
                            it.copy(
                                captureMode = CaptureMode.LIVE_DEVICE_AUDIO,
                                isLiveCaptureActive = true,
                                isDrmOrSilenceDetected = false,
                                errorMessage = null,
                                statusMessage = "Broadcasting Live Device Audio"
                            )
                        }
                    }
                    is CaptureStatus.PausedForCall -> {
                        roomServer?.isPausedByCall = true
                        roomServer?.broadcastHostState()
                        app.updateHostState {
                            it.copy(
                                isHostInCall = true,
                                statusMessage = "Call active • Stream capture paused"
                            )
                        }
                    }
                    is CaptureStatus.DrmOrSilence -> {
                        roomServer?.isDrmBlocked = true
                        roomServer?.broadcastHostState()
                        app.updateHostState {
                            it.copy(
                                isDrmOrSilenceDetected = true,
                                statusMessage = status.message
                            )
                        }
                    }
                    is CaptureStatus.Error -> {
                        app.updateHostState {
                            it.copy(
                                isLiveCaptureActive = false,
                                errorMessage = status.message
                            )
                        }
                    }
                    is CaptureStatus.Idle -> {
                        app.updateHostState { it.copy(isLiveCaptureActive = false) }
                    }
                }
            }
        )
        captureEngine = engine
        engine.setPausedForCall(callGuard.isInterrupted)
        engine.start(projection)
    }

    private fun safeSend(block: () -> Unit) {
        if (sendExecutor.isShutdown) return
        try {
            sendExecutor.execute(block)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    private fun handleHostCallStateChanged(isInterrupted: Boolean, reason: String) {
        roomServer?.isPausedByCall = isInterrupted
        hostSpeakerPlayer?.isHostPaused = isInterrupted
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            captureEngine?.setPausedForCall(isInterrupted)
        }
        if (isInterrupted) {
            localQueuePlayer?.pauseForCall()
            app.updateHostState {
                it.copy(
                    isHostInCall = true,
                    callStatusLabel = reason.ifBlank { "Phone call active" },
                    statusMessage = "Phone call detected — outgoing audio paused"
                )
            }
        } else {
            localQueuePlayer?.resumeAfterCallIfNeeded()
            app.updateHostState {
                it.copy(
                    isHostInCall = false,
                    callStatusLabel = "",
                    statusMessage = if (it.captureMode == CaptureMode.LIVE_DEVICE_AUDIO) {
                        "Broadcasting Live Device Audio"
                    } else {
                        "Local Song Queue active"
                    }
                )
            }
        }
        safeSend { roomServer?.broadcastHostState() }
    }

    private fun stopEverything() {
        // Close LocalOnlyHotspotReservation FIRST so Android releases SoftAP immediately!
        hotspotManager.stopLocalOnlyHotspot()
        callGuard.stop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            captureEngine?.stop()
        }
        captureEngine = null
        isMediaProjectionActive = false
        localQueuePlayer?.release()
        localQueuePlayer = null
        hostSpeakerPlayer?.stop()
        hostSpeakerPlayer = null
        roomServer?.stop()
        roomServer = null
        hotspotManager.releaseMulticastLock()
        releaseWakeLock()
        app.setHostAmplitude(0f)
        app.updateHostState {
            HostUiState(hostName = app.deviceName)
        }
    }

    private fun promoteForeground(includeMediaProjection: Boolean) {
        val notification = buildNotification(app.hostState.value.clients.size)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (includeMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            }
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun updateNotification(clientCount: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(clientCount))
    }

    private fun buildNotification(clientCount: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SyncPulseHostService::class.java).apply { action = ACTION_STOP_HOST },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val codeLabel = if (roomCode.isNotBlank()) SyncProtocol.formatRoomCode(roomCode) else "Starting"
        val deviceText = if (clientCount == 1) "1 device synced" else "$clientCount devices synced"
        return NotificationCompat.Builder(this, SyncPulseApp.CHANNEL_HOST_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("SyncPulse Host • $codeLabel")
            .setContentText(deviceText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "End Room", stopIntent)
            .build()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SyncPulse::HostWakeLock").apply {
            setReferenceCounted(false)
            acquire(2 * 60 * 60 * 1000L) // Up to 2h; always released on stop/task removal
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    companion object {
        private const val NOTIFICATION_ID = 2001
        const val ACTION_START_HOST = "com.syncpulse.app.action.START_HOST"
        const val ACTION_START_LIVE_CAPTURE = "com.syncpulse.app.action.START_LIVE_CAPTURE"
        const val ACTION_STOP_HOST = "com.syncpulse.app.action.STOP_HOST"
        const val EXTRA_PROJECTION_RESULT_CODE = "projection_result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"

        fun startHost(context: Context) {
            val intent = Intent(context, SyncPulseHostService::class.java).apply {
                action = ACTION_START_HOST
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startLiveCapture(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, SyncPulseHostService::class.java).apply {
                action = ACTION_START_LIVE_CAPTURE
                putExtra(EXTRA_PROJECTION_RESULT_CODE, resultCode)
                putExtra(EXTRA_PROJECTION_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopHost(context: Context) {
            val intent = Intent(context, SyncPulseHostService::class.java).apply {
                action = ACTION_STOP_HOST
            }
            context.startService(intent)
        }
    }
}
