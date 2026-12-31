package com.syncpulse.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.BroadcastOnPersonal
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.syncpulse.app.BuildConfig
import com.syncpulse.app.PermissionStatusSnapshot
import com.syncpulse.app.ui.theme.CallMutedAmber
import com.syncpulse.app.ui.theme.DeepPlum
import com.syncpulse.app.ui.theme.DiscoBackdrop
import com.syncpulse.app.ui.theme.DiscoMagenta
import com.syncpulse.app.ui.theme.ElectricPurple
import com.syncpulse.app.ui.theme.ElevatedPlum
import com.syncpulse.app.ui.theme.GlassCard
import com.syncpulse.app.ui.theme.LaserCyan
import com.syncpulse.app.ui.theme.ObsidianBlack
import com.syncpulse.app.ui.theme.StatusPill
import com.syncpulse.app.ui.theme.TextPrimary
import com.syncpulse.app.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    deviceName: String,
    permissions: PermissionStatusSnapshot,
    activeHostRoomCode: String?,
    activeHostClientCount: Int,
    activeClientRoomCode: String?,
    onReturnToHost: () -> Unit,
    onEndActiveHost: () -> Unit,
    onReturnToClient: () -> Unit,
    onLeaveActiveClient: () -> Unit,
    onRenameDevice: (String) -> Unit,
    onHostRoom: () -> Unit,
    onJoinRoom: () -> Unit,
    onRequestPermissions: () -> Unit
) {
    var showRenameDialog by remember { mutableStateOf(false) }
    var draftName by remember(deviceName) { mutableStateOf(deviceName) }

    val allGranted = permissions.recordAudio &&
        permissions.camera &&
        permissions.readPhoneState &&
        permissions.notifications &&
        permissions.nearbyWifi

    DiscoBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Header + Brand mark
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(listOf(ElectricPurple, DiscoMagenta))
                            )
                            .border(1.dp, LaserCyan.copy(alpha = 0.55f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "SyncPulse",
                            tint = TextPrimary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "SyncPulse",
                            style = MaterialTheme.typography.headlineMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = "Multi-phone outdoor sync",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
                StatusPill(
                    text = "Offline Ready",
                    accentColor = LaserCyan,
                    leadingDot = true
                )
            }

            // Editable device name pill
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(ElevatedPlum.copy(alpha = 0.85f))
                    .border(1.dp, ElectricPurple.copy(alpha = 0.30f), CircleShape)
                    .clickable {
                        draftName = deviceName
                        showRenameDialog = true
                    }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "This phone: ",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                Text(
                    text = deviceName,
                    style = MaterialTheme.typography.labelLarge,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Rename device",
                    tint = LaserCyan,
                    modifier = Modifier.size(15.dp)
                )
            }

            // Active Session banner (prevents invisible background hotspot/room after pressing Back)
            if (!activeHostRoomCode.isNullOrBlank()) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = DiscoMagenta.copy(alpha = 0.65f),
                    backgroundColor = DiscoMagenta.copy(alpha = 0.14f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Hosting Room $activeHostRoomCode",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            Text(
                                text = "$activeHostClientCount phone(s) synced • Hotspot active",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onEndActiveHost,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("End", color = CallMutedAmber)
                            }
                            Button(
                                onClick = onReturnToHost,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = DiscoMagenta)
                            ) {
                                Text("Open", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            } else if (!activeClientRoomCode.isNullOrBlank()) {
                GlassCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = LaserCyan.copy(alpha = 0.65f),
                    backgroundColor = LaserCyan.copy(alpha = 0.12f),
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Synced in Room $activeClientRoomCode",
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary
                            )
                            Text(
                                text = "Audio sync running in background",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextSecondary
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onLeaveActiveClient,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Leave", color = CallMutedAmber)
                            }
                            Button(
                                onClick = onReturnToClient,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = LaserCyan,
                                    contentColor = ObsidianBlack
                                )
                            ) {
                                Text("Open", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Hero headline
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "One beat.\nEvery nearby phone.",
                    style = MaterialTheme.typography.displayLarge,
                    color = TextPrimary
                )
                Text(
                    text = "Stream live media audio or a local song queue over Wi-Fi Hotspot with NTP-synced UDP timing—zero internet or mobile data needed.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextSecondary
                )
            }

            // Action Card 1: Host a Room
            PrimaryActionCard(
                title = "Host a Room",
                subtitle = "Start a local hotspot or Wi-Fi room, show a QR code, and broadcast Live Audio or Local Song Queue.",
                badgeText = "HOST BROADCAST",
                icon = Icons.Rounded.BroadcastOnPersonal,
                accentStart = ElectricPurple,
                accentEnd = DiscoMagenta,
                onClick = onHostRoom
            )

            // Action Card 2: Join a Room
            PrimaryActionCard(
                title = "Join a Room",
                subtitle = "Scan the host QR code or enter the short room code to lock clocks and play in sync.",
                badgeText = "LISTENER MODE",
                icon = Icons.Rounded.QrCodeScanner,
                accentStart = LaserCyan,
                accentEnd = ElectricPurple,
                onClick = onJoinRoom
            )

            // Permissions Status Card
            GlassCard(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = if (allGranted) LaserCyan else CallMutedAmber,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Permissions Status",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                    }
                    if (allGranted) {
                        Text(
                            text = "All set",
                            style = MaterialTheme.typography.labelLarge,
                            color = LaserCyan
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PermissionChip("Audio Capture", permissions.recordAudio)
                    PermissionChip("Camera (QR)", permissions.camera)
                    PermissionChip("Call Guard", permissions.readPhoneState)
                    PermissionChip("Notifications", permissions.notifications)
                    PermissionChip("Local Hotspot", permissions.nearbyWifi)
                }
                if (!allGranted) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Button(
                        onClick = onRequestPermissions,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricPurple,
                            contentColor = TextPrimary
                        )
                    ) {
                        Text(
                            text = "Grant Missing Permissions",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Footer offline assurance strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.WifiOff,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Local UDP • Strict Call Exclusion • v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
        }
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = DeepPlum,
            title = { Text("Device Name", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(26) },
                    singleLine = true,
                    label = { Text("Shown on host ring") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = ElectricPurple,
                        unfocusedBorderColor = ElectricPurple.copy(alpha = 0.35f),
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedLabelColor = LaserCyan,
                        unfocusedLabelColor = TextSecondary
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameDevice(draftName)
                        showRenameDialog = false
                    }
                ) {
                    Text("Save", color = LaserCyan, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun PrimaryActionCard(
    title: String,
    subtitle: String,
    badgeText: String,
    icon: ImageVector,
    accentStart: Color,
    accentEnd: Color,
    onClick: () -> Unit
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = accentStart.copy(alpha = 0.42f),
        contentPadding = PaddingValues(18.dp),
        onClick = onClick
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(accentStart, accentEnd))),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (accentStart == LaserCyan) ObsidianBlack else TextPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = accentStart,
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun PermissionChip(label: String, granted: Boolean) {
    val accent = if (granted) LaserCyan else CallMutedAmber
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.12f))
            .border(1.dp, accent.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(color = TextPrimary)
        )
    }
}
