package com.syncpulse.app.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneDisabled
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.syncpulse.app.CaptureMode
import com.syncpulse.app.ClientSyncStatus
import com.syncpulse.app.ConnectedClientInfo
import com.syncpulse.app.HostUiState
import com.syncpulse.app.network.sync.QrCodeUtils
import com.syncpulse.app.network.sync.SyncProtocol
import com.syncpulse.app.ui.theme.CallMutedAmber
import com.syncpulse.app.ui.theme.DangerRose
import com.syncpulse.app.ui.theme.DeepPlum
import com.syncpulse.app.ui.theme.DiscoBackdrop
import com.syncpulse.app.ui.theme.DiscoMagenta
import com.syncpulse.app.ui.theme.ElectricPurple
import com.syncpulse.app.ui.theme.ElevatedPlum
import com.syncpulse.app.ui.theme.GlassCard
import com.syncpulse.app.ui.theme.LaserCyan
import com.syncpulse.app.ui.theme.LiveBeatReactiveOrb
import com.syncpulse.app.ui.theme.ObsidianBlack
import com.syncpulse.app.ui.theme.StatusPill
import com.syncpulse.app.ui.theme.TextPrimary
import com.syncpulse.app.ui.theme.TextSecondary
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostRoomScreen(
    state: HostUiState,
    amplitudeFlow: StateFlow<Float>,
    onEndRoom: () -> Unit,
    onStartHotspot: () -> Unit,
    onUseLocalWifi: () -> Unit,
    onRefreshIp: () -> Unit,
    onConsumeWifiPanel: () -> Unit,
    onRequestLiveCapture: () -> Unit,
    onStopLiveCapture: () -> Unit,
    onSelectLocalQueueMode: () -> Unit,
    onPickLocalSongs: () -> Unit,
    onToggleQueuePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSelectTrack: (Int) -> Unit,
    onRemoveTrack: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onSetTargetLeadMs: (Int) -> Unit,
    onSeekQueueTo: (Long) -> Unit,
    onPlayTestChime: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var showQrSheet by remember { mutableStateOf(false) }

    // Automatically refresh host IP when returning from Android Hotspot / Wi-Fi Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshIp()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.needsWifiPanel) {
        if (state.needsWifiPanel) {
            onConsumeWifiPanel()
            openWifiPanel(context)
        }
    }

    val formattedCode = if (state.roomCode.isBlank()) "----" else SyncProtocol.formatRoomCode(state.roomCode)

    DiscoBackdrop(accentIntensity = 1.0f) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onEndRoom,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(ElevatedPlum.copy(alpha = 0.85f))
                        .border(1.dp, ElectricPurple.copy(alpha = 0.25f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "End room",
                        tint = TextPrimary
                    )
                }

                StatusPill(
                    text = "ROOM $formattedCode",
                    accentColor = LaserCyan,
                    leadingDot = true,
                    onClick = {
                        onRefreshIp()
                        showQrSheet = true
                    }
                )

                IconButton(
                    onClick = {
                        onRefreshIp()
                        showQrSheet = true
                    },
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(ElectricPurple, DiscoMagenta)))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = "Share QR code",
                        tint = TextPrimary
                    )
                }
            }

            // Host Call Guard Banner
            if (state.isHostInCall) {
                AlertBanner(
                    icon = Icons.Rounded.PhoneDisabled,
                    accent = CallMutedAmber,
                    title = "Phone call detected — stream paused",
                    body = "Voice calls are never captured. SyncPulse will resume automatically when the call ends."
                )
            }

            // DRM / Blocked Capture Notice Banner
            if (state.isDrmOrSilenceDetected && state.captureMode == CaptureMode.LIVE_DEVICE_AUDIO) {
                AlertBanner(
                    icon = Icons.Rounded.WarningAmber,
                    accent = CallMutedAmber,
                    title = "App blocks live audio capture",
                    body = "Sustained silence detected while media is playing (DRM or app policy). Switch to the built-in Local Song Queue to keep syncing.",
                    actionLabel = "Use Local Song Queue",
                    onAction = onSelectLocalQueueMode
                )
            }

            // Error notice
            state.errorMessage?.let { err ->
                AlertBanner(
                    icon = Icons.Rounded.WarningAmber,
                    accent = DangerRose,
                    title = "Capture notice",
                    body = err
                )
            }

            // Central Beat-Reactive Orb + Orbiting Client Ring (collects amplitude locally — zero full-screen lag)
            LiveBeatReactiveOrb(
                amplitudeFlow = amplitudeFlow,
                primaryColor = ElectricPurple,
                secondaryColor = DiscoMagenta,
                clients = state.clients,
                showOrbitRing = true,
                isMutedOrPaused = state.isHostInCall,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(270.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = state.clients.size.toString(),
                        style = MaterialTheme.typography.displayLarge.copy(
                            color = if (state.isHostInCall) CallMutedAmber else TextPrimary
                        )
                    )
                    Text(
                        text = if (state.clients.size == 1) "PHONE SYNCED" else "PHONES SYNCED",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TextSecondary,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = when {
                            state.isHostInCall -> "CALL PAUSED"
                            state.captureMode == CaptureMode.LIVE_DEVICE_AUDIO && state.isLiveCaptureActive -> "LIVE AUDIO"
                            state.captureMode == CaptureMode.LOCAL_SONG_QUEUE && state.isQueuePlaying -> "QUEUE LIVE"
                            else -> "STANDBY"
                        },
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = when {
                                state.isHostInCall -> CallMutedAmber
                                state.isLiveCaptureActive || state.isQueuePlaying -> LaserCyan
                                else -> TextSecondary
                            }
                        )
                    )
                }
            }

            // Legend for orbiting dots
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                OrbitLegendItem("Locked", LaserCyan)
                OrbitLegendItem("Synced", ElectricPurple)
                OrbitLegendItem("Call Muted", CallMutedAmber)
            }

            // Network Transport Card (Local Hotspot vs Local Wi-Fi)
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Offline Transport",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = "${state.hostIp}:${state.udpPort} (UDP)",
                            style = MaterialTheme.typography.labelMedium,
                            color = LaserCyan
                        )
                    }
                    StatusPill(
                        text = when {
                            state.hotspotActive -> "Hotspot On"
                            !state.isWifiEnabled && (state.hostIp.isBlank() || state.hostIp == "127.0.0.1") -> "Wi-Fi Off"
                            else -> "Ready"
                        },
                        accentColor = when {
                            state.hotspotActive -> LaserCyan
                            !state.isWifiEnabled && (state.hostIp.isBlank() || state.hostIp == "127.0.0.1") -> CallMutedAmber
                            else -> ElectricPurple
                        },
                        leadingDot = true
                    )
                    IconButton(onClick = onRefreshIp) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh IP",
                            tint = TextSecondary
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ModeSegmentButton(
                        label = if (state.isStartingHotspot) "Starting..." else "Local Hotspot",
                        icon = Icons.Rounded.WifiTethering,
                        selected = state.hotspotActive,
                        accent = DiscoMagenta,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (!state.isStartingHotspot) onStartHotspot()
                        }
                    )
                    ModeSegmentButton(
                        label = "Local Wi-Fi",
                        icon = Icons.Rounded.Wifi,
                        selected = !state.hotspotActive,
                        accent = ElectricPurple,
                        modifier = Modifier.weight(1f),
                        onClick = onUseLocalWifi
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { openWifiPanel(context) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Turn On Wi-Fi", style = MaterialTheme.typography.labelLarge, color = LaserCyan)
                    }
                    OutlinedButton(
                        onClick = { openHotspotSettings(context) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Hotspot Settings", style = MaterialTheme.typography.labelLarge, color = TextPrimary)
                    }
                }
                Text(
                    text = "Tip: Android 10+ requires 1 tap to toggle Wi-Fi or Personal Hotspot. If Local Hotspot acts up on your phone, use Hotspot Settings — it never needs a reboot.",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Outdoor Sync Buffer",
                    style = MaterialTheme.typography.labelLarge,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(120 to "Tight 120ms", 180 to "Balanced 180ms", 260 to "Outdoor 260ms").forEach { (ms, label) ->
                        val selected = state.targetLeadMs == ms
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) LaserCyan.copy(alpha = 0.2f) else ElevatedPlum.copy(alpha = 0.65f))
                                .border(
                                    1.dp,
                                    if (selected) LaserCyan.copy(alpha = 0.8f) else ElectricPurple.copy(alpha = 0.2f),
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable { onSetTargetLeadMs(ms) }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (selected) LaserCyan else TextSecondary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                ),
                                maxLines = 1
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onPlayTestChime,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, DiscoMagenta.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Play Sync Test Chime (All Phones)",
                        style = MaterialTheme.typography.labelLarge,
                        color = DiscoMagenta
                    )
                }
                if (state.hotspotActive && !state.hotspotSsid.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Hotspot: ${state.hotspotSsid}  •  Pass: ${state.hotspotPassphrase.orEmpty()}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Android auto-generates the Wi-Fi name/password. QR scan connects friends automatically—no typing needed.",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                } else if (!state.hotspotError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = state.hotspotError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = CallMutedAmber
                    )
                }
            }

            // Capture Mode Toggle: Live Device Audio vs Local Song Queue
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "Audio Source",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ModeSegmentButton(
                        label = "Live Device Audio",
                        icon = Icons.Rounded.GraphicEq,
                        selected = state.captureMode == CaptureMode.LIVE_DEVICE_AUDIO,
                        accent = LaserCyan,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (!state.isLiveCaptureActive) {
                                onRequestLiveCapture()
                            }
                        }
                    )
                    ModeSegmentButton(
                        label = "Local Song Queue",
                        icon = Icons.Rounded.LibraryMusic,
                        selected = state.captureMode == CaptureMode.LOCAL_SONG_QUEUE,
                        accent = ElectricPurple,
                        modifier = Modifier.weight(1f),
                        onClick = onSelectLocalQueueMode
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                if (state.captureMode == CaptureMode.LIVE_DEVICE_AUDIO) {
                    Text(
                        text = if (state.isLiveCaptureActive) {
                            "Capturing non-DRM media & game audio only (voice calls strictly excluded)."
                        } else {
                            "Tap below to grant Android MediaProjection consent and share any non-DRM app audio."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = if (state.isLiveCaptureActive) onStopLiveCapture else onRequestLiveCapture,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (state.isLiveCaptureActive) DangerRose else ElectricPurple,
                                contentColor = TextPrimary
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (state.isLiveCaptureActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (state.isLiveCaptureActive) "Stop Live Capture" else "Start Live Capture")
                        }
                    }
                } else {
                    // Built-in Local Song Queue (Media3 ExoPlayer)
                    val currentTrack = state.queue.getOrNull(state.currentTrackIndex)
                    Text(
                        text = currentTrack?.title ?: "No songs queued yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (state.currentDurationMs > 0L) {
                        Spacer(modifier = Modifier.height(6.dp))
                        var isSeeking by remember { mutableStateOf(false) }
                        var seekFraction by remember { mutableStateOf(0f) }
                        val liveFraction = (state.currentPositionMs.toFloat() / state.currentDurationMs.toFloat()).coerceIn(0f, 1f)
                        val displayedFraction = if (isSeeking) seekFraction else liveFraction
                        Slider(
                            value = displayedFraction,
                            onValueChange = {
                                isSeeking = true
                                seekFraction = it
                            },
                            onValueChangeFinished = {
                                onSeekQueueTo((seekFraction * state.currentDurationMs).toLong())
                                isSeeking = false
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = LaserCyan,
                                activeTrackColor = LaserCyan,
                                inactiveTrackColor = ElevatedPlum
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatDurationMs((displayedFraction * state.currentDurationMs).toLong()),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                            Text(
                                text = formatDurationMs(state.currentDurationMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            IconButton(
                                onClick = onSkipPrevious,
                                enabled = state.queue.isNotEmpty()
                            ) {
                                Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = TextPrimary)
                            }
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(listOf(ElectricPurple, DiscoMagenta)))
                                    .clickable {
                                        if (state.queue.isEmpty()) onPickLocalSongs() else onToggleQueuePlayPause()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (state.isQueuePlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = "Play or pause",
                                    tint = TextPrimary,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            IconButton(
                                onClick = onSkipNext,
                                enabled = state.queue.isNotEmpty()
                            ) {
                                Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = TextPrimary)
                            }
                        }

                        OutlinedButton(
                            onClick = onPickLocalSongs,
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, LaserCyan.copy(alpha = 0.55f))
                        ) {
                            Icon(
                                Icons.Rounded.Add,
                                contentDescription = null,
                                tint = LaserCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add Songs", color = LaserCyan)
                        }
                    }

                    if (state.queue.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${state.queue.size} track(s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                            Text(
                                text = "Clear Queue",
                                style = MaterialTheme.typography.labelLarge.copy(color = CallMutedAmber),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onClearQueue() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            state.queue.forEachIndexed { idx, track ->
                                val isCurrent = idx == state.currentTrackIndex
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            if (isCurrent) ElectricPurple.copy(alpha = 0.22f) else ElevatedPlum.copy(alpha = 0.55f)
                                        )
                                        .clickable { onSelectTrack(idx) }
                                        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${idx + 1}.",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isCurrent) LaserCyan else TextSecondary
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (isCurrent) TextPrimary else TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { onRemoveTrack(idx) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Remove track",
                                            tint = TextSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Live Connected Clients List
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Connected Devices",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    Text(
                        text = "${state.clients.size} online",
                        style = MaterialTheme.typography.labelMedium,
                        color = LaserCyan
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (state.clients.isEmpty()) {
                    Text(
                        text = "No phones joined yet. Tap the QR icon above so nearby friends can scan and sync.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.clients.forEach { client ->
                            ConnectedClientRow(client)
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = onEndRoom,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                shape = RoundedCornerShape(14.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, DangerRose.copy(alpha = 0.5f))
            ) {
                Text("End Host Room", color = DangerRose, fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (showQrSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val inviteUri = remember(state.invite) { SyncProtocol.encodeInviteUri(state.invite) }
        val qrBitmap = remember(inviteUri) { QrCodeUtils.generateQrBitmap(inviteUri, sizePx = 640) }

        // Temporarily boost brightness & keep screen awake so client cameras scan effortlessly
        DisposableEffect(Unit) {
            val activity = context.findActivity()
            val window = activity?.window
            val lp = window?.attributes
            val originalBrightness = lp?.screenBrightness ?: -1f
            if (window != null && lp != null) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                lp.screenBrightness = 0.95f
                window.attributes = lp
            }
            onDispose {
                if (window != null) {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    val restore = window.attributes
                    restore.screenBrightness = originalBrightness
                    window.attributes = restore
                }
            }
        }

        // Refresh IP whenever QR sheet opens and if still loopback
        LaunchedEffect(state.hostIp) {
            if (state.hostIp.isBlank() || state.hostIp == "127.0.0.1") {
                kotlinx.coroutines.delay(400)
                onRefreshIp()
            }
        }

        ModalBottomSheet(
            onDismissRequest = { showQrSheet = false },
            sheetState = sheetState,
            containerColor = DeepPlum
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 30.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Scan to Join Room",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "Scan QR to auto-connect to the hotspot and join with zero manual typing.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.76f)
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.White)
                        .border(2.dp, LaserCyan.copy(alpha = 0.7f), RoundedCornerShape(22.dp))
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Room QR code",
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Text(
                    text = formattedCode,
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontFamily = FontFamily.Monospace,
                        color = LaserCyan
                    )
                )
                Text(
                    text = "${state.hostIp}  •  UDP ${state.udpPort} / TCP ${state.tcpPort}",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextSecondary
                )
                if (!state.hotspotSsid.isNullOrBlank()) {
                    GlassCard(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Hotspot Wi-Fi: ${state.hotspotSsid}",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = TextPrimary
                                )
                                Text(
                                    text = "Password: ${state.hotspotPassphrase.orEmpty()}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = LaserCyan
                                )
                            }
                            val hotspotPass = state.hotspotPassphrase
                            if (!hotspotPass.isNullOrBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        copyText(context, "Hotspot Password", hotspotPass)
                                        Toast.makeText(context, "Copied hotspot password", Toast.LENGTH_SHORT).show()
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, LaserCyan.copy(alpha = 0.5f))
                                ) {
                                    Text("Copy", color = LaserCyan)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Note: Android restricts renaming Local Hotspot. Your 4-digit SyncPulse room code above is digits only.",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }

                Button(
                    onClick = {
                        copyText(context, "SyncPulse Code", state.roomCode)
                        Toast.makeText(context, "Copied room code $formattedCode", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = ElectricPurple)
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Copy Room Code")
                }
            }
        }
    }
}

@Composable
private fun OrbitLegendItem(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary
        )
    }
}

@Composable
private fun ModeSegmentButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = if (selected) accent.copy(alpha = 0.22f) else ElevatedPlum.copy(alpha = 0.65f)
    val border = if (selected) accent.copy(alpha = 0.8f) else ElectricPurple.copy(alpha = 0.2f)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) accent else TextSecondary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                color = if (selected) TextPrimary else TextSecondary
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ConnectedClientRow(client: ConnectedClientInfo) {
    val accent = when (client.status) {
        ClientSyncStatus.CALL_MUTED -> CallMutedAmber
        ClientSyncStatus.TIGHTLY_LOCKED -> LaserCyan
        ClientSyncStatus.SYNCED -> ElectricPurple
        ClientSyncStatus.SYNCING -> TextSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ElevatedPlum.copy(alpha = 0.72f))
            .border(1.dp, accent.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(accent)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = client.name,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${client.ipAddress}  •  drift ${client.driftMs} ms",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }
        if (client.status == ClientSyncStatus.CALL_MUTED) {
            Icon(
                imageVector = Icons.Rounded.PhoneDisabled,
                contentDescription = "Call Muted",
                tint = CallMutedAmber,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = client.status.label,
                style = MaterialTheme.typography.labelLarge.copy(color = accent)
            )
            Text(
                text = "${client.latencyMs} ms",
                style = MaterialTheme.typography.labelMedium,
                color = TextPrimary
            )
        }
    }
}

@Composable
private fun AlertBanner(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    title: String,
    body: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = accent.copy(alpha = 0.6f),
        backgroundColor = accent.copy(alpha = 0.12f),
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = accent)
                Spacer(modifier = Modifier.height(2.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                if (actionLabel != null && onAction != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onAction,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = ObsidianBlack
                        )
                    ) {
                        Text(actionLabel, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun copyText(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun openWifiPanel(context: Context) {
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

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return "%d:%02d".format(mins, secs)
}

private fun openHotspotSettings(context: Context) {
    val attempts = listOf(
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS)
    )
    for (intent in attempts) {
        try {
            context.startActivity(intent)
            return
        } catch (_: Exception) {
        }
    }
}
