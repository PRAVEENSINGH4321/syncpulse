package com.syncpulse.app

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.syncpulse.app.service.SyncPulseClientService
import com.syncpulse.app.service.SyncPulseHostService
import com.syncpulse.app.ui.screens.ClientPlayerScreen
import com.syncpulse.app.ui.screens.HomeScreen
import com.syncpulse.app.ui.screens.HostRoomScreen
import com.syncpulse.app.ui.screens.JoinRoomScreen
import com.syncpulse.app.ui.theme.SyncPulseTheme
import java.util.UUID

class MainActivity : ComponentActivity() {

    private var hostService by mutableStateOf<SyncPulseHostService?>(null)
    private var clientService by mutableStateOf<SyncPulseClientService?>(null)
    private var pendingInvite: RoomInvite? = null
    private var pendingRoomCodeDiscovery: String? = null

    private val hostConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            hostService = (service as? SyncPulseHostService.LocalBinder)?.service
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            hostService = null
        }
    }

    private val clientConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = (service as? SyncPulseClientService.LocalBinder)?.service
            clientService = bound
            pendingInvite?.let { invite ->
                pendingInvite = null
                bound?.joinWithInvite(invite)
            }
            pendingRoomCodeDiscovery?.let { code ->
                pendingRoomCodeDiscovery = null
                bound?.discoverAndJoinByCode(code)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            clientService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as SyncPulseApp

        setContent {
            SyncPulseTheme {
                val navController = rememberNavController()
                val hostState by app.hostState.collectAsState()
                val clientState by app.clientState.collectAsState()

                var deviceName by remember { mutableStateOf(app.deviceName) }
                var permissions by remember { mutableStateOf(PermissionHelper.snapshot(this@MainActivity)) }
                var pendingHotspotStart by remember { mutableStateOf(false) }

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    permissions = PermissionHelper.snapshot(this@MainActivity)
                    if (pendingHotspotStart) {
                        pendingHotspotStart = false
                        hostService?.startOrRestartHotspot()
                    }
                }

                val mediaProjectionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) { result ->
                    val data = result.data
                    if (result.resultCode == Activity.RESULT_OK && data != null) {
                        SyncPulseHostService.startLiveCapture(
                            context = this@MainActivity,
                            resultCode = result.resultCode,
                            data = data
                        )
                    }
                }

                val audioPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenMultipleDocuments()
                ) { uris ->
                    if (uris.isNotEmpty()) {
                        val tracks = uris.map { uri ->
                            tryPersistReadPermission(uri)
                            QueuedTrack(
                                id = UUID.randomUUID().toString(),
                                uriString = uri.toString(),
                                title = queryDisplayName(uri)
                            )
                        }
                        hostService?.addTracksToQueue(tracks)
                    }
                }

                // Automatically navigate to Client Player when connected
                LaunchedEffect(clientState.connectionState) {
                    if (clientState.connectionState == ClientConnectionState.CONNECTED) {
                        val currentRoute = navController.currentDestination?.route
                        if (currentRoute != ROUTE_CLIENT) {
                            navController.navigate(ROUTE_CLIENT) {
                                popUpTo(ROUTE_HOME)
                            }
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = when {
                        hostState.isHosting -> ROUTE_HOST
                        clientState.connectionState == ClientConnectionState.CONNECTED -> ROUTE_CLIENT
                        else -> ROUTE_HOME
                    }
                ) {
                    composable(ROUTE_HOME) {
                        LaunchedEffect(Unit) {
                            permissions = PermissionHelper.snapshot(this@MainActivity)
                        }
                        HomeScreen(
                            deviceName = deviceName,
                            permissions = permissions,
                            activeHostRoomCode = if (hostState.isHosting) hostState.roomCode else null,
                            activeHostClientCount = hostState.clients.size,
                            activeClientRoomCode = if (clientState.connectionState == ClientConnectionState.CONNECTED) {
                                clientState.roomCode
                            } else {
                                null
                            },
                            onReturnToHost = { navController.navigate(ROUTE_HOST) },
                            onEndActiveHost = {
                                SyncPulseHostService.stopHost(this@MainActivity)
                                unbindHostServiceSafe()
                            },
                            onReturnToClient = { navController.navigate(ROUTE_CLIENT) },
                            onLeaveActiveClient = {
                                clientService?.leaveRoom()
                                SyncPulseClientService.leaveAndStop(this@MainActivity)
                                unbindClientServiceSafe()
                            },
                            onRenameDevice = { name ->
                                app.deviceName = name
                                deviceName = app.deviceName
                            },
                            onHostRoom = {
                                SyncPulseHostService.startHost(this@MainActivity)
                                bindHostService()
                                navController.navigate(ROUTE_HOST)
                            },
                            onJoinRoom = {
                                SyncPulseClientService.startService(this@MainActivity)
                                bindClientService()
                                navController.navigate(ROUTE_JOIN)
                            },
                            onRequestPermissions = {
                                permissionLauncher.launch(PermissionHelper.requiredRuntimePermissions())
                            }
                        )
                    }

                    composable(ROUTE_HOST) {
                        LaunchedEffect(Unit) {
                            bindHostService()
                        }
                        HostRoomScreen(
                            state = hostState,
                            amplitudeFlow = app.hostAmplitude,
                            onEndRoom = {
                                SyncPulseHostService.stopHost(this@MainActivity)
                                unbindHostServiceSafe()
                                navController.popBackStack(ROUTE_HOME, inclusive = false)
                            },
                            onStartHotspot = {
                                if (PermissionHelper.hotspotPermissions().all {
                                        PermissionHelper.hasPermission(this@MainActivity, it)
                                    }
                                ) {
                                    hostService?.startOrRestartHotspot()
                                } else {
                                    pendingHotspotStart = true
                                    permissionLauncher.launch(PermissionHelper.hotspotPermissions())
                                }
                            },
                            onUseLocalWifi = {
                                hostService?.stopHotspotAndUseWifi()
                            },
                            onRefreshIp = {
                                hostService?.refreshLocalIp()
                            },
                            onConsumeWifiPanel = {
                                hostService?.consumeWifiPanelRequest()
                            },
                            onRequestLiveCapture = {
                                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                                mediaProjectionLauncher.launch(manager.createScreenCaptureIntent())
                            },
                            onStopLiveCapture = {
                                hostService?.stopLiveMediaCapture()
                            },
                            onSelectLocalQueueMode = {
                                hostService?.switchToLocalSongQueue()
                            },
                            onPickLocalSongs = {
                                audioPickerLauncher.launch(arrayOf("audio/*"))
                            },
                            onToggleQueuePlayPause = {
                                hostService?.toggleQueuePlayPause()
                            },
                            onSkipNext = {
                                hostService?.skipNextTrack()
                            },
                            onSkipPrevious = {
                                hostService?.skipPreviousTrack()
                            },
                            onSelectTrack = { idx ->
                                hostService?.selectTrack(idx)
                            },
                            onRemoveTrack = { idx ->
                                hostService?.removeTrackAt(idx)
                            },
                            onClearQueue = {
                                hostService?.clearQueue()
                            },
                            onSetTargetLeadMs = { ms ->
                                hostService?.setTargetLeadMs(ms)
                            },
                            onSeekQueueTo = { posMs ->
                                hostService?.seekQueueTo(posMs)
                            },
                            onPlayTestChime = {
                                hostService?.playSyncTestChime()
                            }
                        )
                    }

                    composable(ROUTE_JOIN) {
                        LaunchedEffect(Unit) {
                            bindClientService()
                        }
                        JoinRoomScreen(
                            clientState = clientState,
                            onBack = {
                                navController.popBackStack()
                            },
                            onJoinInvite = { invite ->
                                val svc = clientService
                                if (svc != null) {
                                    svc.joinWithInvite(invite)
                                } else {
                                    pendingInvite = invite
                                    SyncPulseClientService.startService(this@MainActivity)
                                    bindClientService()
                                }
                            },
                            onDiscoverByCode = { code ->
                                val svc = clientService
                                if (svc != null) {
                                    svc.discoverAndJoinByCode(code)
                                } else {
                                    pendingRoomCodeDiscovery = code
                                    SyncPulseClientService.startService(this@MainActivity)
                                    bindClientService()
                                }
                            },
                            onCancelJoin = {
                                clientService?.cancelConnection()
                            },
                            onConsumeWifiPanel = {
                                clientService?.consumeWifiPanelRequest()
                            }
                        )
                    }

                    composable(ROUTE_CLIENT) {
                        LaunchedEffect(Unit) {
                            bindClientService()
                        }
                        ClientPlayerScreen(
                            state = clientState,
                            amplitudeFlow = app.clientAmplitude,
                            onVolumeChange = { clientService?.setVolume(it) },
                            onToggleMute = { clientService?.toggleUserMute() },
                            onManualOffsetChange = { clientService?.setManualOffsetMs(it) },
                            onReconnect = { clientService?.reconnectLastRoom() },
                            onLeaveRoom = {
                                clientService?.leaveRoom()
                                SyncPulseClientService.leaveAndStop(this@MainActivity)
                                unbindClientServiceSafe()
                                navController.popBackStack(ROUTE_HOME, inclusive = false)
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        unbindHostServiceSafe()
        unbindClientServiceSafe()
        super.onDestroy()
    }

    private fun bindHostService() {
        if (hostService != null) return
        val intent = Intent(this, SyncPulseHostService::class.java)
        bindService(intent, hostConnection, Context.BIND_AUTO_CREATE)
    }

    private fun unbindHostServiceSafe() {
        try {
            if (hostService != null) {
                unbindService(hostConnection)
            }
        } catch (_: Exception) {
        }
        hostService = null
    }

    private fun bindClientService() {
        if (clientService != null) return
        val intent = Intent(this, SyncPulseClientService::class.java)
        bindService(intent, clientConnection, Context.BIND_AUTO_CREATE)
    }

    private fun unbindClientServiceSafe() {
        try {
            if (clientService != null) {
                unbindService(clientConnection)
            }
        } catch (_: Exception) {
        }
        clientService = null
    }

    private fun tryPersistReadPermission(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.substringBeforeLast('.') else null
                } else {
                    null
                }
            } ?: "Local Track"
        } catch (_: Exception) {
            "Local Track"
        }
    }

    companion object {
        private const val ROUTE_HOME = "home"
        private const val ROUTE_HOST = "host"
        private const val ROUTE_JOIN = "join"
        private const val ROUTE_CLIENT = "client"
    }
}
