package com.midj.core.audio

import com.midj.core.lyrics.LrcLine
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Calculadora de **Barrido Elástico** guiado por actividad vocal (VAD) de la canción:
 *  - Con voz activa (`vocalActivity -> 1f`), acelera el barrido hasta `1.35x`.
 *  - En micro-pausas (`vocalActivity -> 0f`), frena suavemente hasta `0.60x`.
 *  - Garantiza estrictamente:
 *      1. Monotonicidad creciente dentro de la misma línea (`next >= prev`).
 *      2. Acotación estricta en `0f..1f`.
 *      3. Convergencia exacta a `1.0f` al terminar la línea `.lrc` (cero desincronización acumulada).
 */
class ElasticSweepCalculator {

    companion object {
        const val MIN_SPEED_MULTIPLIER = 0.60f
        const val MAX_SPEED_MULTIPLIER = 1.35f
        private const val MAX_DRIFT_AT_START = 0.16f
    }

    private var lastLineIndex: Int = -2
    private var lastPositionMs: Long = -1L
    private var lastBaseFraction: Float = 0f
    private var elasticProgress: Float = 0f

    fun reset() {
        lastLineIndex = -2
        lastPositionMs = -1L
        lastBaseFraction = 0f
        elasticProgress = 0f
    }

    /**
     * Calcula el nuevo progreso elástico (`0f..1f`) para el verso actual.
     *
     * @param lineIndex Índice de la línea activa en el LRC.
     * @param baseFraction Fracción lineal/por-palabra calculada por `KaraokeTimeline` (`0f..1f`).
     * @param positionMs Posición actual de reproducción (ms).
     * @param lineDurationMs Duración estimada de la línea actual (ms).
     * @param vocalActivity Actividad vocal instantánea de la canción (`0f..1f`).
     * @param enabled Si es `false`, devuelve directamente [baseFraction] acotado en `0f..1f`.
     */
    fun update(
        lineIndex: Int,
        baseFraction: Float,
        positionMs: Long,
        lineDurationMs: Long,
        vocalActivity: Float,
        enabled: Boolean = true,
    ): Float {
        val linear = baseFraction.coerceIn(0f, 1f)
        if (!enabled || lineIndex < 0) {
            lastLineIndex = lineIndex
            lastPositionMs = positionMs
            lastBaseFraction = linear
            elasticProgress = linear
            return linear
        }

        // Reinicio limpio al cambiar de línea o ante un salto (seek) hacia atrás o grande hacia adelante
        val dtMs = positionMs - lastPositionMs
        val isReset = lineIndex != lastLineIndex ||
            lastPositionMs < 0L ||
            dtMs < 0L ||
            dtMs > 600L ||
            linear + 0.04f < lastBaseFraction

        if (isReset) {
            lastLineIndex = lineIndex
            lastPositionMs = positionMs
            lastBaseFraction = linear
            elasticProgress = linear
            return linear
        }

        if (linear >= 0.995f) {
            lastPositionMs = positionMs
            lastBaseFraction = linear
            elasticProgress = 1f
            return 1f
        }

        val safeDur = lineDurationMs.coerceAtLeast(150L)
        val vad = vocalActivity.coerceIn(0f, 1f)
        val speed = MIN_SPEED_MULTIPLIER + vad * (MAX_SPEED_MULTIPLIER - MIN_SPEED_MULTIPLIER)
        val rawStep = (dtMs.toFloat() / safeDur.toFloat()).coerceAtLeast(0f) * speed

        // Envolvente elástica que permite respirar en el cuerpo de la frase y converge a 1.0 al final
        val maxDrift = MAX_DRIFT_AT_START * (1f - linear)
        val lo = (linear - maxDrift).coerceIn(0f, 1f)
        val hi = (linear + maxDrift).coerceIn(0f, 1f)

        val candidate = (elasticProgress + rawStep).coerceIn(lo, hi)
        // Garantía absoluta de monotonicidad creciente y acotación en 0..1
        elasticProgress = maxOf(elasticProgress, candidate).coerceIn(0f, 1f)
        lastPositionMs = positionMs
        lastBaseFraction = linear
        return elasticProgress
    }
}

/** Sugerencia opcional de ajuste de sincronía LRC detectada por correlación cruzada. */
data class AutoSyncSuggestion(
    /** Ajuste relativo sugerido en ms (ej. `+500L` o `-400L`, múltiplos de `100 ms`). */
    val suggestedDeltaMs: Long,
    /** Confianza de la correlación (`0f..1f`). */
    val confidence: Float,
)

/**
 * Estimador ligero de auto-sincronía por correlación cruzada (`±2500 ms` en pasos de `100 ms`):
 *  - Acumula muestras `(positionMs, vocalActivity)` durante reproducción con letra sincronizada.
 *  - Tras `10 segundos` de audio válido, compara la actividad vocal real contra el calendario LRC
 *    (aplicando el `currentOffsetMs`) y sugiere un ajuste solo si `|delta| >= 300 ms` con alta confianza.
 */
class AutoSyncEstimator {

    companion object {
        const val MIN_ACCUMULATION_MS = 10_000L
        const val STEP_MS = 100L
        const val MAX_LAG_STEPS = 25 // ±2500 ms
        const val MIN_SUGGESTED_OFFSET_MS = 300L
        private const val MIN_SAMPLES = 90
        private const val MAX_SAMPLES = 400
    }

    private data class VadSample(val posMs: Long, val vad: Float)

    private val samples = ArrayList<VadSample>(200)
    private var lastSamplePosMs: Long = Long.MIN_VALUE
    private var lastTrackId: Long = -1L
    private var lastOffsetMs: Long = 0L
    private var accumulatedPlaybackMs: Long = 0L
    private var cachedSuggestion: AutoSyncSuggestion? = null

    fun reset() {
        samples.clear()
        lastSamplePosMs = Long.MIN_VALUE
        accumulatedPlaybackMs = 0L
        cachedSuggestion = null
    }

    /**
     * Registra una muestra de actividad vocal durante reproducción normal y devuelve una
     * [AutoSyncSuggestion] si tras >= 10 s existe un desfase claro (`>= 300 ms`).
     */
    fun observe(
        trackId: Long,
        positionMs: Long,
        vocalActivity: Float,
        lines: List<LrcLine>,
        currentOffsetMs: Long,
        trackDurationMs: Long,
    ): AutoSyncSuggestion? {
        if (trackId != lastTrackId || currentOffsetMs != lastOffsetMs) {
            lastTrackId = trackId
            lastOffsetMs = currentOffsetMs
            reset()
        }
        if (lines.size < 4 || positionMs < 0L) return null

        // Muestrear cada ~100 ms durante avance normal (ignorar pausas o seeks bruscos)
        if (lastSamplePosMs != Long.MIN_VALUE) {
            val delta = positionMs - lastSamplePosMs
            if (delta < 85L) return cachedSuggestion
            if (delta <= 500L) {
                accumulatedPlaybackMs += delta
            }
        }
        lastSamplePosMs = positionMs
        if (samples.size >= MAX_SAMPLES) {
            samples.removeAt(0)
        }
        samples.add(VadSample(positionMs, vocalActivity.coerceIn(0f, 1f)))

        if (accumulatedPlaybackMs < MIN_ACCUMULATION_MS || samples.size < MIN_SAMPLES) {
            return null
        }

        // Re-evaluar cada ~2 segundos (20 muestras) para mínimo costo de CPU
        if (samples.size % 20 != 0 && cachedSuggestion != null) {
            return cachedSuggestion
        }

        cachedSuggestion = estimateLag(lines, currentOffsetMs, trackDurationMs)
        return cachedSuggestion
    }

    private fun estimateLag(
        lines: List<LrcLine>,
        currentOffsetMs: Long,
        trackDurationMs: Long,
    ): AutoSyncSuggestion? {
        val n = samples.size
        var vadMean = 0.0
        for (s in samples) vadMean += s.vad
        vadMean /= n

        var vadVar = 0.0
        for (s in samples) {
            val d = s.vad - vadMean
            vadVar += d * d
        }
        // Si la señal de audio es plana (sin contraste voz/pausa), no sugerir nada
        if (vadVar < 0.35) return null
        val vadStd = sqrt(vadVar)

        var bestLagSteps = 0
        var bestCorr = -1.0
        var zeroLagCorr = 0.0

        for (lag in -MAX_LAG_STEPS..MAX_LAG_STEPS) {
            val lagMs = lag * STEP_MS
            // Correlación entre vocalActivity(t) y lrcExpected(t + currentOffsetMs + lagMs)
            var expMean = 0.0
            val expVals = FloatArray(n) { i ->
                val expected = expectedLyricActivity(
                    effectiveMs = samples[i].posMs + currentOffsetMs + lagMs,
                    lines = lines,
                    trackDurationMs = trackDurationMs,
                )
                expMean += expected
                expected
            }
            expMean /= n

            var num = 0.0
            var expVar = 0.0
            for (i in 0 until n) {
                val de = expVals[i] - expMean
                num += (samples[i].vad - vadMean) * de
                expVar += de * de
            }
            val corr = if (expVar > 0.25) num / (vadStd * sqrt(expVar)) else 0.0
            if (lag == 0) zeroLagCorr = corr
            if (corr > bestCorr) {
                bestCorr = corr
                bestLagSteps = lag
            }
        }

        val deltaMs = (bestLagSteps * STEP_MS).toDouble().roundToLong()
        val improvement = bestCorr - zeroLagCorr
        return if (abs(deltaMs) >= MIN_SUGGESTED_OFFSET_MS && bestCorr >= 0.30 && improvement >= 0.09) {
            AutoSyncSuggestion(
                suggestedDeltaMs = deltaMs,
                confidence = bestCorr.toFloat().coerceIn(0f, 1f),
            )
        } else {
            null
        }
    }

    private fun expectedLyricActivity(
        effectiveMs: Long,
        lines: List<LrcLine>,
        trackDurationMs: Long,
    ): Float {
        if (lines.isEmpty() || effectiveMs < lines.first().timeMs) return 0f
        var lo = 0
        var hi = lines.lastIndex
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= effectiveMs) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx < 0) return 0f
        val line = lines[idx]
        if (line.text.isBlank()) return 0f
        val nextStart = lines.getOrNull(idx + 1)?.timeMs ?: trackDurationMs.coerceAtLeast(line.timeMs + 4000L)
        val elapsed = effectiveMs - line.timeMs
        // Si la línea dura > 5.5 s, asumimos canto activo principalmente en los primeros ~4.5 s
        val activeWindow = (nextStart - line.timeMs).coerceIn(500L, 4800L)
        return if (elapsed in 0L..activeWindow) 1f else 0f
    }
}
