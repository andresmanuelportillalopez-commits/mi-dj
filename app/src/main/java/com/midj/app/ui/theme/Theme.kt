package com.midj.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val Accent = Color(0xFF20E0AE)

// Tema oscuro AMOLED de alto contraste (Fase 6 — v1.0).
private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00241A),
    primaryContainer = Color(0xFF0C4A3A),
    onPrimaryContainer = Color(0xFFC8FBE9),
    secondary = Color(0xFF8AB4F8),
    onSecondary = Color(0xFF0B1E3A),
    secondaryContainer = Color(0xFF1F2D42),
    onSecondaryContainer = Color(0xFFDCE7FF),
    tertiary = Color(0xFFFFBE73),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF2F4F8),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFF2F4F8),
    surfaceVariant = Color(0xFF1A1D26),
    onSurfaceVariant = Color(0xFFB8BECB),
    surfaceContainer = Color(0xFF101218),
    surfaceContainerHigh = Color(0xFF171A22),
    surfaceContainerHighest = Color(0xFF20242F),
    outline = Color(0xFF454B5C),
    outlineVariant = Color(0xFF282C38),
    error = Color(0xFFFF6E6E),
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
