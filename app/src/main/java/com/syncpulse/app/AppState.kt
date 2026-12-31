package com.syncpulse.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

enum class CaptureMode(val wireValue: Byte, val label: String) {
    LIVE_DEVICE_AUDIO(0, "Live Device Audio"),
    LOCAL_SONG_QUEUE(1, "Local Song Queue");

    companion object {
        fun fromWire(value: Byte): CaptureMode =
            entries.firstOrNull { it.wireValue == value } ?: LIVE_DEVICE_AUDIO
    }
}

enum class NetworkTransportMode(val label: String) {
    LOCAL_HOTSPOT("Local Hotspot"),
    LOCAL_WIFI("Local Wi-Fi")
}

enum class ClientSyncStatus(val label: String) {
    SYNCING("Syncing"),
    SYNCED("Synced"),
    TIGHTLY_LOCKED("Locked"),
    CALL_MUTED("Call Muted")
}

data class ConnectedClientInfo(
    val deviceId: String,
    val name: String,
    val ipAddress: String,
    val latencyMs: Int,
    val clockOffsetMs: Int,
    val driftMs: Int,
    val status: ClientSyncStatus,
    val lastSeenEpochMs: Long
)

data class RoomInvite(
    val hostIp: String,
    val udpPort: Int,
    val tcpPort: Int,
    val token: String,
    val roomCode: String,
    val ssid: String? = null,
    val passphrase: String? = null,
    val hostName: String = "SyncPulse Host"
)

data class QueuedTrack(
    val id: String,
    val uriString: String,
    val title: String,
    val durationMs: Long = 0L
)

data class HostUiState(
    val isHosting: Boolean = false,
    val hostName: String = "Host Phone",
    val roomCode: String = "",
    val sessionToken: String = "",
    val hostIp: String = "",
    val udpPort: Int = 47820,
    val tcpPort: Int = 47821,
    val transportMode: NetworkTransportMode = NetworkTransportMode.LOCAL_WIFI,
    val hotspotActive: Boolean = false,
    val isStartingHotspot: Boolean = false,
    val isWifiEnabled: Boolean = true,
    val needsWifiPanel: Boolean = false,
    val hotspotSsid: String? = null,
    val hotspotPassphrase: String? = null,
    val hotspotError: String? = null,
    val captureMode: CaptureMode = CaptureMode.LOCAL_SONG_QUEUE,
    val isLiveCaptureActive: Boolean = false,
    val isDrmOrSilenceDetected: Boolean = false,
    val isHostInCall: Boolean = false,
    val callStatusLabel: String = "",
    val amplitude: Float = 0f,
    val clients: List<ConnectedClientInfo> = emptyList(),
    val queue: List<QueuedTrack> = emptyList(),
    val currentTrackIndex: Int = 0,
    val isQueuePlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val currentDurationMs: Long = 0L,
    val targetLeadMs: Int = 180,
    val statusMessage: String = "Ready to host offline",
    val errorMessage: String? = null
) {
    val invite: RoomInvite
        get() = RoomInvite(
            hostIp = hostIp,
            udpPort = udpPort,
            tcpPort = tcpPort,
            token = sessionToken,
            roomCode = roomCode,
            ssid = hotspotSsid,
            passphrase = hotspotPassphrase,
            hostName = hostName
        )
}

enum class ClientConnectionState {
    DISCONNECTED,
    DISCOVERING,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class ClientUiState(
    val connectionState: ClientConnectionState = ClientConnectionState.DISCONNECTED,
    val hostName: String = "",
    val roomCode: String = "",
    val hostIp: String = "",
    val udpPort: Int = 47820,
    val tcpPort: Int = 47821,
    val sessionToken: String = "",
    val syncStatus: ClientSyncStatus = ClientSyncStatus.SYNCING,
    val oneWayDelayMs: Int = 0,
    val rttMs: Int = 0,
    val clockOffsetMs: Double = 0.0,
    val driftMs: Int = 0,
    val packetLossPct: Float = 0f,
    val manualOffsetMs: Int = 0,
    val volume: Float = 0.9f,
    val isUserMuted: Boolean = false,
    val isCallMuted: Boolean = false,
    val isHostInCall: Boolean = false,
    val isHostDrmBlocked: Boolean = false,
    val hostCaptureMode: CaptureMode = CaptureMode.LOCAL_SONG_QUEUE,
    val trackTitle: String = "",
    val amplitude: Float = 0f,
    val statusMessage: String = "Not connected",
    val errorMessage: String? = null,
    val lastInvite: RoomInvite? = null,
    val joinStep: Int = 0, // 0=idle, 1=checking Wi-Fi, 2=joining hotspot, 3=syncing room
    val needsWifiPanel: Boolean = false
)

data class PermissionStatusSnapshot(
    val recordAudio: Boolean = false,
    val camera: Boolean = false,
    val readPhoneState: Boolean = false,
    val notifications: Boolean = true,
    val nearbyWifi: Boolean = true
)

object PermissionHelper {
    fun requiredRuntimePermissions(): Array<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.READ_PHONE_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }.toTypedArray()

    fun hotspotPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun snapshot(context: Context): PermissionStatusSnapshot {
        val notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        val nearbyWifiGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return PermissionStatusSnapshot(
            recordAudio = hasPermission(context, Manifest.permission.RECORD_AUDIO),
            camera = hasPermission(context, Manifest.permission.CAMERA),
            readPhoneState = hasPermission(context, Manifest.permission.READ_PHONE_STATE),
            notifications = notificationsGranted,
            nearbyWifi = nearbyWifiGranted
        )
    }
}
