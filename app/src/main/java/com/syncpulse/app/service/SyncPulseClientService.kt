package com.syncpulse.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.syncpulse.app.ClientConnectionState
import com.syncpulse.app.ClientSyncStatus
import com.syncpulse.app.ClientUiState
import com.syncpulse.app.MainActivity
import com.syncpulse.app.R
import com.syncpulse.app.RoomInvite
import com.syncpulse.app.SyncPulseApp
import com.syncpulse.app.audio.player.AudioConstants
import com.syncpulse.app.audio.player.SyncedPcmPlayer
import com.syncpulse.app.callguard.CallGuardMonitor
import com.syncpulse.app.network.sync.HotspotClientConnector
import com.syncpulse.app.network.sync.ImaAdpcmCodec
import com.syncpulse.app.network.sync.LocalHotspotManager
import com.syncpulse.app.network.sync.RoomClientEngine
import com.syncpulse.app.network.sync.SyncProtocol
import java.util.concurrent.Executors

/**
 * Foreground service keeping client UDP clock sync, jitter-buffered playback,
 * and Call Guard auto-mute alive outdoors even when the phone screen is off.
 */
class SyncPulseClientService : Service() {

    inner class LocalBinder : Binder() {
        val service: SyncPulseClientService
            get() = this@SyncPulseClientService
    }

    private val binder = LocalBinder()
    private val app: SyncPulseApp
        get() = application as SyncPulseApp

    private val discoveryExecutor = Executors.newSingleThreadExecutor()

    private lateinit var hotspotManager: LocalHotspotManager
    private lateinit var hotspotConnector: HotspotClientConnector
    private lateinit var callGuard: CallGuardMonitor
    private var wakeLock: PowerManager.WakeLock? = null

    private var clientEngine: RoomClientEngine? = null
    private var pcmPlayer: SyncedPcmPlayer? = null

    override fun onCreate() {
        super.onCreate()
        hotspotManager = LocalHotspotManager(this)
        hotspotConnector = HotspotClientConnector(this)
        callGuard = CallGuardMonitor(this) { isInterrupted, reason ->
            handleClientCallStateChanged(isInterrupted, reason)
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_CLIENT -> promoteForeground()
            ACTION_LEAVE_ROOM -> {
                leaveRoom()
                stopSelf()
            }
            else -> promoteForeground()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        leaveRoom()
        discoveryExecutor.shutdownNow()
        super.onDestroy()
    }

    fun joinWithInvite(invite: RoomInvite) {
        promoteForeground()
        acquireWakeLock()
        hotspotManager.acquireMulticastLock()
        teardownEngines(sendLeave = false)

        val cleanCode = SyncProtocol.normalizeCode(invite.roomCode.ifBlank { invite.token })
        val cleanToken = SyncProtocol.normalizeCode(invite.token.ifBlank { cleanCode })
        val normalizedInvite = invite.copy(roomCode = cleanCode, token = cleanToken)

        app.updateClientState {
            it.copy(
                connectionState = ClientConnectionState.CONNECTING,
                hostIp = normalizedInvite.hostIp,
                udpPort = normalizedInvite.udpPort,
                tcpPort = normalizedInvite.tcpPort,
                sessionToken = cleanToken,
                roomCode = cleanCode,
                hostName = normalizedInvite.hostName,
                syncStatus = ClientSyncStatus.SYNCING,
                errorMessage = null,
                lastInvite = normalizedInvite,
                statusMessage = if (!normalizedInvite.ssid.isNullOrBlank()) {
                    "Connecting to hotspot ${normalizedInvite.ssid}..."
                } else {
                    "Connecting to ${normalizedInvite.hostIp}..."
                }
            )
        }

        // Auto-connect to the host's LocalOnlyHotspot first when QR carries SSID/passphrase
        val hotspotSsid = normalizedInvite.ssid?.trim().orEmpty()
        if (hotspotSsid.isNotEmpty()) {
            discoveryExecutor.execute {
                hotspotConnector.connectToHotspot(
                    ssid = hotspotSsid,
                    passphrase = normalizedInvite.passphrase,
                    onConnected = { network, gatewayIp ->
                        val candidates = hotspotConnector.getCandidateHostIps(normalizedInvite.hostIp, network)
                        val resolvedPrimary = gatewayIp?.takeIf { it.isNotBlank() } ?: normalizedInvite.hostIp
                        app.updateClientState {
                            it.copy(
                                statusMessage = "Hotspot connected • Joining room $cleanCode..."
                            )
                        }
                        startUdpJoin(
                            invite = normalizedInvite.copy(hostIp = resolvedPrimary),
                            network = network,
                            alternateIps = candidates
                        )
                    },
                    onFailed = { reason ->
                        app.updateClientState {
                            it.copy(
                                connectionState = ClientConnectionState.ERROR,
                                errorMessage = reason,
                                statusMessage = "Hotspot connection needed",
                                lastInvite = normalizedInvite
                            )
                        }
                    }
                )
            }
        } else {
            discoveryExecutor.execute {
                val (wifiNet, gatewayIp) = hotspotConnector.bindToCurrentWifiNetwork()
                val candidates = hotspotConnector.getCandidateHostIps(normalizedInvite.hostIp, wifiNet)
                if (!gatewayIp.isNullOrBlank() && normalizedInvite.hostIp.isBlank()) {
                    startUdpJoin(normalizedInvite.copy(hostIp = gatewayIp), wifiNet, candidates)
                } else {
                    startUdpJoin(normalizedInvite, wifiNet, candidates)
                }
            }
        }
    }

    private fun startUdpJoin(
        invite: RoomInvite,
        network: android.net.Network?,
        alternateIps: List<String>
    ) {
        val engine = RoomClientEngine(
            deviceId = app.deviceId,
            deviceName = app.deviceName,
            onConnected = { ack, resolvedHost ->
                startPlayer(ack.sampleRate, ack.channels)
                callGuard.start(requestAudioFocus = true)
                app.updateClientState {
                    it.copy(
                        connectionState = ClientConnectionState.CONNECTED,
                        hostName = ack.hostName,
                        hostIp = resolvedHost.hostAddress ?: invite.hostIp,
                        roomCode = ack.roomCode,
                        hostCaptureMode = ack.captureMode,
                        isHostInCall = ack.isHostInCall,
                        errorMessage = null,
                        statusMessage = "Connected • Locking clocks..."
                    )
                }
                updateNotification("Synced with ${ack.hostName}")
            },
            onJoinFailed = { reason ->
                app.updateClientState {
                    it.copy(
                        connectionState = ClientConnectionState.ERROR,
                        errorMessage = reason,
                        statusMessage = "Connection failed"
                    )
                }
            },
            onAudioChunk = { chunk, clockOffsetUs ->
                val hostPaused = (chunk.flags and SyncProtocol.AUDIO_FLAG_HOST_CALL_PAUSED) != 0
                val hostDrm = (chunk.flags and SyncProtocol.AUDIO_FLAG_HOST_DRM_BLOCKED) != 0
                pcmPlayer?.isHostPaused = hostPaused
                val prev = app.clientState.value
                if (prev.isHostInCall != hostPaused || prev.isHostDrmBlocked != hostDrm) {
                    app.updateClientState {
                        it.copy(isHostInCall = hostPaused, isHostDrmBlocked = hostDrm)
                    }
                }
                if (hostPaused) return@RoomClientEngine

                val stereoSamples = when (chunk.codec) {
                    SyncProtocol.CODEC_IMA_ADPCM -> {
                        ImaAdpcmCodec.decodeStereo(chunk.payload, chunk.frameSamples)
                    }
                    else -> {
                        ImaAdpcmCodec.pcm16BytesToShorts(chunk.payload, chunk.payload.size)
                    }
                }
                if (stereoSamples.isNotEmpty()) {
                    pcmPlayer?.enqueue(chunk.targetPlayAtHostUs, clockOffsetUs, stereoSamples)
                }
            },
            onHostState = { hostState ->
                pcmPlayer?.isHostPaused = hostState.isPausedByCall
                app.updateClientState {
                    it.copy(
                        hostCaptureMode = hostState.captureMode,
                        isHostInCall = hostState.isPausedByCall,
                        isHostDrmBlocked = hostState.isDrmBlocked,
                        trackTitle = hostState.trackTitle
                    )
                }
            },
            onSyncMetrics = { oneWayMs, rttMs, offsetMs, lossPct ->
                app.updateClientState {
                    it.copy(
                        oneWayDelayMs = oneWayMs,
                        rttMs = rttMs,
                        clockOffsetMs = offsetMs,
                        packetLossPct = lossPct
                    )
                }
            },
            onDisconnected = { reason ->
                app.updateClientState {
                    it.copy(
                        connectionState = ClientConnectionState.ERROR,
                        errorMessage = reason,
                        statusMessage = "Disconnected"
                    )
                }
            }
        )
        clientEngine = engine
        engine.connect(invite, network = network, alternateIps = alternateIps)
    }

    fun discoverAndJoinByCode(roomCode: String) {
        val normalized = SyncProtocol.normalizeCode(roomCode)
        if (normalized.length != 4) {
            app.updateClientState { it.copy(errorMessage = "Enter the 4-digit room code shown on the host phone.") }
            return
        }
        promoteForeground()
        acquireWakeLock()
        hotspotManager.acquireMulticastLock()

        app.updateClientState {
            it.copy(
                connectionState = ClientConnectionState.DISCOVERING,
                roomCode = normalized,
                errorMessage = null,
                statusMessage = "Searching local Wi-Fi / Hotspot for room $normalized..."
            )
        }

        discoveryExecutor.execute {
            val (wifiNet, gatewayIp) = hotspotConnector.bindToCurrentWifiNetwork()
            val directIps = hotspotConnector.getCandidateHostIps(gatewayIp, wifiNet)

            val probe = RoomClientEngine(
                deviceId = app.deviceId,
                deviceName = app.deviceName,
                onConnected = { _, _ -> },
                onJoinFailed = { },
                onAudioChunk = { _, _ -> },
                onHostState = { },
                onSyncMetrics = { _, _, _, _ -> },
                onDisconnected = { }
            )
            val found = probe.discoverByRoomCode(
                roomCode = normalized,
                broadcastAddresses = hotspotManager.getBroadcastAddresses(),
                directHostIps = directIps,
                network = wifiNet,
                timeoutMs = 3500
            )
            if (found != null) {
                startUdpJoin(found, wifiNet, directIps)
            } else {
                app.updateClientState {
                    it.copy(
                        connectionState = ClientConnectionState.ERROR,
                        errorMessage = "Room $normalized not found. First connect to the host's hotspot/Wi-Fi (or scan the QR code to connect automatically).",
                        statusMessage = "Room not found"
                    )
                }
            }
        }
    }

    fun setManualOffsetMs(offsetMs: Int) {
        val clamped = offsetMs.coerceIn(-200, 200)
        pcmPlayer?.manualOffsetMs = clamped
        app.updateClientState { it.copy(manualOffsetMs = clamped) }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        pcmPlayer?.volume = clamped
        app.updateClientState { it.copy(volume = clamped, isUserMuted = clamped == 0f) }
        pcmPlayer?.isUserMuted = clamped == 0f
    }

    fun toggleUserMute() {
        val nextMuted = !app.clientState.value.isUserMuted
        pcmPlayer?.isUserMuted = nextMuted
        app.updateClientState { it.copy(isUserMuted = nextMuted) }
    }

    fun leaveRoom() {
        teardownEngines(sendLeave = true)
        hotspotConnector.disconnect()
        hotspotManager.releaseMulticastLock()
        releaseWakeLock()
        app.updateClientState {
            ClientUiState(
                manualOffsetMs = it.manualOffsetMs,
                volume = it.volume
            )
        }
    }

    private fun startPlayer(sampleRate: Int, channels: Int) {
        pcmPlayer?.stop()
        val state = app.clientState.value
        val player = SyncedPcmPlayer(
            sampleRate = sampleRate.takeIf { it > 0 } ?: AudioConstants.SAMPLE_RATE,
            channels = channels.takeIf { it in 1..2 } ?: AudioConstants.CHANNELS,
            onMetrics = { driftMs, syncStatus, amp ->
                val effectiveStatus = if (callGuard.isInterrupted) ClientSyncStatus.CALL_MUTED else syncStatus
                clientEngine?.currentDriftMs = driftMs
                clientEngine?.currentStatus = effectiveStatus
                app.updateClientState {
                    it.copy(
                        driftMs = driftMs,
                        syncStatus = effectiveStatus,
                        amplitude = amp,
                        statusMessage = when {
                            it.isCallMuted -> "Call Muted — auto-resumes after call"
                            it.isHostInCall -> "Host on a call — paused"
                            effectiveStatus == ClientSyncStatus.TIGHTLY_LOCKED -> "Tightly locked"
                            effectiveStatus == ClientSyncStatus.SYNCED -> "Synced"
                            else -> "Syncing clocks..."
                        }
                    )
                }
            }
        )
        player.manualOffsetMs = state.manualOffsetMs
        player.volume = state.volume
        player.isUserMuted = state.isUserMuted
        player.isCallMuted = callGuard.isInterrupted
        player.start()
        pcmPlayer = player
    }

    private fun handleClientCallStateChanged(isInterrupted: Boolean, reason: String) {
        pcmPlayer?.isCallMuted = isInterrupted
        clientEngine?.isCallMuted = isInterrupted
        if (isInterrupted) {
            clientEngine?.currentStatus = ClientSyncStatus.CALL_MUTED
        }
        // Send immediately over both UDP and TCP so host dot instantly turns amber
        clientEngine?.sendStatusNow(forceTcpBackup = true)

        app.updateClientState {
            it.copy(
                isCallMuted = isInterrupted,
                syncStatus = if (isInterrupted) ClientSyncStatus.CALL_MUTED else it.syncStatus,
                statusMessage = if (isInterrupted) {
                    "${reason.ifBlank { "Call active" }} — muted locally"
                } else {
                    "Call ended — resuming sync"
                }
            )
        }
        updateNotification(
            if (isInterrupted) "Call Muted • Auto-resumes when call ends" else "Synced playback active"
        )
    }

    private fun teardownEngines(sendLeave: Boolean) {
        callGuard.stop()
        clientEngine?.disconnect(sendLeave = sendLeave)
        clientEngine = null
        pcmPlayer?.stop()
        pcmPlayer = null
    }

    private fun promoteForeground() {
        val notification = buildNotification(
            if (app.clientState.value.connectionState == ClientConnectionState.CONNECTED) {
                "Synced with ${app.clientState.value.hostName}"
            } else {
                "Connecting to room..."
            }
        )
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val leaveIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SyncPulseClientService::class.java).apply { action = ACTION_LEAVE_ROOM },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, SyncPulseApp.CHANNEL_CLIENT_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("SyncPulse Player")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "Leave Room", leaveIntent)
            .build()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SyncPulse::ClientWakeLock").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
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
        private const val NOTIFICATION_ID = 2002
        const val ACTION_START_CLIENT = "com.syncpulse.app.action.START_CLIENT"
        const val ACTION_LEAVE_ROOM = "com.syncpulse.app.action.LEAVE_ROOM"

        fun startService(context: Context) {
            val intent = Intent(context, SyncPulseClientService::class.java).apply {
                action = ACTION_START_CLIENT
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun leaveAndStop(context: Context) {
            val intent = Intent(context, SyncPulseClientService::class.java).apply {
                action = ACTION_LEAVE_ROOM
            }
            context.startService(intent)
        }
    }
}
