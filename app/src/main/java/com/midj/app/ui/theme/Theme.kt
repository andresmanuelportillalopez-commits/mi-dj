package com.midj.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Accent = Color(0xFF1ED2A4)

private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00241A),
    primaryContainer = Color(0xFF0F4D3D),
    onPrimaryContainer = Color(0xFFB9F5E2),
    secondary = Color(0xFF8AB4F8),
    onSecondary = Color(0xFF0B1E3A),
    secondaryContainer = Color(0xFF263449),
    onSecondaryContainer = Color(0xFFD6E3FF),
    tertiary = Color(0xFFFFB86B),
    background = Color(0xFF0E0F13),
    onBackground = Color(0xFFE6E7EB),
    surface = Color(0xFF0E0F13),
    onSurface = Color(0xFFE6E7EB),
    surfaceVariant = Color(0xFF1F2129),
    onSurfaceVariant = Color(0xFFA9ADB8),
    surfaceContainer = Color(0xFF16181E),
    surfaceContainerHigh = Color(0xFF1C1F26),
    surfaceContainerHighest = Color(0xFF242730),
    outline = Color(0xFF3A3E49),
    error = Color(0xFFFF6B6B),
)

private val type = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 17.sp),
    bodyMedium = TextStyle(fontSize = 15.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
)

@Composable
fun MiDjTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = type, content = content)
}
