package com.midj.core.theme

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modos de color de acento unificado para Pulsar (v1.3).
 * Por defecto usa Dinámico (extraído de la carátula con garantía de contraste HSL sobre AMOLED).
 */
enum class AccentMode(
    val id: String,
    val labelEs: String,
    val labelEn: String,
    val fixedArgb: Int?,
) {
    DYNAMIC("dynamic", "Dinámico (Carátula)", "Dynamic (Artwork)", null),
    NEON_GREEN("neon_green", "Verde Neón", "Neon Green", 0xFF22E568.toInt()),
    CORAL("coral", "Coral", "Coral", 0xFFFF5A5F.toInt()),
    CYAN("cyan", "Cian", "Cyan", 0xFF00E5FF.toInt()),
    AMBER("amber", "Ámbar", "Amber", 0xFFFFB300.toInt());

    companion object {
        fun fromId(raw: String?): AccentMode =
            entries.firstOrNull { it.id == raw } ?: DYNAMIC
    }
}

/**
 * Motor puro de color HSL y contraste garantizado sobre fondo negro AMOLED (#000000 / #050507).
 * Sin dependencias de Android para permitir pruebas unitarias exactas en `:core:test`.
 */
object AccentColorMath {

    const val FALLBACK_ACCENT_ARGB: Int = 0xFF22E568.toInt()
    const val MIN_LIGHTNESS: Float = 0.55f
    const val MAX_LIGHTNESS: Float = 0.78f
    const val MIN_SATURATION: Float = 0.55f
    const val MAX_SATURATION: Float = 0.88f

    /** Convierte ARGB (0xAARRGGBB) a HSL: [hue 0..360, sat 0..1, light 0..1]. */
    fun rgbToHsl(argb: Int): FloatArray {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f

        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val l = (maxC + minC) / 2f

        val s = if (delta == 0f) {
            0f
        } else {
            delta / (1f - abs(2f * l - 1f))
        }.coerceIn(0f, 1f)

        val h = when {
            delta == 0f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        return floatArrayOf(h, s, l.coerceIn(0f, 1f))
    }

    /** Convierte HSL ([hue 0..360], [sat 0..1], [light 0..1]) a ARGB opaco 0xFFRRGGBB. */
    fun hslToRgb(hue: Float, sat: Float, light: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = sat.coerceIn(0f, 1f)
        val l = light.coerceIn(0f, 1f)

        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f

        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }

        val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Garantiza alto contraste AMOLED:
     *  - Si el color es acromático (negro puro, blanco o gris plano con S < 0.08),
     *    devuelve [fallbackArgb] para evitar un acento apagado.
     *  - En caso contrario fuerza luminosidad `L >= 0.55f` (máximo 0.78f para no quemar el tono)
     *    y saturación equilibrada `S in 0.55f..0.88f`.
     */
    fun ensureAmoledContrast(
        argb: Int,
        fallbackArgb: Int = FALLBACK_ACCENT_ARGB,
    ): Int {
        val hsl = rgbToHsl(argb)
        if (hsl[1] < 0.08f) {
            return fallbackArgb
        }
        val adjS = hsl[1].coerceIn(MIN_SATURATION, MAX_SATURATION)
        val adjL = hsl[2].coerceIn(MIN_LIGHTNESS, MAX_LIGHTNESS)
        return hslToRgb(hsl[0], adjS, adjL)
    }

    /** Resuelve el ARGB final según el modo seleccionado y el color opcional extraído de la carátula. */
    fun resolveAccentArgb(mode: AccentMode, artworkRawArgb: Int?): Int {
        mode.fixedArgb?.let { return it }
        return if (artworkRawArgb != null) ensureAmoledContrast(artworkRawArgb)
        else FALLBACK_ACCENT_ARGB
    }

    /** Color secundario armónico (+28° en matiz) para degradados sutiles coherentes con el acento. */
    fun deriveSecondaryArgb(primaryArgb: Int): Int {
        val hsl = rgbToHsl(primaryArgb)
        return hslToRgb((hsl[0] + 28f) % 360f, hsl[1].coerceIn(0.55f, 0.85f), hsl[2].coerceIn(0.56f, 0.74f))
    }

    /** Tinte profundo para `primaryContainer` sobre fondo AMOLED. */
    fun deriveContainerArgb(primaryArgb: Int): Int {
        val hsl = rgbToHsl(primaryArgb)
        return hslToRgb(hsl[0], hsl[1].coerceIn(0.45f, 0.72f), 0.17f)
    }

    /** Tinte claro legible para `onPrimaryContainer`. */
    fun deriveOnContainerArgb(primaryArgb: Int): Int {
        val hsl = rgbToHsl(primaryArgb)
        return hslToRgb(hsl[0], hsl[1].coerceIn(0.55f, 0.85f), 0.88f)
    }

    /** Color de texto/ícono sobre el botón relleno con `primary` (oscuro sobre acentos luminosos). */
    fun deriveOnPrimaryArgb(primaryArgb: Int): Int {
        val r = ((primaryArgb ushr 16) and 0xFF) / 255f
        val g = ((primaryArgb ushr 8) and 0xFF) / 255f
        val b = (primaryArgb and 0xFF) / 255f
        val luma = 0.299f * r + 0.587f * g + 0.114f * b
        return if (luma >= 0.42f) 0xFF04120A.toInt() else 0xFFFFFFFF.toInt()
    }
}
