package com.tvpulte.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkScheme = darkColorScheme(
    primary = Color(0xFF6E8CFF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF26365F),
    onPrimaryContainer = Color(0xFFD6E0FF),
    secondary = Color(0xFF38E1FF),
    onSecondary = Color(0xFF00323A),
    tertiary = Color(0xFFFF5252),
    onTertiary = Color.White,
    background = Color(0xFF0B0D12),
    onBackground = Color(0xFFE8ECF5),
    surface = Color(0xFF151A24),
    onSurface = Color(0xFFE8ECF5),
    surfaceVariant = Color(0xFF1D2433),
    onSurfaceVariant = Color(0xFFA7B0C4),
    outline = Color(0xFF39445E),
    error = Color(0xFFFF6B6B),
)

@Composable
fun TvPulteTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content,
    )
}
