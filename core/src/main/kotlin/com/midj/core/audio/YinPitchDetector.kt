package com.midj.core.audio

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Resultado de un frame de detección vocal YIN. */
data class PitchDetectionResult(
    /** Frecuencia fundamental estimada en Hz (`null` si hay silencio o señal no periódica). */
    val frequencyHz: Float?,
    /** Nombre musical de la nota más cercana (ej. `"A4"`, `"C4"`, `"G#3"`), o `null` en silencio. */
    val noteName: String?,
    /** Número MIDI entero más cercano (ej. A4 = 69), o `null` en silencio. */
    val midiNote: Int?,
    /** Número MIDI continuo para graficar la curva de tono en tiempo real. */
    val continuousMidi: Float?,
    /** Desviación en cents respecto a la nota más próxima (`-50..+50`). */
    val centsOffset: Float,
    /** Porcentaje de afinación/estabilidad (`0..100`), o `null` en silencio. */
    val tuningAccuracyPercent: Int?,
    /** Nivel RMS normalizado (`0f..1f`) para el VU meter. */
    val rms: Float,
    /** Confianza de periodicidad YIN (`0f..1f`, derivada de `1 - CMNDF(tau)`). */
    val confidence: Float = 0f,
)

/** Alias semántico para el comparador armónico v1.4. */
typealias YinPitchResult = PitchDetectionResult

/**
 * Detector de frecuencia fundamental (F0) por algoritmo YIN (de Cheveigné & Kawahara, 2002)
 * optimizado para voz humana (`75 Hz – 1000 Hz`) en Kotlin puro sin dependencias Android.
 */
object YinPitchDetector {

    const val DEFAULT_SAMPLE_RATE = 16_000
    const val MIN_VOCAL_HZ = 75f
    const val MAX_VOCAL_HZ = 1000f
    private const val YIN_THRESHOLD = 0.15f
    private const val YIN_FALLBACK_MAX = 0.28f

    private val NOTE_NAMES = arrayOf(
        "C", "C#", "D", "D#", "E", "F",
        "F#", "G", "G#", "A", "A#", "B",
    )

    /**
     * Analiza un buffer PCM 16-bit mono y devuelve F0, nota musical, desviación en cents,
     * porcentaje de afinación y nivel RMS.
     *
     * @param samples Muestras PCM 16-bit (recomendado >= 1024 muestras a 16 kHz).
     * @param sampleRate Frecuencia de muestreo (por defecto 16,000 Hz).
     * @param sensitivityPercent Sensibilidad del micrófono (`0..100`). Mayor valor baja el umbral de ruido.
     */
    fun detect(
        samples: ShortArray,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        sensitivityPercent: Int = 65,
    ): PitchDetectionResult {
        if (samples.size < 64) {
            return silentResult(0f)
        }
        val floats = FloatArray(samples.size)
        var sumSq = 0.0
        for (i in samples.indices) {
            val v = samples[i] / 32768f
            floats[i] = v
            sumSq += (v * v).toDouble()
        }
        val rawRms = sqrt(sumSq / samples.size).toFloat()
        return detectFloat(floats, rawRms, sampleRate, sensitivityPercent)
    }

    /** Variante directa para muestras `Float` normalizadas en `[-1f, 1f]` (útil en pruebas unitarias). */
    fun detectFloat(
        samples: FloatArray,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        sensitivityPercent: Int = 65,
    ): PitchDetectionResult {
        if (samples.size < 64) return silentResult(0f)
        var sumSq = 0.0
        for (v in samples) sumSq += (v * v).toDouble()
        val rawRms = sqrt(sumSq / samples.size).toFloat()
        return detectFloat(samples, rawRms, sampleRate, sensitivityPercent)
    }

    private fun detectFloat(
        x: FloatArray,
        rawRms: Float,
        sampleRate: Int,
        sensitivityPercent: Int,
    ): PitchDetectionResult {
        val sens = sensitivityPercent.coerceIn(0, 100) / 100f
        // Ganancia visual del VU meter escalada por sensibilidad (0..1)
        val vuGain = 3.2f + sens * 7.0f
        val normalizedRms = (rawRms * vuGain).coerceIn(0f, 1f)

        // Compuerta de ruido controlada por sensibilidad:
        // sens = 1.0 -> umbral ~0.0025 (muy sensible), sens = 0.0 -> umbral ~0.065 (solo voz fuerte)
        val noiseGate = 0.0025f + (1f - sens) * (1f - sens) * 0.0625f
        if (rawRms < noiseGate) {
            return silentResult(normalizedRms)
        }

        val halfLen = x.size / 2
        val tauMin = (sampleRate / MAX_VOCAL_HZ).toInt().coerceAtLeast(2)
        val tauMax = (sampleRate / MIN_VOCAL_HZ).toInt().coerceAtMost(halfLen - 1)
        if (tauMax <= tauMin + 2) {
            return silentResult(normalizedRms)
        }

        // Paso 1 y 2: Función de diferencia d(tau) + normalización acumulada CMNDF d'(tau)
        val cmndf = FloatArray(tauMax + 1)
        cmndf[0] = 1f
        var runningSum = 0.0
        for (tau in 1..tauMax) {
            var diff = 0.0
            for (j in 0 until halfLen) {
                val delta = (x[j] - x[j + tau]).toDouble()
                diff += delta * delta
            }
            runningSum += diff
            cmndf[tau] = if (runningSum > 1e-12) {
                (diff * tau / runningSum).toFloat()
            } else {
                1f
            }
        }

        // Paso 3: Búsqueda del primer mínimo local por debajo del umbral YIN
        var tauEstimate = -1
        var t = tauMin
        while (t <= tauMax) {
            if (cmndf[t] < YIN_THRESHOLD) {
                while (t + 1 <= tauMax && cmndf[t + 1] < cmndf[t]) {
                    t++
                }
                tauEstimate = t
                break
            }
            t++
        }

        // Respaldo conservador: mínimo global si es suficientemente periódico (< YIN_FALLBACK_MAX)
        if (tauEstimate == -1) {
            var minVal = YIN_FALLBACK_MAX
            var minTau = -1
            for (tau in tauMin..tauMax) {
                if (cmndf[tau] < minVal) {
                    minVal = cmndf[tau]
                    minTau = tau
                }
            }
            tauEstimate = minTau
        }

        if (tauEstimate == -1) {
            return silentResult(normalizedRms)
        }

        // Paso 4: Interpolación parabólica para precisión sub-muestra
        val betterTau = parabolicInterpolation(cmndf, tauEstimate, tauMax)
        val freq = (sampleRate / betterTau).toFloat()
        if (!freq.isFinite() || freq < MIN_VOCAL_HZ || freq > MAX_VOCAL_HZ) {
            return silentResult(normalizedRms)
        }

        // Paso 5: Conversión a nota musical (A4 = 440 Hz = MIDI 69), cents, precisión y confianza
        val midiFloat = (69.0 + 12.0 * (ln(freq / 440.0) / ln(2.0))).toFloat()
        val nearestMidi = midiFloat.roundToInt()
        val cents = ((midiFloat - nearestMidi) * 100f).coerceIn(-50f, 50f)
        val accuracy = ((1f - abs(cents) / 50f) * 100f).roundToInt().coerceIn(0, 100)
        val confidence = (1f - cmndf[tauEstimate]).coerceIn(0f, 1f)

        return PitchDetectionResult(
            frequencyHz = freq,
            noteName = midiToNoteName(nearestMidi),
            midiNote = nearestMidi,
            continuousMidi = midiFloat,
            centsOffset = cents,
            tuningAccuracyPercent = accuracy,
            rms = normalizedRms,
            confidence = confidence,
        )
    }

    /** Convierte un número MIDI (ej. 69 -> `"A4"`, 60 -> `"C4"`) a nombre musical estándar. */
    fun midiToNoteName(midi: Int): String {
        val noteIdx = ((midi % 12) + 12) % 12
        val octave = (midi / 12) - 1
        return "${NOTE_NAMES[noteIdx]}$octave"
    }

    private fun parabolicInterpolation(cmndf: FloatArray, tau: Int, tauMax: Int): Double {
        if (tau <= 1 || tau >= tauMax) return tau.toDouble()
        val s0 = cmndf[tau - 1].toDouble()
        val s1 = cmndf[tau].toDouble()
        val s2 = cmndf[tau + 1].toDouble()
        val denom = 2.0 * (2.0 * s1 - s2 - s0)
        if (abs(denom) < 1e-12) return tau.toDouble()
        val delta = ((s2 - s0) / denom).coerceIn(-1.0, 1.0)
        return tau + delta
    }

    private fun silentResult(rms: Float) = PitchDetectionResult(
        frequencyHz = null,
        noteName = null,
        midiNote = null,
        continuousMidi = null,
        centsOffset = 0f,
        tuningAccuracyPercent = null,
        rms = rms,
        confidence = 0f,
    )
}
