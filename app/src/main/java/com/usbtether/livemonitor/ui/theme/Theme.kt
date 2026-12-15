package com.usbtether.livemonitor.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val OkGreen = Color(0xFF34C759)
val WarnAmber = Color(0xFFFFB020)
val CritRed = Color(0xFFFF453A)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF7CC4FF),
    onPrimary = Color(0xFF00213A),
    primaryContainer = Color(0xFF123A5A),
    onPrimaryContainer = Color(0xFFD2E8FF),
    secondary = Color(0xFF9FB3C8),
    secondaryContainer = Color(0xFF26323F),
    onSecondaryContainer = Color(0xFFDCE6F0),
    background = Color(0xFF0B0D10),
    onBackground = Color(0xFFE6E8EB),
    surface = Color(0xFF14171C),
    onSurface = Color(0xFFE6E8EB),
    surfaceVariant = Color(0xFF1E232A),
    onSurfaceVariant = Color(0xFFA3ABB5),
    outline = Color(0xFF3A424C),
)

/** Uygulama her zaman koyu tema kullanır. */
@Composable
fun TetherMonitorTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkScheme, content = content)
}
