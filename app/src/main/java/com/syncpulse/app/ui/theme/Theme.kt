package com.syncpulse.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val SyncPulseDarkColorScheme = darkColorScheme(
    primary = ElectricPurple,
    onPrimary = TextPrimary,
    primaryContainer = ElevatedPlum,
    onPrimaryContainer = TextPrimary,
    secondary = DiscoMagenta,
    onSecondary = TextPrimary,
    secondaryContainer = DeepPlum,
    onSecondaryContainer = TextPrimary,
    tertiary = LaserCyan,
    onTertiary = ObsidianBlack,
    background = ObsidianBlack,
    onBackground = TextPrimary,
    surface = DeepPlum,
    onSurface = TextPrimary,
    surfaceVariant = ElevatedPlum,
    onSurfaceVariant = TextSecondary,
    outline = ElectricPurple.copy(alpha = 0.35f),
    outlineVariant = ElectricPurple.copy(alpha = 0.18f),
    error = CallMutedAmber,
    onError = ObsidianBlack
)

@Composable
fun SyncPulseTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SyncPulseDarkColorScheme,
        typography = SyncPulseTypography,
        content = content
    )
}
