package com.blockbuddy.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF0D1117)
val ObsidianSurface = Color(0xFF161B22)
val ObsidianSurfaceAlt = Color(0xFF1F2733)
val EmeraldPrimary = Color(0xFF10B981)
val MuseViolet = Color(0xFF8B5CF6)
val CrimsonAlert = Color(0xFFEF4444)
val AmberWarning = Color(0xFFF59E0B)
val TextPrimary = Color(0xFFF3F4F6)
val TextSecondary = Color(0xFF9CA3AF)

private val DarkColors = darkColorScheme(
    primary = EmeraldPrimary,
    onPrimary = Color(0xFF042F2E),
    secondary = MuseViolet,
    onSecondary = Color.White,
    tertiary = AmberWarning,
    error = CrimsonAlert,
    onError = Color.White,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = ObsidianSurfaceAlt,
    onSurfaceVariant = TextSecondary
)

@Composable
fun BlockBuddyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        content = content
    )
}
