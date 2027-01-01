package com.midj.app.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.midj.app.data.AppFontScale
import com.midj.core.theme.AccentColorMath

/**
 * Motor unificado de color de acento (`AccentTheme`) para Pulsar (v1.3):
 *  - Animación suave entre acentos con `animateColorAsState(tween(450))`.
 *  - Garantía de contraste HSL sobre negro AMOLED `#000000`.
 *  - Tarjetas `#0F1215` y bordes `#1F2429` cuando Negro Puro AMOLED está activo.
 */
val DefaultAccentColor = Color(AccentColorMath.FALLBACK_ACCENT_ARGB)
val SettingsCardSurface = Color(0xFF0F1215)
val SettingsCardBorder = Color(0xFF1F2429)

val LocalAccentColor = compositionLocalOf { DefaultAccentColor }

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
fun PulsarTheme(
    accentArgb: Int = AccentColorMath.FALLBACK_ACCENT_ARGB,
    amoledPureBlack: Boolean = true,
    fontScale: AppFontScale = AppFontScale.NORMAL,
    content: @Composable () -> Unit,
) {
    val targetPrimary = Color(accentArgb)
    val targetSecondary = Color(AccentColorMath.deriveSecondaryArgb(accentArgb))
    val targetContainer = Color(AccentColorMath.deriveContainerArgb(accentArgb))
    val targetOnContainer = Color(AccentColorMath.deriveOnContainerArgb(accentArgb))
    val targetOnPrimary = Color(AccentColorMath.deriveOnPrimaryArgb(accentArgb))

    val animPrimary by animateColorAsState(targetPrimary, tween(450), label = "pulsarAccentPrimary")
    val animSecondary by animateColorAsState(targetSecondary, tween(450), label = "pulsarAccentSecondary")
    val animContainer by animateColorAsState(targetContainer, tween(450), label = "pulsarAccentContainer")
    val animOnContainer by animateColorAsState(targetOnContainer, tween(450), label = "pulsarAccentOnContainer")
    val animOnPrimary by animateColorAsState(targetOnPrimary, tween(450), label = "pulsarAccentOnPrimary")

    val bg = if (amoledPureBlack) Color(0xFF000000) else Color(0xFF0A0D12)
    val cardSurf = if (amoledPureBlack) SettingsCardSurface else Color(0xFF141920)
    val cardHigh = if (amoledPureBlack) Color(0xFF14191F) else Color(0xFF1A2029)
    val cardHighest = if (amoledPureBlack) Color(0xFF1B222B) else Color(0xFF222A36)
    val borderSubtle = if (amoledPureBlack) SettingsCardBorder else Color(0xFF29313D)

    val scheme = darkColorScheme(
        primary = animPrimary,
        onPrimary = animOnPrimary,
        primaryContainer = animContainer,
        onPrimaryContainer = animOnContainer,
        secondary = animSecondary,
        onSecondary = Color(0xFF041318),
        secondaryContainer = animContainer,
        onSecondaryContainer = animOnContainer,
        tertiary = Color(0xFFFFBE73),
        background = bg,
        onBackground = Color(0xFFF3F6FA),
        surface = bg,
        onSurface = Color(0xFFF3F6FA),
        surfaceVariant = Color(0xFF141A22),
        onSurfaceVariant = Color(0xFFB3BCCB),
        surfaceContainer = cardSurf,
        surfaceContainerHigh = cardHigh,
        surfaceContainerHighest = cardHighest,
        outline = Color(0xFF3A4454),
        outlineVariant = borderSubtle,
        error = Color(0xFFFF6E6E),
    )

    CompositionLocalProvider(LocalAccentColor provides animPrimary) {
        MaterialTheme(
            colorScheme = scheme,
            typography = scaledTypography(fontScale),
            content = content,
        )
    }
}

/** Alias de compatibilidad para llamadas existentes a `MiDjTheme`. */
@Composable
fun MiDjTheme(
    accentArgb: Int = AccentColorMath.FALLBACK_ACCENT_ARGB,
    amoledPureBlack: Boolean = true,
    fontScale: AppFontScale = AppFontScale.NORMAL,
    content: @Composable () -> Unit,
) = PulsarTheme(
    accentArgb = accentArgb,
    amoledPureBlack = amoledPureBlack,
    fontScale = fontScale,
    content = content,
)
