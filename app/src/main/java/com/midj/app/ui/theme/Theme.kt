package com.midj.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.midj.app.data.AppFontScale

val Accent = Color(0xFF20E0AE)
val AccentCyan = Color(0xFF38D9F5)

// Tema oscuro AMOLED puro (#000000) con superficies #0D1117 / #11161D y acentos esmeralda/cian (v1.1).
private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00241A),
    primaryContainer = Color(0xFF0B3F33),
    onPrimaryContainer = Color(0xFFCCFDF0),
    secondary = AccentCyan,
    onSecondary = Color(0xFF032029),
    secondaryContainer = Color(0xFF122A36),
    onSecondaryContainer = Color(0xFFD2F4FF),
    tertiary = Color(0xFFFFBE73),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF3F6FA),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFF3F6FA),
    surfaceVariant = Color(0xFF141A22),
    onSurfaceVariant = Color(0xFFB3BCCB),
    surfaceContainer = Color(0xFF0D1117),
    surfaceContainerHigh = Color(0xFF11161D),
    surfaceContainerHighest = Color(0xFF19202A),
    outline = Color(0xFF3A4454),
    outlineVariant = Color(0xFF222A36),
    error = Color(0xFFFF6E6E),
)

private fun scaledTypography(scale: AppFontScale): Typography {
    val m = scale.multiplier
    return Typography(
        titleLarge = TextStyle(fontSize = (21f * m).sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = (17f * m).sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = (15.5f * m).sp),
        bodyMedium = TextStyle(fontSize = (14f * m).sp),
        bodySmall = TextStyle(fontSize = (12.5f * m).sp),
        labelLarge = TextStyle(fontSize = (15f * m).sp, fontWeight = FontWeight.SemiBold),
        labelMedium = TextStyle(fontSize = (13f * m).sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = (11.5f * m).sp, fontWeight = FontWeight.Medium),
    )
}

@Composable
fun MiDjTheme(
    fontScale: AppFontScale = AppFontScale.NORMAL,
    content: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = colors, typography = scaledTypography(fontScale), content = content)
}
