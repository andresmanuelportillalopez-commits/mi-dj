package com.midj.core.lyrics

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Estado calculado en tiempo real para Modo Lectura y Modo Estudio Pro:
 *  - Progreso exacto de la frase actual (`elapsedMs`, `remainingMs`, `phraseFraction`)
 *  - Barrido horizontal de texto (`sweepFraction`, usando timestamps por palabra si existen)
 *  - Contador `nextEntryInMs` (tiempo hasta el próximo verso)
 *  - Contador `vocalPauseMs` (silencio instrumental actual o próximo > 4000 ms, o 0 si no hay)
 *  - Indicador `showLeadInDots` y `leadInProgress` (`0f..1f`) para animar `• • •` en silencios > 4000 ms
 *  - Marcadores `pauseMarkersMs` para intervalos > 6000 ms sobre la línea de tiempo con onda.
 */
data class KaraokeTimelineState(
    val activeIndex: Int,
    val effectivePositionMs: Long,
    val phraseElapsedMs: Long,
    val phraseRemainingMs: Long,
    val phraseFraction: Float,
    val sweepFraction: Float,
    val nextEntryInMs: Long,
    val vocalPauseMs: Long,
    val showLeadInDots: Boolean,
    val leadInProgress: Float,
    val pauseMarkersMs: List<Long>,
    /** Duración estimada real de canto para la frase activa (ritmo silábico, ms). */
    val singingDurationMs: Long = 0L,
)

object KaraokeTimeline {

    const val LONG_PAUSE_THRESHOLD_MS = 4_000L
    const val WAVEFORM_PAUSE_MARKER_MS = 6_000L
    const val SYLLABIC_CHARS_PER_SECOND = 12.5
    const val MIN_SINGING_DURATION_MS = 900L
    const val MAX_LINE_WINDOW_RATIO = 0.92
    private val MULTI_SPACE = Regex("""\s+""")

    /** Calcula todos los indicadores de sincronía y pausas vocales para un instante dado. */
    fun compute(
        lines: List<LrcLine>,
        positionMs: Long,
        trackDurationMs: Long,
        offsetMs: Long = 0L,
    ): KaraokeTimelineState {
        val effectivePos = (positionMs + offsetMs).coerceAtLeast(0L)
        if (lines.isEmpty()) {
            return KaraokeTimelineState(
                activeIndex = -1,
                effectivePositionMs = effectivePos,
                phraseElapsedMs = 0L,
                phraseRemainingMs = 0L,
                phraseFraction = 0f,
                sweepFraction = 0f,
                nextEntryInMs = 0L,
                vocalPauseMs = 0L,
                showLeadInDots = false,
                leadInProgress = 0f,
                pauseMarkersMs = emptyList(),
                singingDurationMs = 0L,
            )
        }

        val activeIdx = LrcParser.findActiveLineIndex(lines, effectivePos)
        val firstSungIdx = lines.indexOfFirst { it.text.isNotBlank() }

        // Marcadores de pausa instrumental (> 6000 ms) para la línea de tiempo con onda
        val pauseMarkers = findPauseMarkers(lines)

        // 1. Antes del primer verso
        if (activeIdx < 0) {
            val firstTargetMs = if (firstSungIdx >= 0) lines[firstSungIdx].timeMs else lines.first().timeMs
            val waitMs = (firstTargetMs - effectivePos).coerceAtLeast(0L)
            val totalIntro = firstTargetMs.coerceAtLeast(1L)
            val showDots = firstTargetMs >= LONG_PAUSE_THRESHOLD_MS || waitMs > 0L
            val leadInProg = if (waitMs <= 0L) 1f else {
                val window = minOf(totalIntro, LONG_PAUSE_THRESHOLD_MS)
                ((window - waitMs).toFloat() / window.toFloat()).coerceIn(0f, 1f)
            }
            val vocalPause = if (firstTargetMs > LONG_PAUSE_THRESHOLD_MS) waitMs
            else findNextUpcomingPauseMs(lines, effectivePos)
            return KaraokeTimelineState(
                activeIndex = -1,
                effectivePositionMs = effectivePos,
                phraseElapsedMs = effectivePos.coerceAtMost(firstTargetMs),
                phraseRemainingMs = waitMs,
                phraseFraction = (effectivePos.toFloat() / totalIntro.toFloat()).coerceIn(0f, 1f),
                sweepFraction = 0f,
                nextEntryInMs = waitMs,
                vocalPauseMs = vocalPause,
                showLeadInDots = showDots,
                leadInProgress = leadInProg,
                pauseMarkersMs = pauseMarkers,
                singingDurationMs = 0L,
            )
        }

        val currentLine = lines[activeIdx]
        val nextLine = lines.getOrNull(activeIdx + 1)
        val fallbackEnd = maxOf(trackDurationMs, currentLine.timeMs + 4_000L)
        val lineEndMs = (nextLine?.timeMs ?: fallbackEnd).coerceAtLeast(currentLine.timeMs + 200L)
        val lineDurMs = (lineEndMs - currentLine.timeMs).coerceAtLeast(200L)
        val elapsedMs = (effectivePos - currentLine.timeMs).coerceIn(0L, lineDurMs)
        val remainingMs = (lineEndMs - effectivePos).coerceAtLeast(0L)
        val phraseFraction = (elapsedMs.toFloat() / lineDurMs.toFloat()).coerceIn(0f, 1f)

        // Siguiente entrada: tiempo restante hasta el siguiente verso cantado (no vacío)
        val nextSungLine = findNextSungLine(lines, activeIdx + 1)
        val nextEntryInMs = if (nextSungLine != null) {
            (nextSungLine.timeMs - effectivePos).coerceAtLeast(0L)
        } else 0L

        // Detección de pausa vocal larga (> 4000 ms):
        //  - Caso A: línea explícitamente vacía (marca de pausa instrumental en el .lrc)
        //  - Caso B: intervalo muy largo (> 9000 ms) donde ya pasaron al menos 5000 ms de canto
        val isBlankBreak = currentLine.text.isBlank() && lineDurMs > LONG_PAUSE_THRESHOLD_MS
        val isLongGapTail = currentLine.text.isNotBlank() &&
            nextLine != null &&
            lineDurMs > 9_000L &&
            elapsedMs >= 5_000L &&
            remainingMs > 0L

        val showDots = isBlankBreak || isLongGapTail
        val leadInProg = if (!showDots) 0f else {
            val window = if (isBlankBreak) minOf(lineDurMs, LONG_PAUSE_THRESHOLD_MS)
            else minOf(lineDurMs - 5_000L, LONG_PAUSE_THRESHOLD_MS)
            ((window - remainingMs).toFloat() / window.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
        }

        val vocalPauseMs = when {
            isBlankBreak -> remainingMs
            isLongGapTail -> remainingMs
            else -> findNextUpcomingPauseMs(lines, effectivePos)
        }

        val singingDurMs = if (currentLine.text.isBlank()) 0L
        else estimateSingingDurationMs(currentLine.text, lineDurMs)

        val sweepFraction = if (currentLine.text.isBlank()) 0f
        else computeSweepFraction(currentLine, lineEndMs, effectivePos)

        return KaraokeTimelineState(
            activeIndex = activeIdx,
            effectivePositionMs = effectivePos,
            phraseElapsedMs = elapsedMs,
            phraseRemainingMs = remainingMs,
            phraseFraction = phraseFraction,
            sweepFraction = sweepFraction,
            nextEntryInMs = nextEntryInMs,
            vocalPauseMs = vocalPauseMs,
            showLeadInDots = showDots,
            leadInProgress = leadInProg,
            pauseMarkersMs = pauseMarkers,
            singingDurationMs = singingDurMs,
        )
    }

    /**
     * Estima la duración real de canto (`singingDurationMs`) para una línea sin timestamps por palabra:
     *  - Ritmo silábico base ~12.5 caracteres/segundo sobre el texto limpio.
     *  - Mínimo `900 ms` (salvo que el hueco al siguiente verso sea aún más corto).
     *  - Nunca supera el `92 %` del tiempo disponible hasta el siguiente verso para asegurar que
     *    el verso llegue al 100 % iluminado antes de cambiar de línea.
     */
    fun estimateSingingDurationMs(rawText: String, availableGapMs: Long): Long {
        val clean = rawText.trim().replace(MULTI_SPACE, " ")
        val maxWindowMs = (availableGapMs.coerceAtLeast(200L) * MAX_LINE_WINDOW_RATIO)
            .toLong()
            .coerceAtLeast(150L)
        if (clean.isEmpty()) return maxWindowMs
        val rawEstMs = ((clean.length / SYLLABIC_CHARS_PER_SECOND) * 1_000.0).toLong()
        val withFloor = rawEstMs.coerceAtLeast(MIN_SINGING_DURATION_MS)
        return minOf(withFloor, maxWindowMs)
    }

    /**
     * Calcula el avance horizontal de barrido (`0f..1f`) para la línea activa.
     *  - Si el `.lrc` incluye timestamps por palabra (`<mm:ss.xx>`), respeta `[startMs, endMs]`
     *    exactos: si hay pausa intermedia entre palabras, el progreso se congela limpiamente al
     *    final de la palabra anterior hasta que inicia la siguiente.
     *  - Si solo tiene timestamp de línea, pinta sobre [estimateSingingDurationMs].
     */
    fun computeSweepFraction(line: LrcLine, lineEndMs: Long, effectivePosMs: Long): Float {
        if (line.words.size >= 2) {
            val timed = line.resolveTimedWords(lineEndMs)
            return computeTimedWordsSweepFraction(timed, effectivePosMs)
        }
        val availableGapMs = (lineEndMs - line.timeMs).coerceAtLeast(200L)
        val singingDurMs = estimateSingingDurationMs(line.text, availableGapMs).coerceAtLeast(150L)
        return ((effectivePosMs - line.timeMs).toFloat() / singingDurMs.toFloat()).coerceIn(0f, 1f)
    }

    /** Progreso individual (`0f..1f`) de una palabra exacta `[startMs, endMs]` en [effectivePosMs]. */
    fun computeWordFill(word: TimedWord, effectivePosMs: Long): Float {
        if (effectivePosMs < word.startMs) return 0f
        if (effectivePosMs >= word.endMs) return 1f
        val dur = (word.endMs - word.startMs).coerceAtLeast(40L)
        return ((effectivePosMs - word.startMs).toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Progreso global (`0f..1f`) ponderado por caracteres sobre palabras `[startMs, endMs]`:
     * se detiene exactamente al terminar una palabra durante pausas intermedias y retoma al iniciar la siguiente.
     */
    fun computeTimedWordsSweepFraction(words: List<TimedWord>, effectivePosMs: Long): Float {
        if (words.isEmpty()) return 0f
        val totalChars = words.sumOf { it.text.length }.coerceAtLeast(1)
        var coveredChars = 0f
        for (w in words) {
            val fill = computeWordFill(w, effectivePosMs)
            coveredChars += w.text.length * fill
        }
        return (coveredChars / totalChars.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Calcula el `offsetMs` exacto para **Tap-to-Sync** respetando la convención del proyecto
     * (`effectivePositionMs = positionMs + offsetMs`), sin límite artificial de ±2.5 s.
     *
     * Ejemplo: si la 1.ª frase en el `.lrc` es `00:15.0` (15,000 ms) y el cantante entra en
     * `00:10.0` (10,000 ms), devuelve `+5,000 ms` para que `10,000 + 5,000 == 15,000`.
     */
    fun computeTapToSyncOffset(targetLineTimeMs: Long, currentPositionMs: Long): Long =
        targetLineTimeMs - currentPositionMs

    /** Devuelve la primera línea cantada (no vacía) del LRC, o `null` si no existe. */
    fun firstSungLine(lines: List<LrcLine>): LrcLine? =
        lines.firstOrNull { it.text.isNotBlank() }

    /** Devuelve los timestamps donde comienzan pausas instrumentales > 6000 ms para la onda de tiempo. */
    fun findPauseMarkers(lines: List<LrcLine>): List<Long> {
        if (lines.isEmpty()) return emptyList()
        val markers = ArrayList<Long>()
        if (lines.first().timeMs > WAVEFORM_PAUSE_MARKER_MS) {
            markers += 0L
        }
        for (i in 0 until lines.lastIndex) {
            val gap = lines[i + 1].timeMs - lines[i].timeMs
            if (gap > WAVEFORM_PAUSE_MARKER_MS) {
                // Si la línea actual es vacía, marca su inicio; si es verso largo, marca donde inicia el silencio
                val markerMs = if (lines[i].text.isBlank()) lines[i].timeMs
                else lines[i].timeMs + minOf(4_000L, gap / 3L)
                markers += markerMs
            }
        }
        return markers
    }

    /**
     * Genera [barCount] barras normalizadas (`0.16f..1.0f`) determinísticas por canción
     * con envolvente musical natural (intro suave, cuerpo energético, outro suave).
     */
    fun generateWaveformBars(seedId: Long, durationMs: Long, barCount: Int = 64): FloatArray {
        val count = barCount.coerceAtLeast(8)
        val rng = Random(seedId * 31L + durationMs)
        val out = FloatArray(count)
        for (i in 0 until count) {
            val t = i.toFloat() / (count - 1).coerceAtLeast(1).toFloat()
            val envelope = when {
                t < 0.08f -> 0.45f + (t / 0.08f) * 0.55f
                t > 0.90f -> 0.35f + ((1f - t) / 0.10f) * 0.65f
                else -> 0.85f + 0.15f * sin(t * PI * 4.0).toFloat()
            }
            val wave = 0.55f + 0.25f * sin(i * 0.55 + (seedId % 7)).toFloat()
            val jitter = rng.nextFloat() * 0.35f
            out[i] = ((wave * 0.65f + jitter) * envelope).coerceIn(0.16f, 1.0f)
        }
        return out
    }

    /**
     * Distribuye el progreso global (`0f..1f`) secuencialmente renglón por renglón:
     * la línea `i` solo empieza a iluminarse cuando todas las líneas `0..i-1` llegaron al 100 %.
     */
    fun computeLineFillPx(lineWidths: FloatArray, progress: Float): FloatArray {
        val result = FloatArray(lineWidths.size)
        if (lineWidths.isEmpty()) return result
        var totalWidth = 0f
        for (w in lineWidths) {
            if (w > 0f) totalWidth += w
        }
        if (totalWidth <= 0f) return result

        val traveled = progress.coerceIn(0f, 1f) * totalWidth
        var consumed = 0f
        for (i in lineWidths.indices) {
            val w = lineWidths[i].coerceAtLeast(0f)
            result[i] = (traveled - consumed).coerceIn(0f, w)
            consumed += w
        }
        return result
    }

    private fun findNextSungLine(lines: List<LrcLine>, startIndex: Int): LrcLine? {
        for (i in startIndex until lines.size) {
            if (lines[i].text.isNotBlank()) return lines[i]
        }
        return null
    }

    private fun findNextUpcomingPauseMs(lines: List<LrcLine>, effectivePos: Long): Long {
        for (i in 0 until lines.lastIndex) {
            val curr = lines[i]
            val next = lines[i + 1]
            if (next.timeMs <= effectivePos) continue
            val gap = next.timeMs - curr.timeMs
            if (curr.text.isBlank() && gap > LONG_PAUSE_THRESHOLD_MS) {
                return if (effectivePos >= curr.timeMs) (next.timeMs - effectivePos).coerceAtLeast(0L) else gap
            }
            if (curr.text.isNotBlank() && gap > 9_000L) {
                val pauseStart = curr.timeMs + 5_000L
                val pauseLen = (next.timeMs - pauseStart).coerceAtLeast(0L)
                if (pauseLen > LONG_PAUSE_THRESHOLD_MS) {
                    return if (effectivePos >= pauseStart) (next.timeMs - effectivePos).coerceAtLeast(0L) else pauseLen
                }
            }
        }
        return 0L
    }
}
