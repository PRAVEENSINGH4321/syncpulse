package com.syncpulse.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

class SyncPulseApp : Application() {

    private val _hostState = MutableStateFlow(HostUiState())
    val hostState: StateFlow<HostUiState> = _hostState.asStateFlow()

    private val _clientState = MutableStateFlow(ClientUiState())
    val clientState: StateFlow<ClientUiState> = _clientState.asStateFlow()

    lateinit var deviceId: String
        private set

    private val prefs by lazy {
        getSharedPreferences("syncpulse_prefs", Context.MODE_PRIVATE)
    }

    var deviceName: String
        get() = prefs.getString("device_name", defaultDeviceName()) ?: defaultDeviceName()
        set(value) {
            val cleaned = value.trim().take(28).ifBlank { defaultDeviceName() }
            prefs.edit().putString("device_name", cleaned).apply()
            _hostState.update { it.copy(hostName = cleaned) }
        }

    override fun onCreate() {
        super.onCreate()
        instance = this
        deviceId = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }
        _hostState.update { it.copy(hostName = deviceName) }
        createNotificationChannels()
    }

    fun updateHostState(transform: (HostUiState) -> HostUiState) {
        _hostState.update(transform)
    }

    fun updateClientState(transform: (ClientUiState) -> ClientUiState) {
        _clientState.update(transform)
    }

    private fun defaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return model.ifBlank { "SyncPulse Phone" }.take(24)
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val hostChannel = NotificationChannel(
                CHANNEL_HOST_ID,
                getString(R.string.notif_channel_host_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_host_desc)
                setShowBadge(false)
            }
            val clientChannel = NotificationChannel(
                CHANNEL_CLIENT_ID,
                getString(R.string.notif_channel_client_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_client_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(hostChannel)
            manager.createNotificationChannel(clientChannel)
        }
    }

    companion object {
        const val CHANNEL_HOST_ID = "syncpulse_host_channel"
        const val CHANNEL_CLIENT_ID = "syncpulse_client_channel"

        @Volatile
        lateinit var instance: SyncPulseApp
            private set
    }
}
