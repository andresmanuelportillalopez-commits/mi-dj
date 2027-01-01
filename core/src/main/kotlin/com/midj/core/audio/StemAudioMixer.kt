package com.midj.core.audio

import kotlin.math.abs
import kotlin.math.tanh

/**
 * Mezclador puro en tiempo real para pistas separadas (`instrumental + vocals * vocalGain`)
 * con protección suave anti-clipping dentro de `[-1.0f, 1.0f]`.
 */
object StemAudioMixer {

    private const val SOFT_LIMIT_THRESHOLD = 0.92f
    private const val SOFT_LIMIT_HEADROOM = 1.0f - SOFT_LIMIT_THRESHOLD

    /**
     * Mezcla una muestra de fondo instrumental y una muestra vocal escalada por [vocalGain] (`0f..1f`).
     *  - `vocalGain == 0f` apaga completamente la voz original (devuelve solo el instrumental limpio).
     *  - Por encima de `0.92f` aplica limitación suave (`tanh`) y clamp estricto a `[-1.0f, 1.0f]`
     *    para evitar recorte digital o wrap-around.
     */
    fun mixSample(instrumental: Float, vocals: Float, vocalGain: Float): Float {
        val g = vocalGain.coerceIn(0f, 1f)
        val raw = if (g <= 1e-5f) instrumental else (instrumental + vocals * g)
        if (!raw.isFinite()) return 0f
        return softClip(raw)
    }

    /** Mezcla dos bloques PCM normalizados (`[-1f, 1f]`) muestra a muestra en [out]. */
    fun mixBuffers(
        instrumental: FloatArray,
        vocals: FloatArray,
        vocalGain: Float,
        out: FloatArray = FloatArray(minOf(instrumental.size, vocals.size)),
    ): FloatArray {
        val n = minOf(instrumental.size, vocals.size, out.size)
        val g = vocalGain.coerceIn(0f, 1f)
        for (i in 0 until n) {
            out[i] = mixSample(instrumental[i], vocals[i], g)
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
