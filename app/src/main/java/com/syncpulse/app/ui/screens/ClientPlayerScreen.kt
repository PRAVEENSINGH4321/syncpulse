package com.syncpulse.app.ui.screens

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PhoneDisabled
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.syncpulse.app.CaptureMode
import com.syncpulse.app.ClientConnectionState
import com.syncpulse.app.ClientSyncStatus
import com.syncpulse.app.ClientUiState
import com.syncpulse.app.network.sync.SyncProtocol
import com.syncpulse.app.ui.theme.CallMutedAmber
import com.syncpulse.app.ui.theme.DangerRose
import com.syncpulse.app.ui.theme.DiscoBackdrop
import com.syncpulse.app.ui.theme.DiscoMagenta
import com.syncpulse.app.ui.theme.ElectricPurple
import com.syncpulse.app.ui.theme.ElevatedPlum
import com.syncpulse.app.ui.theme.GlassCard
import com.syncpulse.app.ui.theme.LaserCyan
import com.syncpulse.app.ui.theme.LiveBeatReactiveOrb
import com.syncpulse.app.ui.theme.StatusPill
import com.syncpulse.app.ui.theme.TextPrimary
import com.syncpulse.app.ui.theme.TextSecondary
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

@Composable
fun ClientPlayerScreen(
    state: ClientUiState,
    amplitudeFlow: StateFlow<Float>,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onManualOffsetChange: (Int) -> Unit,
    onReconnect: () -> Unit,
    onLeaveRoom: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isBluetoothOutput by remember { mutableStateOf(hasBluetoothAudioOutput(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isBluetoothOutput = hasBluetoothAudioOutput(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isDisconnected = state.connectionState == ClientConnectionState.ERROR ||
        state.connectionState == ClientConnectionState.DISCONNECTED

    val badgeAccent = when {
        isDisconnected -> DangerRose
        state.isCallMuted || state.isHostInCall -> CallMutedAmber
        state.syncStatus == ClientSyncStatus.TIGHTLY_LOCKED -> LaserCyan
        state.syncStatus == ClientSyncStatus.SYNCED -> ElectricPurple
        else -> TextSecondary
    }

    val badgeLabel = when {
        isDisconnected -> "Disconnected"
        state.isCallMuted -> "Call Muted"
        state.isHostInCall -> "Host on Call"
        state.syncStatus == ClientSyncStatus.TIGHTLY_LOCKED -> "Locked • ${state.oneWayDelayMs} ms"
        state.syncStatus == ClientSyncStatus.SYNCED -> "Synced • ${state.oneWayDelayMs} ms"
        else -> "Syncing..."
    }

    val formattedCode = if (state.roomCode.isBlank()) "----" else SyncProtocol.formatRoomCode(state.roomCode)

    DiscoBackdrop(accentIntensity = 1.0f) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top bar with room code & live sync badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = state.hostName.ifBlank { "SyncPulse Room" },
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Room $formattedCode",
                        style = MaterialTheme.typography.labelMedium,
                        color = TextSecondary
                    )
                }
                StatusPill(
                    text = badgeLabel,
                    accentColor = badgeAccent,
                    leadingDot = true
                )
            }

            // Connection lost / reconnect banner
            if (isDisconnected) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = DangerRose.copy(alpha = 0.65f),
                    backgroundColor = DangerRose.copy(alpha = 0.14f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = DangerRose)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = state.errorMessage ?: "Lost connection to host room.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary
                            )
                        }
                        Button(
                            onClick = onReconnect,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = ElectricPurple),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Reconnect to Room", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Call Muted or Host Call Notice
            if (state.isCallMuted) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CallMutedAmber.copy(alpha = 0.65f),
                    backgroundColor = CallMutedAmber.copy(alpha = 0.14f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PhoneDisabled, contentDescription = null, tint = CallMutedAmber)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Call Muted — Local Output Only",
                                style = MaterialTheme.typography.titleMedium,
                                color = CallMutedAmber
                            )
                            Text(
                                text = "Host displays your dot in amber. Playback will automatically resume in sync when your call ends.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary
                            )
                        }
                    }
                }
            } else if (state.isHostInCall) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CallMutedAmber.copy(alpha = 0.55f),
                    backgroundColor = CallMutedAmber.copy(alpha = 0.12f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.PhoneDisabled, contentDescription = null, tint = CallMutedAmber)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Host is on a phone call — stream paused safely until they hang up.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary
                        )
                    }
                }
            } else if (state.isHostDrmBlocked) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CallMutedAmber.copy(alpha = 0.5f),
                    backgroundColor = CallMutedAmber.copy(alpha = 0.1f),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = CallMutedAmber)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Host's current app restricts live audio capture.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary
                        )
                    }
                }
            }

            // Central Visualizer Orb (collects amplitude locally — zero full-screen recomposition lag)
            LiveBeatReactiveOrb(
                amplitudeFlow = amplitudeFlow,
                primaryColor = if (state.syncStatus == ClientSyncStatus.TIGHTLY_LOCKED) LaserCyan else ElectricPurple,
                secondaryColor = DiscoMagenta,
                showOrbitRing = false,
                isMutedOrPaused = state.isCallMuted || state.isHostInCall || state.isUserMuted,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(250.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (state.isCallMuted) {
                        Icon(
                            imageVector = Icons.Rounded.PhoneDisabled,
                            contentDescription = "Call muted",
                            tint = CallMutedAmber,
                            modifier = Modifier.size(34.dp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "CALL MUTED",
                            style = MaterialTheme.typography.labelLarge,
                            color = CallMutedAmber
                        )
                    } else {
                        Text(
                            text = "${state.oneWayDelayMs}",
                            style = MaterialTheme.typography.displayLarge.copy(
                                color = if (state.syncStatus == ClientSyncStatus.TIGHTLY_LOCKED) LaserCyan else TextPrimary
                            )
                        )
                        Text(
                            text = "MS LATENCY",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = TextSecondary,
                                fontWeight = FontWeight.Bold
                            )
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (state.driftMs >= 0) "+${state.driftMs} ms drift" else "${state.driftMs} ms drift",
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeAccent
                        )
                    }
                }
            }

            // Now Playing & Sync Telemetry Strip
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (state.hostCaptureMode == CaptureMode.LIVE_DEVICE_AUDIO) {
                            Icons.Rounded.GraphicEq
                        } else {
                            Icons.Rounded.LibraryMusic
                        },
                        contentDescription = null,
                        tint = LaserCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = state.trackTitle.ifBlank { state.hostCaptureMode.label },
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TelemetryCell("RTT", "${state.rttMs} ms")
                    TelemetryCell("OFFSET", "${state.clockOffsetMs.roundToInt()} ms")
                    TelemetryCell("LOSS", "${"%.1f".format(state.packetLossPct)}%")
                }
            }

            // Audio Controls: Volume + Manual Latency Offset Slider (-200..+200 ms)
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                // Volume row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onToggleMute) {
                            Icon(
                                imageVector = if (state.isUserMuted || state.volume == 0f) {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                },
                                contentDescription = "Toggle mute",
                                tint = if (state.isUserMuted) CallMutedAmber else TextPrimary
                            )
                        }
                        Text(
                            text = "Volume",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                    }
                    Text(
                        text = if (state.isUserMuted) "Muted" else "${(state.volume * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                        color = LaserCyan
                    )
                }
                Slider(
                    value = if (state.isUserMuted) 0f else state.volume,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(
                        thumbColor = LaserCyan,
                        activeTrackColor = ElectricPurple,
                        inactiveTrackColor = ElevatedPlum
                    )
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Manual Per-Device Latency Offset (-200 ms to +200 ms)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.BluetoothAudio,
                            contentDescription = null,
                            tint = DiscoMagenta,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Latency Offset",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                    }
                    Text(
                        text = if (state.manualOffsetMs > 0) "+${state.manualOffsetMs} ms" else "${state.manualOffsetMs} ms",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            color = DiscoMagenta
                        )
                    )
                }
                Text(
                    text = "Slide negative to play earlier when using a Bluetooth speaker (saved automatically).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                if (isBluetoothOutput && state.manualOffsetMs == 0) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(DiscoMagenta.copy(alpha = 0.14f))
                            .border(1.dp, DiscoMagenta.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Bluetooth audio detected",
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary
                        )
                        TextButton(onClick = { onManualOffsetChange(-110) }) {
                            Text("Try -110 ms", color = LaserCyan, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Slider(
                    value = state.manualOffsetMs.toFloat(),
                    onValueChange = { onManualOffsetChange(it.roundToInt()) },
                    valueRange = -200f..200f,
                    colors = SliderDefaults.colors(
                        thumbColor = DiscoMagenta,
                        activeTrackColor = DiscoMagenta,
                        inactiveTrackColor = ElevatedPlum
                    )
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NudgeButton("-5 ms") { onManualOffsetChange(state.manualOffsetMs - 5) }
                    TextButton(onClick = { onManualOffsetChange(0) }) {
                        Text("Reset 0 ms", color = LaserCyan, fontWeight = FontWeight.SemiBold)
                    }
                    NudgeButton("+5 ms") { onManualOffsetChange(state.manualOffsetMs + 5) }
                }
            }

            // Call Guard indicator
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = LaserCyan,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Call Guard Active • Auto-mutes only this phone on calls",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }

            // Leave Room button
            OutlinedButton(
                onClick = onLeaveRoom,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .padding(bottom = 12.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, DangerRose.copy(alpha = 0.6f))
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ExitToApp,
                    contentDescription = null,
                    tint = DangerRose,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Leave Room", color = DangerRose, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TelemetryCell(label: String, value: String) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(ElevatedPlum.copy(alpha = 0.72f))
            .border(1.dp, ElectricPurple.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = TextPrimary
        )
    }
}

@Composable
private fun NudgeButton(label: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        border = BorderStroke(1.dp, ElectricPurple.copy(alpha = 0.4f))
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = TextPrimary)
    }
}

private fun hasBluetoothAudioOutput(context: Context): Boolean {
    return try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (
                    device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                        device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                    ))
        }
    } catch (_: Exception) {
        false
    }
}
