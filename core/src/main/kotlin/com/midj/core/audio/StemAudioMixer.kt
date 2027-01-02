package com.midj.core.audio

import kotlin.math.abs
import kotlin.math.tanh

/** Presets rápidos de mezcla de stems en Modo Karaoke IA (Pulsar v1.6.3). */
enum class StemMixPreset(
    val id: String,
    val labelEs: String,
    val vocalGain: Float,
    val instrumentalGain: Float,
) {
    KARAOKE("karaoke", "Karaoke", vocalGain = 0f, instrumentalGain = 1f),
    GUIDE_ACOUSTIC("guide", "Guía / Acústico", vocalGain = 0.20f, instrumentalGain = 1f),
    VOCALS_ONLY("vocals_only", "Solo Voz", vocalGain = 1f, instrumentalGain = 0f),
    ORIGINAL("original", "Original", vocalGain = 1f, instrumentalGain = 1f);

    fun matches(vocal: Float, instrumental: Float, tolerance: Float = 0.025f): Boolean =
        abs(vocal - vocalGain) <= tolerance && abs(instrumental - instrumentalGain) <= tolerance
}

/**
 * Mezclador puro en tiempo real para pistas separadas
 * (`instrumental * instrumentalGain + vocals * vocalGain`)
 * con protección suave anti-clipping dentro de `[-1.0f, 1.0f]`.
 */
object StemAudioMixer {

    private const val SOFT_LIMIT_THRESHOLD = 0.92f
    private const val SOFT_LIMIT_HEADROOM = 1.0f - SOFT_LIMIT_THRESHOLD

    /**
     * Mezcla una muestra de fondo instrumental escalada por [instrumentalGain] (`0f..1f`)
     * y una muestra vocal escalada por [vocalGain] (`0f..1f`).
     *  - `vocalGain == 0f` apaga completamente la voz original.
     *  - `instrumentalGain == 0f` deja solo la voz aislada (modo «Solo Voz»).
     *  - Por encima de `0.92f` aplica limitación suave (`tanh`) y clamp estricto a `[-1.0f, 1.0f]`
     *    para evitar recorte digital o wrap-around.
     */
    fun mixSample(
        instrumental: Float,
        vocals: Float,
        vocalGain: Float,
        instrumentalGain: Float = 1f,
    ): Float {
        val vg = vocalGain.coerceIn(0f, 1f)
        val ig = instrumentalGain.coerceIn(0f, 1f)
        val raw = when {
            ig <= 1e-5f && vg <= 1e-5f -> 0f
            ig <= 1e-5f -> vocals * vg
            vg <= 1e-5f -> instrumental * ig
            else -> instrumental * ig + vocals * vg
        }
        if (!raw.isFinite()) return 0f
        return softClip(raw)
    }

    /** Mezcla dos bloques PCM normalizados (`[-1f, 1f]`) muestra a muestra en [out]. */
    fun mixBuffers(
        instrumental: FloatArray,
        vocals: FloatArray,
        vocalGain: Float,
        instrumentalGain: Float = 1f,
        out: FloatArray = FloatArray(minOf(instrumental.size, vocals.size)),
    ): FloatArray {
        val n = minOf(instrumental.size, vocals.size, out.size)
        val vg = vocalGain.coerceIn(0f, 1f)
        val ig = instrumentalGain.coerceIn(0f, 1f)
        for (i in 0 until n) {
            out[i] = mixSample(instrumental[i], vocals[i], vocalGain = vg, instrumentalGain = ig)
        }
        return out
    }

    /** Limitador suave anti-clipping: transparente bajo `0.92`, compresión `tanh` hasta `1.0`. */
    fun softClip(x: Float): Float {
        val ax = abs(x)
        if (ax <= SOFT_LIMIT_THRESHOLD) return x
        val excess = (ax - SOFT_LIMIT_THRESHOLD) / SOFT_LIMIT_HEADROOM
        val shaped = SOFT_LIMIT_THRESHOLD + SOFT_LIMIT_HEADROOM * tanh(excess.toDouble()).toFloat()
        return (if (x < 0f) -shaped else shaped).coerceIn(-1.0f, 1.0f)
    }
}
