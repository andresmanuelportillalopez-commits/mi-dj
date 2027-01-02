package com.midj.core.lyrics

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToLong

/**
 * Motor puro de **Alineación Forzada CTC (Viterbi / Programación Dinámica)** en `:core` (Pulsar v1.6.3):
 *  - Detecta automáticamente el `blankId` real desde `vocab.json` (`<pad>`, `<blank>`, `blank`, `|` o `0`)
 *    validando correspondencia contra la dimensión de salida `[1, T, V]`.
 *  - Normaliza la letra conservando el mapeo exacto a cada palabra original (con soporte completo
 *    para español e inglés: `á, é, í, ó, ú, ü, ñ`, apóstrofes y signos de puntuación).
 *  - Dada una matriz `logProbs[T][V]` (de Wav2Vec2 / MMS-300M CTC sobre `vocals.wav` a `16,000 Hz`),
 *    encuentra la ruta óptima de Viterbi sobre la secuencia intercalada con *blank* CTC permitiendo
 *    permanecer libremente en `<blank>` durante pausas instrumentales largas.
 *  - Incluye [trimWordBoundsByVocalEnergy] con recorte de **islas vocales** para palabras `> 2500 ms`
 *    con valles de silencio interno `>= 300 ms`, descartando ecos previos.
 *  - Expone telemetría interna de red neuronal: [greedyDecode], [computeTopTokens] y [ViterbiAlignmentMetrics].
 */
object CtcViterbiAligner {

    const val DEFAULT_FRAME_DURATION_MS = 20.0 // Wav2Vec2 / MMS stride = 320 muestras a 16 kHz
    const val MIN_TRIMMED_WORD_MS = 140L
    const val LONG_WORD_ALERT_MS = 3_500L
    const val ISLAND_SPLIT_WORD_MS = 2_500L
    const val MIN_SILENCE_VALLEY_MS = 300L

    private val WHITESPACE = Regex("""\s+""")
    private val BLANK_PRIORITY_KEYS = listOf("<pad>", "<blank>", "blank", "|")
    private val GREEDY_SKIP_TOKENS = setOf("<s>", "</s>", "<pad>", "<blank>", "blank", "<blk>", "[pad]")

    /** Resultado de la detección del token `<blank>` desde `vocab.json`. */
    data class BlankTokenResolution(
        val blankId: Int,
        val symbol: String,
        val vocabSize: Int,
        val outputVocabSize: Int? = null,
        val vocabMatchesOutput: Boolean = true,
    )

    /** Participación porcentual de un token predicho por `argmax`. */
    data class TokenShare(
        val tokenId: Int,
        val symbol: String,
        val percentage: Float,
    )

    /** Métricas internas del decodificador Viterbi DP. */
    data class ViterbiAlignmentMetrics(
        val totalFrames: Int = 0,
        val argmaxBlankPct: Float = 0f,
        val viterbiBlankPct: Float = 0f,
        val avgLogProb: Float = 0f,
    )

    /** Resultado completo de alineación CTC con métricas internas de Viterbi. */
    data class AlignmentWithMetrics(
        val lines: List<AlignedLine>,
        val metrics: ViterbiAlignmentMetrics,
    )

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
        val islandSplitsCount: Int = 0,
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

    private data class VocalIsland(
        val startFrame: Int,
        val endFrameInclusive: Int,
        val energySum: Double,
    ) {
        val frameCount: Int get() = (endFrameInclusive - startFrame + 1).coerceAtLeast(1)
    }

    /**
     * Detecta el `blankId` real desde [vocab] buscando en orden:
     * `"<pad>"`, `"<blank>"`, `"blank"`, `"|"` o fallback `0`.
     * Si se proporciona [outputVocabSize] (dimensión `V` del tensor `[1, T, V]`), valida que
     * `vocab.size == outputVocabSize` y que `blankId` sea un índice válido dentro de `0 until V`.
     */
    fun detectBlankToken(
        vocab: Map<String, Int>,
        outputVocabSize: Int? = null,
    ): BlankTokenResolution {
        val lowerToEntry = HashMap<String, Map.Entry<String, Int>>(vocab.size)
        for (entry in vocab.entries) {
            lowerToEntry.putIfAbsent(entry.key.lowercase(), entry)
        }

        var detectedId: Int? = null
        var detectedSymbol: String? = null
        for (candidate in BLANK_PRIORITY_KEYS) {
            val exact = vocab[candidate]
            if (exact != null) {
                detectedId = exact
                detectedSymbol = candidate
                break
            }
            val ci = lowerToEntry[candidate]
            if (ci != null) {
                detectedId = ci.value
                detectedSymbol = ci.key
                break
            }
        }

        var blankId = detectedId ?: 0
        var symbol = detectedSymbol ?: (vocab.entries.firstOrNull { it.value == 0 }?.key ?: "<fallback:0>")

        val matchesOutput = outputVocabSize == null || outputVocabSize == vocab.size
        if (outputVocabSize != null && outputVocabSize > 0 && blankId !in 0 until outputVocabSize) {
            blankId = 0
            symbol = vocab.entries.firstOrNull { it.value == 0 }?.key ?: "<fallback:0>"
        }

        return BlankTokenResolution(
            blankId = blankId,
            symbol = symbol,
            vocabSize = vocab.size,
            outputVocabSize = outputVocabSize,
            vocabMatchesOutput = matchesOutput,
        )
    }

    /**
     * Alinea una lista de líneas de texto (o una sola frase) contra `logProbs[T][V]`.
     */
    fun alignLines(
        rawLines: List<String>,
        logProbs: Array<FloatArray>,
        vocab: Map<String, Int>,
        blankId: Int = 0,
        frameDurationMs: Double = DEFAULT_FRAME_DURATION_MS,
        baseOffsetMs: Long = 0L,
    ): List<AlignedLine> = alignLinesWithMetrics(
        rawLines = rawLines,
        logProbs = logProbs,
        vocab = vocab,
        blankId = blankId,
        frameDurationMs = frameDurationMs,
        baseOffsetMs = baseOffsetMs,
    ).lines

    /**
     * Alinea [rawLines] contra `logProbs[T][V]` devolviendo también métricas internas de Viterbi DP
     * (`argmaxBlankPct`, `viterbiBlankPct`, `avgLogProb`).
     */
    fun alignLinesWithMetrics(
        rawLines: List<String>,
        logProbs: Array<FloatArray>,
        vocab: Map<String, Int>,
        blankId: Int = 0,
        frameDurationMs: Double = DEFAULT_FRAME_DURATION_MS,
        baseOffsetMs: Long = 0L,
    ): AlignmentWithMetrics {
        val tCount = logProbs.size
        if (rawLines.isEmpty() || tCount == 0) {
            return AlignmentWithMetrics(emptyList(), ViterbiAlignmentMetrics())
        }
        val vCount = logProbs[0].size
        if (vCount <= 0) {
            return AlignmentWithMetrics(emptyList(), ViterbiAlignmentMetrics())
        }

        val safeBlankId = blankId.coerceIn(0, vCount - 1)
        val argmaxBlankPct = computeBlankFrameRatio(logProbs, safeBlankId)

        val normVocab = HashMap<String, Int>(vocab.size)
        for ((k, v) in vocab) {
            if (v in 0 until vCount) {
                normVocab[k.lowercase()] = v
            }
        }
        // El delimitador entre palabras jamás debe coincidir con blankId
        val delimiterId = (normVocab["|"] ?: normVocab[" "] ?: normVocab["_"])
            ?.takeIf { it != safeBlankId }

        // 1. Construir secuencia de tokens CTC preservando el mapeo exacto a cada palabra original
        val targetTokens = ArrayList<Int>()
        val wordSpecs = ArrayList<WordTokenSpec>()
        val nonEmptyLines = rawLines.map { it.trim() }

        for ((lineIdx, lineText) in nonEmptyLines.withIndex()) {
            if (lineText.isEmpty()) continue
            val words = lineText.split(WHITESPACE).filter { it.isNotEmpty() }
            for (w in words) {
                val tokensForWord = tokenizeWord(w, normVocab).filter { it != safeBlankId }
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
            return AlignmentWithMetrics(
                lines = rawLines.map { AlignedLine(it.trim(), emptyList()) },
                metrics = ViterbiAlignmentMetrics(
                    totalFrames = tCount,
                    argmaxBlankPct = argmaxBlankPct,
                    viterbiBlankPct = 100f,
                    avgLogProb = 0f,
                ),
            )
        }

        // 2. Programación dinámica CTC Viterbi sobre secuencia intercalada con blank: L = 2*U + 1
        //    Estados pares (0, 2, 4, ...) = safeBlankId: permiten permanecer libremente en blank
        //    durante pausas instrumentales largas sin ninguna penalización artificial.
        val uCount = targetTokens.size
        val lCount = 2 * uCount + 1
        val states = IntArray(lCount) { idx ->
            if (idx % 2 == 0) safeBlankId else targetTokens[idx / 2]
        }

        val negInf = -1e30
        var prevDp = DoubleArray(lCount) { negInf }
        var currDp = DoubleArray(lCount) { negInf }
        val backptr = Array(tCount) { IntArray(lCount) }

        // t = 0: se puede empezar en blank inicial (estado 0) o primer carácter (estado 1)
        prevDp[0] = logProbs[0][states[0]].toDouble()
        if (lCount > 1) {
            prevDp[1] = logProbs[0][states[1]].toDouble()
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
                if (j >= 2 && j % 2 == 1 && states[j] != states[j - 2]) {
                    if (prevDp[j - 2] > bestVal) {
                        bestVal = prevDp[j - 2]
                        bestPrev = j - 2
                    }
                }

                if (bestVal > negInf * 0.5) {
                    currDp[j] = bestVal + frameLogP[states[j]].toDouble()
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
        if (prevDp[bestEnd] <= negInf * 0.5) {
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

        // 4. Extraer [firstFrame, lastFrame] por token y métricas internas del camino Viterbi
        val tokFirst = IntArray(uCount) { -1 }
        val tokLast = IntArray(uCount) { -1 }
        var viterbiBlankFrames = 0
        var pathLogProbSum = 0.0
        for (t in 0 until tCount) {
            val st = path[t]
            pathLogProbSum += logProbs[t][states[st]].toDouble()
            if (st % 2 == 0) {
                viterbiBlankFrames++
            } else {
                val u = st / 2
                if (tokFirst[u] == -1) tokFirst[u] = t
                tokLast[u] = t
            }
        }
        val viterbiBlankPct = (viterbiBlankFrames.toFloat() * 100f) / tCount.toFloat()
        val avgLogProb = (pathLogProbSum / tCount.toDouble()).toFloat()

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

        val alignedLines = rawLines.indices.map { i ->
            AlignedLine(
                originalText = nonEmptyLines[i],
                words = perLineWords[i],
            )
        }
        return AlignmentWithMetrics(
            lines = alignedLines,
            metrics = ViterbiAlignmentMetrics(
                totalFrames = tCount,
                argmaxBlankPct = argmaxBlankPct,
                viterbiBlankPct = viterbiBlankPct,
                avgLogProb = avgLogProb,
            ),
        )
    }

    /** Convierte logits crudos `[V]` a log-probabilidades numéricamente estables (`logSoftmax`). */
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

    /**
     * Detecta automáticamente si las filas crudas del modelo ya vienen en `log_softmax`
     * (`valores <= 0` y `sum(exp(v)) ≈ 1.0`) o si son `logits` crudos sin normalizar.
     */
    fun isAlreadyLogSoftmax(sampleRows: List<FloatArray>): Boolean {
        if (sampleRows.isEmpty()) return false
        var checked = 0
        for (row in sampleRows) {
            if (row.isEmpty()) continue
            var sumExp = 0.0
            for (v in row) {
                if (!v.isFinite() || v > 1e-2f) return false
                sumExp += exp(v.toDouble())
            }
            if (sumExp < 0.92 || sumExp > 1.08) return false
            checked++
        }
        return checked > 0
    }

    /**
     * Transcripción cruda (*greedy decode* CTC) colapsando repeticiones consecutivas y blanks
     * del `argmax` hasta completar [maxChars] caracteres de los primeros segundos con voz.
     */
    fun greedyDecode(
        logProbs: Array<FloatArray>,
        vocab: Map<String, Int>,
        blankId: Int,
        maxChars: Int = 80,
    ): String {
        if (logProbs.isEmpty() || maxChars <= 0) return ""
        val idToToken = HashMap<Int, String>(vocab.size)
        for ((k, v) in vocab) {
            idToToken.putIfAbsent(v, k)
        }

        val sb = StringBuilder(maxChars)
        var prevIdx = -1
        for (row in logProbs) {
            if (row.isEmpty()) continue
            val bestIdx = argmaxIndex(row)
            if (bestIdx == prevIdx) continue
            prevIdx = bestIdx
            if (bestIdx == blankId) continue

            val rawSym = idToToken[bestIdx] ?: continue
            val lower = rawSym.lowercase()
            if (lower in GREEDY_SKIP_TOKENS) continue

            val piece = when (lower) {
                "|", "_", " " -> " "
                "<unk>" -> "?"
                else -> rawSym
            }
            if (piece == " ") {
                if (sb.isEmpty() || sb[sb.length - 1] == ' ') continue
            }
            for (ch in piece) {
                if (sb.length >= maxChars) break
                sb.append(ch)
            }
            if (sb.length >= maxChars) break
        }
        return sb.toString().trim()
    }

    /**
     * Calcula los [topN] tokens más predichos por `argmax` en `logProbs[T][V]` con su porcentaje.
     */
    fun computeTopTokens(
        logProbs: Array<FloatArray>,
        vocab: Map<String, Int>,
        topN: Int = 5,
    ): List<TokenShare> {
        if (logProbs.isEmpty() || topN <= 0) return emptyList()
        val vCount = logProbs[0].size
        if (vCount <= 0) return emptyList()

        val idToToken = HashMap<Int, String>(vocab.size)
        for ((k, v) in vocab) {
            idToToken.putIfAbsent(v, k)
        }

        val counts = IntArray(vCount)
        var totalValid = 0
        for (row in logProbs) {
            if (row.isEmpty()) continue
            val idx = argmaxIndex(row)
            if (idx in counts.indices) {
                counts[idx]++
                totalValid++
            }
        }
        if (totalValid == 0) return emptyList()

        val ranked = ArrayList<TokenShare>(vCount)
        for (id in counts.indices) {
            val c = counts[id]
            if (c <= 0) continue
            ranked += TokenShare(
                tokenId = id,
                symbol = idToToken[id] ?: "#$id",
                percentage = (c.toFloat() * 100f) / totalValid.toFloat(),
            )
        }
        ranked.sortByDescending { it.percentage }
        return ranked.take(topN)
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
     *  - Si una palabra dura `> 2500 ms` y contiene un valle de silencio interno (`RMS < thresholdRms`
     *    por `>= 300 ms`), divide el tramo en islas activas y conserva la isla vocal principal más
     *    cercana a la palabra vecina, descartando ecos previos.
     *  - Garantiza duración mínima segura (`>= minWordDurationMs`, por defecto `140 ms`), orden
     *    estricto `startMs < endMs` y cero superposición con palabras vecinas.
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

        val minValleyFrames = maxOf(1, ceil(MIN_SILENCE_VALLEY_MS / frameDurationMs).toInt())

        // 2. Recortar cada palabra preservando monotonicidad, duración mínima, islas vocales y límites vecinos
        val trimmedOut = ArrayList<TimedWord>(words.size)
        val longAlerts = ArrayList<String>()
        val samples = ArrayList<WordTrimSample>(8)
        var trimmedCount = 0
        var islandSplitsCount = 0
        var totalMsTrimmed = 0L
        var prevEndMs = 0L
        val lastFrameIdx = frameRms.lastIndex

        for (idx in words.indices) {
            val w = words[idx]
            val origStart = maxOf(prevEndMs, w.startMs)
            val origEnd = maxOf(w.endMs, origStart + 1L)
            val hasNext = idx + 1 < words.size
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
                var chosenStartFrame = firstActive
                var chosenEndFrame = lastActive

                val provisionalStart = maxOf(origStart, (firstActive * frameDurationMs).roundToLong())
                val provisionalEnd = minOf(safeMaxEnd, ((lastActive + 1) * frameDurationMs).roundToLong())

                // Recorte de «islas vocales» para palabras > 2500 ms con valle de silencio >= 300 ms
                if (provisionalEnd - provisionalStart > ISLAND_SPLIT_WORD_MS) {
                    val islands = extractVocalIslands(
                        frameRms = frameRms,
                        firstActive = firstActive,
                        lastActive = lastActive,
                        thresholdRms = thresholdRms,
                        minValleyFrames = minValleyFrames,
                    )
                    if (islands.size >= 2) {
                        val selected = selectMainVocalIsland(
                            islands = islands,
                            frameDurationMs = frameDurationMs,
                            hasPrev = idx > 0,
                            prevEndMs = prevEndMs,
                            hasNext = hasNext,
                            nextStartMs = nextStartLimit,
                        )
                        chosenStartFrame = selected.startFrame
                        chosenEndFrame = selected.endFrameInclusive
                        islandSplitsCount++
                    }
                }

                newStart = maxOf(origStart, (chosenStartFrame * frameDurationMs).roundToLong())
                newEnd = minOf(safeMaxEnd, ((chosenEndFrame + 1) * frameDurationMs).roundToLong())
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
                islandSplitsCount = islandSplitsCount,
                totalMsTrimmed = totalMsTrimmed,
                noiseFloorRms = noiseFloorRms,
                thresholdRms = thresholdRms,
                longWordAlerts = longAlerts,
                firstSamples = samples,
            ),
        )
    }

    private fun extractVocalIslands(
        frameRms: FloatArray,
        firstActive: Int,
        lastActive: Int,
        thresholdRms: Float,
        minValleyFrames: Int,
    ): List<VocalIsland> {
        val islands = ArrayList<VocalIsland>(4)
        var islandStart = firstActive
        var islandLastActive = firstActive
        var islandEnergy = 0.0
        var silentRun = 0

        for (f in firstActive..lastActive) {
            val rms = frameRms[f]
            if (rms >= thresholdRms) {
                if (silentRun >= minValleyFrames) {
                    islands += VocalIsland(islandStart, islandLastActive, islandEnergy)
                    islandStart = f
                    islandEnergy = 0.0
                }
                silentRun = 0
                islandLastActive = f
                islandEnergy += rms.toDouble()
            } else {
                silentRun++
            }
        }
        islands += VocalIsland(islandStart, islandLastActive, islandEnergy)
        return islands
    }

    private fun selectMainVocalIsland(
        islands: List<VocalIsland>,
        frameDurationMs: Double,
        hasPrev: Boolean,
        prevEndMs: Long,
        hasNext: Boolean,
        nextStartMs: Long,
    ): VocalIsland {
        val maxEnergy = islands.maxOf { it.energySum }.coerceAtLeast(1e-6)
        val minSubstantiveFrames = maxOf(2, floor(80.0 / frameDurationMs).toInt())
        val substantive = islands.filter {
            it.frameCount >= minSubstantiveFrames || it.energySum >= maxEnergy * 0.20
        }
        val candidates = if (substantive.isNotEmpty()) substantive else islands

        if (!hasPrev && !hasNext) {
            // Sin vecinos: conservar la isla con mayor energía vocal (desempate: la más tardía)
            var best = candidates.last()
            for (c in candidates) {
                if (c.energySum > best.energySum * 1.05 ||
                    (c.energySum >= best.energySum * 0.95 && c.startFrame > best.startFrame)
                ) {
                    best = c
                }
            }
            return best
        }

        var best = candidates.last()
        var bestDist = Long.MAX_VALUE
        for (c in candidates) {
            val startMs = (c.startFrame * frameDurationMs).roundToLong()
            val endMs = ((c.endFrameInclusive + 1) * frameDurationMs).roundToLong()
            val distPrev = if (hasPrev) (startMs - prevEndMs).coerceAtLeast(0L) else Long.MAX_VALUE
            val distNext = if (hasNext) (nextStartMs - endMs).coerceAtLeast(0L) else Long.MAX_VALUE
            val neighborDist = minOf(distPrev, distNext)

            val strictlyCloser = neighborDist + 150L < bestDist
            val nearTie = kotlin.math.abs(neighborDist - bestDist) <= 150L
            val betterOnTie = nearTie && (
                c.energySum > best.energySum * 1.15 ||
                    (c.energySum >= best.energySum * 0.85 && c.startFrame > best.startFrame)
                )

            if (strictlyCloser || betterOnTie) {
                best = c
                bestDist = neighborDist
            }
        }
        return best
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
            if (argmaxIndex(row) == blankId) blankFrames++
        }
        return (blankFrames.toFloat() * 100f) / logProbs.size.toFloat()
    }

    private fun argmaxIndex(row: FloatArray): Int {
        var bestIdx = 0
        var bestVal = row[0]
        for (v in 1 until row.size) {
            if (row[v] > bestVal) {
                bestVal = row[v]
                bestIdx = v
            }
        }
        return bestIdx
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
