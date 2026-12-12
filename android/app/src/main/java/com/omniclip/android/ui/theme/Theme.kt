package com.omniclip.android.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val OledBlack = Color(0xFF000000)
val OledSurface = Color(0xFF0B0B0E)
val OledSurfaceElevated = Color(0xFF141419)
val OledBorder = Color(0xFF23232B)
val AccentCyan = Color(0xFF22D3EE)
val StatusGreen = Color(0xFF10B981)
val StatusAmber = Color(0xFFF59E0B)
val StatusRed = Color(0xFFEF4444)
val TextPrimary = Color(0xFFF4F4F5)
val TextSecondary = Color(0xFFA1A1AA)

private val OledColorScheme = darkColorScheme(
    primary = AccentCyan,
    onPrimary = OledBlack,
    secondary = StatusGreen,
    onSecondary = OledBlack,
    background = OledBlack,
    onBackground = TextPrimary,
    surface = OledSurface,
    onSurface = TextPrimary,
    surfaceVariant = OledSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = OledBorder,
    error = StatusRed,
    onError = OledBlack
)

@Composable
fun OmniClipTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OledColorScheme,
        content = content
    )
}
