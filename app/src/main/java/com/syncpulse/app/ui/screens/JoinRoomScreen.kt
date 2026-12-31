package com.syncpulse.app.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.syncpulse.app.ClientConnectionState
import com.syncpulse.app.ClientUiState
import com.syncpulse.app.PermissionHelper
import com.syncpulse.app.RoomInvite
import com.syncpulse.app.network.sync.QrCodeUtils
import com.syncpulse.app.network.sync.SyncProtocol
import com.syncpulse.app.ui.theme.CallMutedAmber
import com.syncpulse.app.ui.theme.DangerRose
import com.syncpulse.app.ui.theme.DiscoBackdrop
import com.syncpulse.app.ui.theme.DiscoMagenta
import com.syncpulse.app.ui.theme.ElectricPurple
import com.syncpulse.app.ui.theme.ElevatedPlum
import com.syncpulse.app.ui.theme.GlassCard
import com.syncpulse.app.ui.theme.LaserCyan
import com.syncpulse.app.ui.theme.ObsidianBlack
import com.syncpulse.app.ui.theme.TextPrimary
import com.syncpulse.app.ui.theme.TextSecondary
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Composable
fun JoinRoomScreen(
    clientState: ClientUiState,
    onBack: () -> Unit,
    onJoinInvite: (RoomInvite) -> Unit,
    onDiscoverByCode: (String) -> Unit,
    onCancelJoin: () -> Unit,
    onConsumeWifiPanel: () -> Unit
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = QR Scan, 1 = 4-Digit Code / IP

    LaunchedEffect(clientState.needsWifiPanel) {
        if (clientState.needsWifiPanel) {
            onConsumeWifiPanel()
            try {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_WIFI)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                } catch (_: Exception) {
                }
            }
        }
    }
    var hasCameraPermission by remember {
        mutableStateOf(PermissionHelper.hasPermission(context, Manifest.permission.CAMERA))
    }
    var torchEnabled by remember { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }

    var roomCodeInput by remember { mutableStateOf("") }
    var hostIpInput by remember { mutableStateOf("") }
    var udpPortInput by remember { mutableStateOf(SyncProtocol.DEFAULT_UDP_PORT.toString()) }
    var tcpPortInput by remember { mutableStateOf(SyncProtocol.DEFAULT_TCP_PORT.toString()) }
    var scannedError by remember { mutableStateOf<String?>(null) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 0 && !hasCameraPermission) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val isBusy = clientState.connectionState == ClientConnectionState.CONNECTING ||
        clientState.connectionState == ClientConnectionState.DISCOVERING

    DiscoBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        if (isBusy) onCancelJoin()
                        onBack()
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(ElevatedPlum.copy(alpha = 0.85f))
                        .border(1.dp, ElectricPurple.copy(alpha = 0.25f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = TextPrimary
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Join a Room",
                        style = MaterialTheme.typography.headlineMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = "Scan host QR or enter the 4-digit room code",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }

            // Segmented Tab Toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(ElevatedPlum.copy(alpha = 0.8f))
                    .border(1.dp, ElectricPurple.copy(alpha = 0.25f), RoundedCornerShape(16.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                JoinTabButton(
                    label = "Scan QR",
                    icon = Icons.Rounded.QrCodeScanner,
                    selected = selectedTab == 0,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        scannedError = null
                        selectedTab = 0
                    }
                )
                JoinTabButton(
                    label = "4-Digit Code",
                    icon = Icons.Rounded.Dialpad,
                    selected = selectedTab == 1,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        scannedError = null
                        torchEnabled = false
                        selectedTab = 1
                    }
                )
            }

            // Sleek 3-step live join progress card with Cancel button
            if (isBusy) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = LaserCyan.copy(alpha = 0.6f)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                CircularProgressIndicator(
                                    color = LaserCyan,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = clientState.statusMessage,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            StepPill("1. Wi-Fi", active = clientState.joinStep == 1, done = clientState.joinStep > 1)
                            StepPill("2. Hotspot", active = clientState.joinStep == 2, done = clientState.joinStep > 2)
                            StepPill("3. Sync", active = clientState.joinStep >= 3, done = false)
                        }

                        OutlinedButton(
                            onClick = {
                                scannedError = null
                                onCancelJoin()
                            },
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, TextSecondary.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel", color = TextPrimary)
                        }
                    }
                }
            }

            // Error + instant recovery card
            val displayError = scannedError ?: clientState.errorMessage
            if (displayError != null && !isBusy) {
                val failedInvite = clientState.lastInvite
                val failedSsid = failedInvite?.ssid
                val failedPass = failedInvite?.passphrase
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = DangerRose.copy(alpha = 0.55f),
                    backgroundColor = DangerRose.copy(alpha = 0.12f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = DangerRose)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(displayError, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                        }
                        if (!failedSsid.isNullOrBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ElevatedPlum.copy(alpha = 0.8f))
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = "Hotspot: $failedSsid",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TextPrimary
                                )
                                if (!failedPass.isNullOrBlank()) {
                                    Text(
                                        text = "Password: $failedPass",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = LaserCyan
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    try {
                                        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                            Intent(Settings.Panel.ACTION_WIFI)
                                        } else {
                                            Intent(Settings.ACTION_WIFI_SETTINGS)
                                        }
                                        context.startActivity(intent)
                                    } catch (_: Exception) {
                                        try {
                                            context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                                        } catch (_: Exception) {
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(if (clientState.statusMessage.contains("Wi-Fi", ignoreCase = true)) "Turn On Wi-Fi" else "Wi-Fi Settings", color = TextPrimary)
                            }
                            if (!failedPass.isNullOrBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("Hotspot Password", failedPass))
                                        Toast.makeText(context, "Copied hotspot password", Toast.LENGTH_SHORT).show()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Copy Pass", color = LaserCyan)
                                }
                            }
                        }
                        if (failedInvite != null) {
                            Button(
                                onClick = {
                                    scannedError = null
                                    onJoinInvite(failedInvite)
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = ElectricPurple),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Retry Auto-Connect", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            if (selectedTab == 0) {
                if (hasCameraPermission) {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = LaserCyan.copy(alpha = 0.35f),
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(ObsidianBlack)
                        ) {
                            OfflineQrScannerPreview(
                                enabled = !isBusy,
                                torchEnabled = torchEnabled && !isBusy,
                                onTorchAvailabilityChanged = { hasTorch = it },
                                onQrText = { raw ->
                                    val invite = SyncProtocol.parseInviteUri(raw)
                                    if (invite != null) {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        scannedError = null
                                        torchEnabled = false
                                        roomCodeInput = invite.roomCode
                                        hostIpInput = invite.hostIp
                                        onJoinInvite(invite)
                                        true
                                    } else {
                                        scannedError = "Not a SyncPulse QR — point at the host's Share QR code."
                                        false
                                    }
                                }
                            )
                            QrReticleOverlay(
                                animateScanLine = !isBusy,
                                modifier = Modifier.fillMaxSize()
                            )

                            if (isBusy) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(ObsidianBlack.copy(alpha = 0.65f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = null,
                                            tint = LaserCyan,
                                            modifier = Modifier.size(44.dp)
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = "QR Scanned",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = TextPrimary
                                        )
                                    }
                                }
                            } else if (hasTorch) {
                                IconButton(
                                    onClick = { torchEnabled = !torchEnabled },
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(10.dp)
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(ObsidianBlack.copy(alpha = 0.65f))
                                        .border(1.dp, LaserCyan.copy(alpha = 0.45f), CircleShape)
                                ) {
                                    Icon(
                                        imageVector = if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                                        contentDescription = "Toggle flash",
                                        tint = if (torchEnabled) LaserCyan else TextPrimary
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Tap the preview to focus. If already on the host's hotspot, joining is instant—otherwise tap 'Connect' when prompted.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                } else {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(20.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = null,
                                tint = CallMutedAmber,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(
                                text = "Camera permission needed",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            Text(
                                text = "Grant camera access to scan the host QR code offline, or switch to 4-Digit Code.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                            Button(
                                onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = ElectricPurple)
                            ) {
                                Text("Enable Camera")
                            }
                        }
                    }
                }
            } else {
                // Manual 4-digit room code / IP entry
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(18.dp)
                ) {
                    Text(
                        text = "Enter 4-Digit Room Code",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Connect to the host's hotspot/Wi-Fi first, then enter the 4-digit code. Leave Host IP blank to auto-find the host.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    val fieldColors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = LaserCyan,
                        unfocusedBorderColor = ElectricPurple.copy(alpha = 0.35f),
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedLabelColor = LaserCyan,
                        unfocusedLabelColor = TextSecondary
                    )

                    OutlinedTextField(
                        value = roomCodeInput,
                        onValueChange = { roomCodeInput = it.filter(Char::isDigit).take(4) },
                        label = { Text("4-Digit Room Code (e.g. 4829)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number
                        ),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = hostIpInput,
                        onValueChange = { hostIpInput = it.trim() },
                        label = { Text("Host IP (optional, e.g. 192.168.43.1)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = udpPortInput,
                            onValueChange = { udpPortInput = it.filter(Char::isDigit).take(5) },
                            label = { Text("UDP Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = fieldColors,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = tcpPortInput,
                            onValueChange = { tcpPortInput = it.filter(Char::isDigit).take(5) },
                            label = { Text("TCP Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = fieldColors,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    Button(
                        onClick = {
                            scannedError = null
                            val normalizedCode = SyncProtocol.normalizeCode(roomCodeInput)
                            if (normalizedCode.length != 4) {
                                scannedError = "Enter the 4-digit numeric room code shown on the host phone."
                                return@Button
                            }
                            if (hostIpInput.isBlank()) {
                                onDiscoverByCode(normalizedCode)
                            } else {
                                val udp = udpPortInput.toIntOrNull()?.takeIf { it in 1024..65535 }
                                    ?: SyncProtocol.DEFAULT_UDP_PORT
                                val tcp = tcpPortInput.toIntOrNull()?.takeIf { it in 1024..65535 }
                                    ?: SyncProtocol.DEFAULT_TCP_PORT
                                onJoinInvite(
                                    RoomInvite(
                                        hostIp = hostIpInput.trim(),
                                        udpPort = udp,
                                        tcpPort = tcp,
                                        token = normalizedCode,
                                        roomCode = normalizedCode
                                    )
                                )
                            }
                        },
                        enabled = !isBusy,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricPurple,
                            contentColor = TextPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                    ) {
                        Text(
                            text = if (hostIpInput.isBlank()) "Find & Connect to Room" else "Connect Directly",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StepPill(label: String, active: Boolean, done: Boolean) {
    val color = when {
        done -> LaserCyan
        active -> DiscoMagenta
        else -> TextSecondary.copy(alpha = 0.5f)
    }
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.55f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (done) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = if (active || done) TextPrimary else TextSecondary,
                fontWeight = if (active || done) FontWeight.Bold else FontWeight.Medium
            )
        )
    }
}

@Composable
private fun JoinTabButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) Brush.linearGradient(listOf(ElectricPurple, DiscoMagenta))
                else Brush.linearGradient(listOf(ObsidianBlack.copy(alpha = 0f), ObsidianBlack.copy(alpha = 0f)))
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) TextPrimary else TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                color = if (selected) TextPrimary else TextSecondary
            )
        )
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun OfflineQrScannerPreview(
    enabled: Boolean,
    torchEnabled: Boolean,
    onTorchAvailabilityChanged: (Boolean) -> Unit,
    onQrText: (String) -> Boolean
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            keepScreenOn = true
        }
    }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val scanLock = remember { AtomicBoolean(false) }
    val invalidCooldownUntilMs = remember { AtomicLong(0L) }
    val lastAnalyzeAtMs = remember { AtomicLong(0L) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    LaunchedEffect(enabled) {
        if (enabled) scanLock.set(false)
    }

    LaunchedEffect(torchEnabled, boundCamera) {
        boundCamera?.let { cam ->
            if (cam.cameraInfo.hasFlashUnit()) {
                cam.cameraControl.enableTorch(torchEnabled)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val listener = Runnable {
            try {
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }
                val resolutionSelector = ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(
                            Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        )
                    )
                    .build()

                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(analyzerExecutor) { imageProxy ->
                    try {
                        val now = SystemClock.elapsedRealtime()
                        // Throttle to ~5 fps (every 200ms) so QR scanning never heats up or lags the phone
                        if (enabled && !scanLock.get() && now >= invalidCooldownUntilMs.get() &&
                            now - lastAnalyzeAtMs.get() >= 200L
                        ) {
                            lastAnalyzeAtMs.set(now)
                            val text = QrCodeUtils.decodeQrFromImage(imageProxy)
                            if (!text.isNullOrBlank() && scanLock.compareAndSet(false, true)) {
                                ContextCompat.getMainExecutor(context).execute {
                                    val accepted = onQrText(text)
                                    if (!accepted) {
                                        // Never freeze on accidental/non-SyncPulse QR codes
                                        invalidCooldownUntilMs.set(SystemClock.elapsedRealtime() + 1400L)
                                        scanLock.set(false)
                                    }
                                }
                            }
                        }
                    } finally {
                        imageProxy.close()
                    }
                }

                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
                boundCamera = camera
                onTorchAvailabilityChanged(camera.cameraInfo.hasFlashUnit())

                // Enable tap-to-focus for bright screens / low-light outdoor scans
                previewView.setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_UP) {
                        val factory = previewView.meteringPointFactory
                        val point = factory.createPoint(event.x, event.y)
                        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                            .build()
                        try {
                            camera.cameraControl.startFocusAndMetering(action)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
            } catch (_: Exception) {
            }
        }
        cameraProviderFuture.addListener(listener, ContextCompat.getMainExecutor(context))

        onDispose {
            try {
                boundCamera?.cameraControl?.enableTorch(false)
            } catch (_: Exception) {
            }
            try {
                cameraProviderFuture.get().unbindAll()
            } catch (_: Exception) {
            }
            analyzerExecutor.shutdownNow()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun QrReticleOverlay(
    animateScanLine: Boolean,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "qr_scan_line")
    val lineProgress by transition.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "qr_line_y"
    )

    Canvas(modifier = modifier) {
        val minDim = size.minDimension
        val boxSize = minDim * 0.64f
        val left = (size.width - boxSize) / 2f
        val top = (size.height - boxSize) / 2f
        val right = left + boxSize
        val bottom = top + boxSize
        val corner = boxSize * 0.16f
        val stroke = 4.dp.toPx()

        // Subtle animated laser cyan scan line
        if (animateScanLine) {
            val y = top + boxSize * lineProgress
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, LaserCyan.copy(alpha = 0.9f), Color.Transparent),
                    startX = left + 8.dp.toPx(),
                    endX = right - 8.dp.toPx()
                ),
                start = Offset(left + 8.dp.toPx(), y),
                end = Offset(right - 8.dp.toPx(), y),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )
        }

        // Top-left
        drawLine(LaserCyan, Offset(left, top + corner), Offset(left, top), stroke, StrokeCap.Round)
        drawLine(LaserCyan, Offset(left, top), Offset(left + corner, top), stroke, StrokeCap.Round)
        // Top-right
        drawLine(LaserCyan, Offset(right - corner, top), Offset(right, top), stroke, StrokeCap.Round)
        drawLine(LaserCyan, Offset(right, top), Offset(right, top + corner), stroke, StrokeCap.Round)
        // Bottom-left
        drawLine(LaserCyan, Offset(left, bottom - corner), Offset(left, bottom), stroke, StrokeCap.Round)
        drawLine(LaserCyan, Offset(left, bottom), Offset(left + corner, bottom), stroke, StrokeCap.Round)
        // Bottom-right
        drawLine(LaserCyan, Offset(right - corner, bottom), Offset(right, bottom), stroke, StrokeCap.Round)
        drawLine(LaserCyan, Offset(right, bottom), Offset(right, bottom - corner), stroke, StrokeCap.Round)
    }
}
