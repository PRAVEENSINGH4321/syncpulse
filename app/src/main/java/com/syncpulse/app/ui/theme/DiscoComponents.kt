package com.syncpulse.app.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.syncpulse.app.ClientSyncStatus
import com.syncpulse.app.ConnectedClientInfo
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Full-screen OLED Obsidian backdrop with soft deep-plum radial ambient pools.
 */
@Composable
fun DiscoBackdrop(
    modifier: Modifier = Modifier,
    accentIntensity: Float = 1f,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBlack)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val clamped = accentIntensity.coerceIn(0.3f, 1.4f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ElectricPurple.copy(alpha = 0.22f * clamped),
                        DeepPlum.copy(alpha = 0.14f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.2f, h * 0.14f),
                    radius = w * 0.9f
                ),
                center = Offset(w * 0.2f, h * 0.14f),
                radius = w * 0.9f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        DiscoMagenta.copy(alpha = 0.14f * clamped),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.85f, h * 0.78f),
                    radius = w * 0.75f
                ),
                center = Offset(w * 0.85f, h * 0.78f),
                radius = w * 0.75f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        LaserCyan.copy(alpha = 0.07f * clamped),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.42f),
                    radius = w * 0.65f
                ),
                center = Offset(w * 0.5f, h * 0.42f),
                radius = w * 0.65f
            )
        }
        content()
    }
}

/**
 * Glass-dark card matching SyncPulse spec:
 * #140B24 at ~85% opacity with subtle 1.dp #9B2CFF border at 25% alpha.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    borderColor: Color = GlassCardBorder,
    backgroundColor: Color = GlassCardBackground,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Surface(
        modifier = modifier
            .clip(shape)
            .then(clickModifier),
        shape = shape,
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}

/**
 * Compact pill badge for sync state, room codes, and permissions.
 */
@Composable
fun StatusPill(
    text: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    leadingDot: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val shape = CircleShape
    Row(
        modifier = modifier
            .clip(shape)
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.45f), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (leadingDot) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge.copy(
                color = accentColor,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}

/**
 * Leaf wrapper that collects a throttled amplitude StateFlow inside itself so
 * audio beats ONLY recompose the orb—never the surrounding screen, cards, or sliders.
 */
@Composable
fun LiveBeatReactiveOrb(
    amplitudeFlow: StateFlow<Float>,
    primaryColor: Color,
    secondaryColor: Color,
    modifier: Modifier = Modifier,
    clients: List<ConnectedClientInfo> = emptyList(),
    showOrbitRing: Boolean = false,
    isMutedOrPaused: Boolean = false,
    centerContent: @Composable BoxScope.() -> Unit
) {
    val amplitude by amplitudeFlow.collectAsState()
    BeatReactiveOrb(
        amplitude = amplitude,
        primaryColor = primaryColor,
        secondaryColor = secondaryColor,
        modifier = modifier,
        clients = clients,
        showOrbitRing = showOrbitRing,
        isMutedOrPaused = isMutedOrPaused,
        centerContent = centerContent
    )
}

/**
 * Central soft beat-reactive orb used on both Host Room (with orbiting clients)
 * and Client Player screens. No harsh flashing strobes—smooth exponential breathing.
 */
@Composable
fun BeatReactiveOrb(
    amplitude: Float,
    primaryColor: Color,
    secondaryColor: Color,
    modifier: Modifier = Modifier,
    clients: List<ConnectedClientInfo> = emptyList(),
    showOrbitRing: Boolean = false,
    isMutedOrPaused: Boolean = false,
    centerContent: @Composable BoxScope.() -> Unit
) {
    val smoothedAmp by animateFloatAsState(
        targetValue = if (isMutedOrPaused) 0.08f else amplitude.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        label = "orb_amp"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "orb_motion")
    val slowBreath by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_breath"
    )
    val orbitRotation by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 28000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbit_rotation"
    )

    val glowColor = if (isMutedOrPaused) CallMutedAmber else primaryColor
    val rimColor = if (isMutedOrPaused) CallMutedAmber.copy(alpha = 0.7f) else secondaryColor

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val minDim = size.minDimension
            val orbitRadius = minDim * 0.42f
            val coreRadius = minDim * (0.24f + smoothedAmp * 0.045f + slowBreath * 0.012f)
            val haloRadius = minDim * (0.43f + smoothedAmp * 0.07f + slowBreath * 0.025f)

            // Soft radial beat-reactive halo behind the orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        glowColor.copy(alpha = 0.36f + smoothedAmp * 0.28f),
                        rimColor.copy(alpha = 0.14f + smoothedAmp * 0.12f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = haloRadius
                ),
                center = center,
                radius = haloRadius
            )

            // Outer orbiting ring for Host Room
            if (showOrbitRing) {
                drawCircle(
                    color = ElectricPurple.copy(alpha = 0.26f),
                    radius = orbitRadius,
                    center = center,
                    style = Stroke(width = 1.6.dp.toPx())
                )
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            LaserCyan.copy(alpha = 0.55f),
                            ElectricPurple.copy(alpha = 0.65f),
                            DiscoMagenta.copy(alpha = 0.45f),
                            Color.Transparent
                        ),
                        center = center
                    ),
                    startAngle = orbitRotation,
                    sweepAngle = 210f,
                    useCenter = false,
                    topLeft = Offset(center.x - orbitRadius, center.y - orbitRadius),
                    size = Size(orbitRadius * 2f, orbitRadius * 2f),
                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Secondary harmonic wave ring
            val waveRadius = coreRadius + (minDim * (0.045f + smoothedAmp * 0.035f))
            drawCircle(
                color = rimColor.copy(alpha = 0.24f + smoothedAmp * 0.25f),
                radius = waveRadius,
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )

            // Core glass orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ElevatedPlum.copy(alpha = 0.96f),
                        DeepPlum.copy(alpha = 0.95f),
                        ObsidianBlack.copy(alpha = 0.98f)
                    ),
                    center = Offset(center.x - coreRadius * 0.25f, center.y - coreRadius * 0.28f),
                    radius = coreRadius * 1.45f
                ),
                center = center,
                radius = coreRadius
            )

            // Gradient rim around core orb
            drawCircle(
                brush = Brush.sweepGradient(
                    colors = listOf(glowColor, rimColor, glowColor),
                    center = center
                ),
                radius = coreRadius,
                center = center,
                style = Stroke(width = 2.8.dp.toPx())
            )

            // Orbiting client dots on the Host Room screen
            if (showOrbitRing && clients.isNotEmpty()) {
                val baseAngleStep = 360.0 / clients.size.toDouble()
                clients.forEachIndexed { index, client ->
                    val angleDeg = -90.0 + (index * baseAngleStep) + (orbitRotation * 0.12)
                    val angleRad = angleDeg * (PI / 180.0)
                    val dotCenter = Offset(
                        x = center.x + (orbitRadius * cos(angleRad)).toFloat(),
                        y = center.y + (orbitRadius * sin(angleRad)).toFloat()
                    )

                    val dotColor = when (client.status) {
                        ClientSyncStatus.CALL_MUTED -> CallMutedAmber
                        ClientSyncStatus.TIGHTLY_LOCKED -> LaserCyan
                        ClientSyncStatus.SYNCED -> if (index % 2 == 0) ElectricPurple else DiscoMagenta
                        ClientSyncStatus.SYNCING -> TextSecondary
                    }

                    val pulseFactor = if (client.status == ClientSyncStatus.CALL_MUTED) {
                        1f
                    } else {
                        1f + (smoothedAmp * 0.35f) + (slowBreath * 0.14f)
                    }

                    // Soft outer glow around each client dot
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(dotColor.copy(alpha = 0.65f), Color.Transparent),
                            center = dotCenter,
                            radius = 18.dp.toPx() * pulseFactor
                        ),
                        center = dotCenter,
                        radius = 18.dp.toPx() * pulseFactor
                    )

                    // Solid core node
                    val nodeRadius = if (client.status == ClientSyncStatus.CALL_MUTED) {
                        10.dp.toPx()
                    } else {
                        7.5.dp.toPx() * (0.95f + slowBreath * 0.1f)
                    }
                    drawCircle(
                        color = dotColor,
                        center = dotCenter,
                        radius = nodeRadius
                    )
                    drawCircle(
                        color = ObsidianBlack,
                        center = dotCenter,
                        radius = nodeRadius,
                        style = Stroke(width = 1.6.dp.toPx())
                    )

                    // Draw crisp muted-call phone slash glyph inside amber dot
                    if (client.status == ClientSyncStatus.CALL_MUTED) {
                        val s = 4.2.dp.toPx()
                        // Simplified crossed handset bars
                        drawLine(
                            color = ObsidianBlack,
                            start = Offset(dotCenter.x - s, dotCenter.y - s),
                            end = Offset(dotCenter.x + s, dotCenter.y + s),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = ObsidianBlack,
                            start = Offset(dotCenter.x - s * 0.7f, dotCenter.y + s * 0.4f),
                            end = Offset(dotCenter.x + s * 0.7f, dotCenter.y - s * 0.4f),
                            strokeWidth = 1.6.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
        }
        centerContent()
    }
}
