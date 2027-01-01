package com.midj.core.lyrics

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToLong

/**
 * Motor puro de **Alineación Forzada CTC (Viterbi / Programación Dinámica)** en `:core` (Pulsar v1.6.2):
 *  - Normaliza la letra conservando el mapeo exacto a cada palabra original (con soporte completo
 *    para español e inglés: `á, é, í, ó, ú, ü, ñ`, apóstrofes y signos de puntuación).
 *  - Dada una matriz `logProbs[T][V]` (de Wav2Vec2 / MMS-300M CTC sobre `vocals.wav` a `16,000 Hz`),
 *    encuentra la ruta óptima de Viterbi sobre la secuencia intercalada con *blank* CTC y asigna
 *    `[startMs, endMs]` exactos a **cada palabra** de cada línea, preservando pausas reales.
 *  - Incluye [trimWordBoundsByVocalEnergy] para recortar silencios o residuos instrumentales al
 *    inicio/fin de palabras estiradas usando la envolvente RMS vocal por fotograma.
 *  - Serializa directamente a formato **Enhanced LRC** (`[mm:ss.xx] <mm:ss.xx>palabra<mm:ss.xx>`).
 */
object CtcViterbiAligner {

    const val DEFAULT_FRAME_DURATION_MS = 20.0 // Wav2Vec2 / MMS stride = 320 muestras a 16 kHz
    const val MIN_TRIMMED_WORD_MS = 140L
    const val LONG_WORD_ALERT_MS = 3_500L

    private val WHITESPACE = Regex("""\s+""")

    /** Resultado de una línea alineada palabra por palabra. */
    data class AlignedLine(
        val originalText: String,
        val words: List<TimedWord>,
    ) {
        fun toLrcLine(fallbackTimeMs: Long = 0L): LrcLine {
            val start = words.firstOrNull()?.startMs ?: fallbackTimeMs
            return LrcLine(
                timeMs = start,
                text = originalText,
                words = words.map { LrcWord(timeMs = it.startMs, text = it.text, endTimeMs = it.endMs) },
            )
        }
    }

    /** Muestra de auditoría antes vs. después del recorte por energía vocal. */
    data class WordTrimSample(
        val text: String,
        val beforeStartMs: Long,
        val beforeEndMs: Long,
        val afterStartMs: Long,
        val afterEndMs: Long,
    ) {
        val finalDurationMs: Long get() = (afterEndMs - afterStartMs).coerceAtLeast(0L)
    }

    /** Métricas y alertas del recorte de palabras por energía vocal. */
    data class EnergyTrimStats(
        val trimmedWordsCount: Int = 0,
        val totalMsTrimmed: Long = 0L,
        val noiseFloorRms: Float = 0f,
        val thresholdRms: Float = 0f,
        val longWordAlerts: List<String> = emptyList(),
        val firstSamples: List<WordTrimSample> = emptyList(),
    )

    /** Resultado de [trimWordBoundsByVocalEnergy] con palabras recortadas y estadísticas. */
    data class EnergyTrimResult(
        val words: List<TimedWord>,
        val stats: EnergyTrimStats,
    )

    private data class WordTokenSpec(
        val lineIndex: Int,
        val originalWord: String,
        val tokenStartIdx: Int,
        val tokenEndIdxExclusive: Int,
    )

    /**
     * Alinea una lista de líneas de texto (o una sola frase) contra `logProbs[T][V]`.
     *
     * @param rawLines Líneas de letra en orden cronológico.
     * @param logProbs Matriz `[T][V]` de log-probabilidades por fotograma.
     * @param vocab Mapa token -> índice de vocabulario (ej. `"a" -> 5`, `"ñ" -> 28`, `"|" -> 4`).
     * @param blankId Índice del token *blank* CTC (`0` por defecto en Wav2Vec2/MMS).
     * @param frameDurationMs Duración de cada fotograma en ms (`20.0` a 16 kHz con stride 320).
     * @param baseOffsetMs Desplazamiento base en ms del fragmento de audio analizado.
     */
    fun alignLines(
        rawLines: List<String>,
        logProbs: Array<FloatArray>,
        vocab: Map<String, Int>,
        blankId: Int = 0,
        frameDurationMs: Double = DEFAULT_FRAME_DURATION_MS,
        baseOffsetMs: Long = 0L,
    ): List<AlignedLine> {
        val tCount = logProbs.size
        if (rawLines.isEmpty() || tCount == 0) return emptyList()
        val vCount = logProbs[0].size
        if (vCount <= 0) return emptyList()

        val normVocab = HashMap<String, Int>(vocab.size)
        for ((k, v) in vocab) {
            if (v in 0 until vCount) {
                normVocab[k.lowercase()] = v
            }
        }
        val delimiterId = normVocab["|"] ?: normVocab[" "] ?: normVocab["_"]

        // 1. Construir secuencia de tokens CTC preservando el mapeo exacto a cada palabra original
        val targetTokens = ArrayList<Int>()
        val wordSpecs = ArrayList<WordTokenSpec>()
        val nonEmptyLines = rawLines.map { it.trim() }

        for ((lineIdx, lineText) in nonEmptyLines.withIndex()) {
            if (lineText.isEmpty()) continue
            val words = lineText.split(WHITESPACE).filter { it.isNotEmpty() }
            for (w in words) {
                val tokensForWord = tokenizeWord(w, normVocab)
                if (tokensForWord.isEmpty()) {
                    // Palabra puramente simbólica (ej. "♪"): conservar con rango vacío para interpolar
                    wordSpecs += WordTokenSpec(
                        lineIndex = lineIdx,
                        originalWord = w,
                        tokenStartIdx = targetTokens.size,
                        tokenEndIdxExclusive = targetTokens.size,
                    )
                    continue
                }
                if (targetTokens.isNotEmpty() && delimiterId != null) {
                    targetTokens += delimiterId
                }
                val startToken = targetTokens.size
                targetTokens.addAll(tokensForWord)
                val endToken = targetTokens.size
                wordSpecs += WordTokenSpec(
                    lineIndex = lineIdx,
                    originalWord = w,
                    tokenStartIdx = startToken,
                    tokenEndIdxExclusive = endToken,
                )
            }
        }

        if (targetTokens.isEmpty()) {
            return rawLines.map { AlignedLine(it.trim(), emptyList()) }
        }

        // 2. Programación dinámica CTC Viterbi sobre secuencia intercalada con blank: L = 2*U + 1
        val uCount = targetTokens.size
        val lCount = 2 * uCount + 1
        val states = IntArray(lCount) { idx ->
            if (idx % 2 == 0) blankId else targetTokens[idx / 2]
        }

        val negInf = -1e30f
        var prevDp = FloatArray(lCount) { negInf }
        var currDp = FloatArray(lCount) { negInf }
        val backptr = Array(tCount) { IntArray(lCount) }

        // t = 0: solo se puede empezar en blank inicial (estado 0) o primer carácter (estado 1)
        prevDp[0] = logProbs[0][states[0]]
        if (lCount > 1) {
            prevDp[1] = logProbs[0][states[1]]
        }

        // Transiciones t = 1..T-1
        for (t in 1 until tCount) {
            val frameLogP = logProbs[t]
            val bpRow = backptr[t]
            currDp.fill(negInf)

            for (j in 0 until lCount) {
                var bestVal = prevDp[j]
                var bestPrev = j

                if (j >= 1 && prevDp[j - 1] > bestVal) {
                    bestVal = prevDp[j - 1]
                    bestPrev = j - 1
                }
                // Salto de blank j-2 -> j permitido solo entre caracteres distintos (regla CTC estándar)
                if (j >= 2 && states[j] != blankId && states[j] != states[j - 2]) {
                    if (prevDp[j - 2] > bestVal) {
                        bestVal = prevDp[j - 2]
                        bestPrev = j - 2
                    }
                }

                if (bestVal > negInf * 0.5f) {
                    currDp[j] = bestVal + frameLogP[states[j]]
                    bpRow[j] = bestPrev
                } else {
                    bpRow[j] = j
                }
            }
            val tmp = prevDp
            prevDp = currDp
            currDp = tmp
        }

        // 3. Backtracking desde el mejor estado terminal (último carácter o blank final)
        var bestEnd = lCount - 1
        if (lCount >= 2 && prevDp[lCount - 2] > prevDp[lCount - 1]) {
            bestEnd = lCount - 2
        }
        // Si los fotogramas fueron menos que los estados mínimos necesarios, buscar mejor estado alcanzable
        if (prevDp[bestEnd] <= negInf * 0.5f) {
            var fallbackBest = 0
            var fallbackVal = negInf
            for (j in 0 until lCount) {
                if (prevDp[j] > fallbackVal) {
                    fallbackVal = prevDp[j]
                    fallbackBest = j
                }
            }
            bestEnd = fallbackBest
        }

        val path = IntArray(tCount)
        var curState = bestEnd
        for (t in tCount - 1 downTo 0) {
            path[t] = curState
            curState = backptr[t][curState]
        }

        // 4. Extraer [firstFrame, lastFrame] exacto para cada token u en 0..U-1
        val tokFirst = IntArray(uCount) { -1 }
        val tokLast = IntArray(uCount) { -1 }
        for (t in 0 until tCount) {
            val st = path[t]
            if (st % 2 == 1) {
                val u = st / 2
                if (tokFirst[u] == -1) tokFirst[u] = t
                tokLast[u] = t
            }
        }

        // 5. Reconstruir [startMs, endMs] para cada palabra agrupada por línea
        val perLineWords = Array(rawLines.size) { ArrayList<TimedWord>() }
        var lastEndMs = baseOffsetMs

        for (spec in wordSpecs) {
            var firstFrame = Int.MAX_VALUE
            var lastFrame = -1
            for (u in spec.tokenStartIdx until spec.tokenEndIdxExclusive) {
                if (tokFirst[u] >= 0) {
                    if (tokFirst[u] < firstFrame) firstFrame = tokFirst[u]
                    if (tokLast[u] > lastFrame) lastFrame = tokLast[u]
                }
            }

            val wordStartMs: Long
            val wordEndMs: Long
            if (firstFrame <= lastFrame && lastFrame >= 0) {
                wordStartMs = (baseOffsetMs + (firstFrame * frameDurationMs).roundToLong())
                    .coerceAtLeast(lastEndMs)
                wordEndMs = (baseOffsetMs + ((lastFrame + 1) * frameDurationMs).roundToLong())
                    .coerceAtLeast(wordStartMs + 40L)
            } else {
                // Palabra sin tokens reconocibles (ej. símbolo): mantener monotonicidad suave
                wordStartMs = lastEndMs
                wordEndMs = lastEndMs + 120L
            }

            perLineWords[spec.lineIndex].add(
                TimedWord(
                    text = spec.originalWord,
                    startMs = wordStartMs,
                    endMs = wordEndMs,
                )
            )
            lastEndMs = wordEndMs
        }

        return rawLines.indices.map { i ->
            AlignedLine(
                originalText = nonEmptyLines[i],
                words = perLineWords[i],
            )
        }
    }

    /** Convierte logits crudos `[T][V]` a log-probabilidades numéricamente estables (`logSoftmax`). */
    fun logSoftmaxFrame(logits: FloatArray): FloatArray {
        if (logits.isEmpty()) return FloatArray(0)
        var maxV = Float.NEGATIVE_INFINITY
        for (v in logits) {
            if (v > maxV) maxV = v
        }
        var sumExp = 0.0
        for (v in logits) {
            sumExp += exp((v - maxV).toDouble())
        }
        val logDenom = maxV + ln(sumExp).toFloat()
        return FloatArray(logits.size) { i -> logits[i] - logDenom }
    }

    /** Normaliza una palabra a sus IDs de token CTC soportando español (`á, é, í, ó, ú, ü, ñ`) e inglés. */
    fun tokenizeWord(rawWord: String, normVocab: Map<String, Int>): List<Int> {
        val lower = rawWord.lowercase()
        val ids = ArrayList<Int>(lower.length)
        for (ch in lower) {
            if (ch == '\'' && normVocab.containsKey("'")) {
                ids += normVocab["'"]!!
                continue
            }
            if (!ch.isLetter()) continue
            val direct = normVocab[ch.toString()]
            if (direct != null) {
                ids += direct
                continue
            }
            val folded = foldSpanishChar(ch)
            val fallback = normVocab[folded.toString()]
            if (fallback != null) {
                ids += fallback
            }
        }
        return ids
    }

    /**
     * Recorta silencios o residuos instrumentales al inicio y al final de cada [TimedWord] usando
     * la envolvente RMS vocal por fotograma ([frameRms], cada [frameDurationMs] ms):
     *  - Calcula un piso de ruido y umbral adaptativo directamente sobre la energía de la pista.
     *  - Garantiza duración mínima segura (`>= minWordDurationMs`, por defecto `140 ms`), orden
     *    estricto `startMs < endMs` y cero superposición con palabras vecinas.
     *  - Devuelve las palabras ajustadas junto con estadísticas de diagnóstico y muestra inicial.
     */
    fun trimWordBoundsByVocalEnergy(
        words: List<TimedWord>,
        frameRms: FloatArray,
        frameDurationMs: Double = DEFAULT_FRAME_DURATION_MS,
        minWordDurationMs: Long = MIN_TRIMMED_WORD_MS,
        longWordAlertMs: Long = LONG_WORD_ALERT_MS,
    ): EnergyTrimResult {
        if (words.isEmpty() || frameRms.isEmpty() || frameDurationMs <= 0.0) {
            return EnergyTrimResult(words = words, stats = EnergyTrimStats())
        }

        // 1. Calcular piso de ruido y umbral vocal adaptativo (percentil 15 vs. percentil 85)
        val sorted = FloatArray(frameRms.size) { i ->
            val v = frameRms[i]
            if (v.isFinite() && v > 0f) v else 0f
        }
        sorted.sort()
        val noiseFloorRms = sorted[(sorted.size * 0.15).toInt().coerceIn(0, sorted.lastIndex)]
        val vocalRefRms = sorted[(sorted.size * 0.85).toInt().coerceIn(0, sorted.lastIndex)]
        val dynamicSpan = (vocalRefRms - noiseFloorRms).coerceAtLeast(0f)
        val rawThreshold = maxOf(
            noiseFloorRms * 2.2f + 0.0025f,
            noiseFloorRms + dynamicSpan * 0.16f,
        )
        val thresholdRms = if (vocalRefRms > noiseFloorRms + 1e-4f) {
            rawThreshold.coerceAtMost(noiseFloorRms + dynamicSpan * 0.65f)
        } else {
            rawThreshold
        }

        // 2. Recortar cada palabra preservando monotonicidad, duración mínima y límites vecinos
        val trimmedOut = ArrayList<TimedWord>(words.size)
        val longAlerts = ArrayList<String>()
        val samples = ArrayList<WordTrimSample>(8)
        var trimmedCount = 0
        var totalMsTrimmed = 0L
        var prevEndMs = 0L
        val lastFrameIdx = frameRms.lastIndex

        for (idx in words.indices) {
            val w = words[idx]
            val origStart = maxOf(prevEndMs, w.startMs)
            val origEnd = maxOf(w.endMs, origStart + 1L)
            val nextStartLimit = words.getOrNull(idx + 1)?.startMs ?: Long.MAX_VALUE
            val safeMaxEnd = minOf(origEnd, maxOf(origStart + 1L, nextStartLimit))

            val fStart = floor(origStart / frameDurationMs).toInt().coerceIn(0, lastFrameIdx)
            val fEndExcl = ceil(safeMaxEnd / frameDurationMs).toInt().coerceIn(fStart + 1, frameRms.size)

            var firstActive = -1
            var lastActive = -1
            for (f in fStart until fEndExcl) {
                if (frameRms[f] >= thresholdRms) {
                    if (firstActive == -1) firstActive = f
                    lastActive = f
                }
            }

            var newStart = origStart
            var newEnd = safeMaxEnd
            if (firstActive != -1 && lastActive >= firstActive) {
                newStart = maxOf(origStart, (firstActive * frameDurationMs).roundToLong())
                newEnd = minOf(safeMaxEnd, ((lastActive + 1) * frameDurationMs).roundToLong())
                if (newEnd < newStart) {
                    val mid = (newStart + newEnd) / 2L
                    newStart = mid
                    newEnd = mid
                }
                val availableSpan = (safeMaxEnd - origStart).coerceAtLeast(1L)
                val targetMin = minOf(minWordDurationMs, availableSpan)
                if (newEnd - newStart < targetMin) {
                    val mid = (newStart + newEnd) / 2L
                    val maxStart = (safeMaxEnd - targetMin).coerceAtLeast(origStart)
                    newStart = (mid - targetMin / 2L).coerceIn(origStart, maxStart)
                    newEnd = (newStart + targetMin).coerceAtMost(safeMaxEnd)
                }
            }

            // Garantizar startMs < endMs estricto y cero solapamiento
            newStart = maxOf(prevEndMs, newStart)
            if (newEnd <= newStart) {
                newEnd = minOf(nextStartLimit, newStart + minOf(minWordDurationMs, 40L)).coerceAtLeast(newStart + 1L)
            }

            val savedMs = ((origEnd - origStart) - (newEnd - newStart)).coerceAtLeast(0L)
            if (savedMs > 0L) {
                trimmedCount++
                totalMsTrimmed += savedMs
            }

            val finalDur = newEnd - newStart
            if (finalDur > longWordAlertMs) {
                longAlerts += "«${w.text}» (${finalDur} ms en ${formatMsCompact(newStart)}→${formatMsCompact(newEnd)})"
            }
            if (idx < 8) {
                samples += WordTrimSample(
                    text = w.text,
                    beforeStartMs = w.startMs,
                    beforeEndMs = w.endMs,
                    afterStartMs = newStart,
                    afterEndMs = newEnd,
                )
            }

            trimmedOut += TimedWord(text = w.text, startMs = newStart, endMs = newEnd)
            prevEndMs = newEnd
        }

        return EnergyTrimResult(
            words = trimmedOut,
            stats = EnergyTrimStats(
                trimmedWordsCount = trimmedCount,
                totalMsTrimmed = totalMsTrimmed,
                noiseFloorRms = noiseFloorRms,
                thresholdRms = thresholdRms,
                longWordAlerts = longAlerts,
                firstSamples = samples,
            ),
        )
    }

    /** Aplica [trimWordBoundsByVocalEnergy] a todas las líneas alineadas preservando frontera entre líneas. */
    fun trimAlignedLinesByVocalEnergy(
        lines: List<AlignedLine>,
        frameRms: FloatArray,
        frameDurationMs: Double = DEFAULT_FRAME_DURATION_MS,
        minWordDurationMs: Long = MIN_TRIMMED_WORD_MS,
    ): Pair<List<AlignedLine>, EnergyTrimStats> {
        val flatWords = lines.flatMap { it.words }
        val res = trimWordBoundsByVocalEnergy(
            words = flatWords,
            frameRms = frameRms,
            frameDurationMs = frameDurationMs,
            minWordDurationMs = minWordDurationMs,
        )
        var cursor = 0
        val rebuilt = lines.map { line ->
            val count = line.words.size
            val slice = if (count > 0 && cursor + count <= res.words.size) {
                res.words.subList(cursor, cursor + count)
            } else {
                line.words
            }
            cursor += count
            AlignedLine(originalText = line.originalText, words = slice)
        }
        return rebuilt to res.stats
    }

    /** Calcula el porcentaje (`0f..100f`) de fotogramas cuyo argmax es el token `<blank>`. */
    fun computeBlankFrameRatio(logProbs: Array<FloatArray>, blankId: Int): Float {
        if (logProbs.isEmpty()) return 0f
        var blankFrames = 0
        for (row in logProbs) {
            if (row.isEmpty()) continue
            var bestIdx = 0
            var bestVal = row[0]
            for (v in 1 until row.size) {
                if (row[v] > bestVal) {
                    bestVal = row[v]
                    bestIdx = v
                }
            }
            if (bestIdx == blankId) blankFrames++
        }
        return (blankFrames.toFloat() * 100f) / logProbs.size.toFloat()
    }

    private fun formatMsCompact(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val m = clamped / 60_000L
        val s = (clamped % 60_000L) / 1000L
        val cs = (clamped % 1000L) / 10L
        val mm = if (m < 10) "0$m" else "$m"
        val ss = if (s < 10) "0$s" else "$s"
        val cc = if (cs < 10) "0$cs" else "$cs"
        return "$mm:$ss.$cc"
    }

    private fun foldSpanishChar(ch: Char): Char = when (ch) {
        'á', 'à', 'ä', 'â' -> 'a'
        'é', 'è', 'ë', 'ê' -> 'e'
        'í', 'ì', 'ï', 'î' -> 'i'
        'ó', 'ò', 'ö', 'ô' -> 'o'
        'ú', 'ù', 'ü', 'û' -> 'u'
        'ñ' -> 'n'
        'ç' -> 'c'
        else -> ch
    }
}
