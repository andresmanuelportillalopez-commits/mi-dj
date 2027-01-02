package com.midj.app.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.os.SystemClock
import com.midj.app.data.AppDatabase
import com.midj.app.data.LyricsEntity
import com.midj.app.data.SettingsRepository
import com.midj.core.lyrics.CtcViterbiAligner
import com.midj.core.lyrics.LrcLine
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LyricsSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Estado observable en tiempo real del alineador forzado CTC palabra por palabra. */
data class ForcedAlignmentState(
    val running: Boolean = false,
    val songId: Long = -1L,
    val progress: Float = 0f,
    val stageLabel: String = "",
    val errorMessage: String? = null,
)

/**
 * Motor de Alineación Forzada palabra por palabra (CTC Forced Aligner sobre `vocals.wav`) — Pulsar v1.6.3:
 *  - Lee `cacheDir/karaoke_stems/<songId>/vocals.wav` **por fragmentos en streaming** con
 *    `RandomAccessFile`, calculando al vuelo la envolvente RMS vocal cada `20 ms` (antes de la
 *    normalización media-0/varianza-1) para recortar silencios e islas vocales en palabras estiradas.
 *  - Detecta el `blankId` real desde `vocab.json` (`<pad>`, `<blank>`, `blank`, `|` o `0`) validando
 *    la correspondencia exacta con `[1, T, V]` y registra telemetría profunda (rango crudo, detección
 *    `log_softmax` vs `logits`, Top 5 tokens, transcripción greedy y métricas de Viterbi DP).
 *  - Carga el modelo ONNX vía [OnnxSessionFactory] respetando el acelerador elegido (`XNNPACK puro`
 *    o `NNAPI FP16 + XNNPACK`), siempre por ruta de archivo, y cierra `OrtSession` antes de Viterbi DP.
 */
class ForcedLyricsAligner(
    private val db: AppDatabase,
    private val modelManager: AiModelManager,
    private val diagnostics: AiDiagnosticsLogger,
    private val settings: SettingsRepository,
) {
    companion object {
        const val CTC_SAMPLE_RATE = 16_000
        private const val RMS_FRAME_SAMPLES = 320 // 20 ms exactos a 16,000 Hz
        private const val CHUNK_SECONDS = 24
        private const val CHUNK_SAMPLES = CTC_SAMPLE_RATE * CHUNK_SECONDS
        private const val MAX_AUDIO_SECONDS = 900 // 15 min
        private const val ANOMALOUS_GAP_MS = 25_000L
        private const val RAW_SAMPLE_ROWS_FOR_FORMAT_CHECK = 20
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(ForcedAlignmentState())
    val state: StateFlow<ForcedAlignmentState> = _state

    /**
     * Ejecuta alineación forzada CTC para [songId] usando su `vocals.wav` y la letra actual guardada en Room.
     *
     * @param continueDiagnosticLog Si es `true` (cuando se encadena tras «Preparar pista»), continúa
     *   el mismo reporte en [AiDiagnosticsLogger]; si es `false` (botón manual «Sincronizar con IA»),
     *   abre un nuevo reporte limpio.
     */
    fun alignSong(
        songId: Long,
        songTitle: String = "",
        continueDiagnosticLog: Boolean = false,
        onAligned: (String) -> Unit = {},
    ) {
        if (songId <= 0L) return
        val slot = OnnxModelSlot.WORD_ALIGNER_CTC
        if (!modelManager.isModelReady(slot)) {
            _state.value = ForcedAlignmentState(
                running = false,
                songId = songId,
                errorMessage = "Descarga el Alineador Palabra por Palabra (CTC) en Ajustes → Karaoke y Letras.",
            )
            return
        }
        val stems = modelManager.stemsForSong(songId)
        if (!stems.isComplete) {
            _state.value = ForcedAlignmentState(
                running = false,
                songId = songId,
                errorMessage = "Primero prepara la pista (Separador Vocal) para generar vocals.wav.",
            )
            return
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            var currentPhase = "Inicio alineación CTC"
            val aiPrefs = settings.offlineAiNow()
            val labelTitle = songTitle.ifBlank {
                runCatching { db.library().track(songId)?.title }.getOrNull().orEmpty().ifBlank { "Canción #$songId" }
            }
            if (continueDiagnosticLog) {
                diagnostics.ensureHeader(labelTitle, songId, "Alineación Forzada CTC")
            } else {
                diagnostics.startRun(labelTitle, songId, "Sincronización CTC (solo alineación)")
            }

            _state.value = ForcedAlignmentState(
                running = true,
                songId = songId,
                progress = 0.03f,
                stageLabel = "Leyendo letra y encabezado de vocals.wav…",
            )
            try {
                // 1. Obtener texto de la letra actual desde Room
                currentPhase = "Lectura de letra en Room"
                val existing = db.lyrics().get(songId)
                    ?: error("No hay letra guardada para esta canción.")
                val parsed = LrcParser.parse(existing.syncedLyrics, existing.plainLyrics, existing.instrumental)
                val rawLines: List<String> = when {
                    parsed.isSynced && parsed.lines.isNotEmpty() ->
                        parsed.lines.map { it.text.trim() }.filter { it.isNotEmpty() }
                    parsed.plainText.isNotBlank() ->
                        parsed.plainText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    else -> emptyList()
                }
                if (rawLines.isEmpty()) {
                    error("La letra actual está vacía o es instrumental.")
                }
                val inputWordCount = rawLines.sumOf { line ->
                    line.split(Regex("""\s+""")).count { it.isNotEmpty() }
                }

                // 2. Cargar vocabulario CTC desde vocab.json y resolver blankId inicial
                currentPhase = "Carga de vocab.json CTC"
                val vocabFile = modelManager.vocabFile(slot)
                val vocabJsonText = if (vocabFile != null && vocabFile.isFile) {
                    vocabFile.readText(Charsets.UTF_8)
                } else {
                    AiModelManager.DEFAULT_CTC_VOCAB_JSON
                }
                val vocab = parseVocabMap(vocabJsonText)
                val initialBlankRes = CtcViterbiAligner.detectBlankToken(vocab)
                ensureActive()

                // 3. Inspeccionar encabezado de vocals.wav (0 MB en RAM) y preparar lectura por fragmentos
                currentPhase = "Lectura encabezado vocals.wav"
                val wavMeta = parseWavHeader(stems.vocalsWav)
                val total16kSamples = ((wavMeta.totalFrames.toLong() * CTC_SAMPLE_RATE) / wavMeta.sampleRate)
                    .toInt()
                    .coerceAtLeast(0)
                if (total16kSamples < CTC_SAMPLE_RATE / 4) {
                    error("El archivo vocals.wav es demasiado corto.")
                }
                val audioDurationMs = (wavMeta.totalFrames.toDouble() / wavMeta.sampleRate.toDouble()) * 1000.0
                val totalChunks = ((total16kSamples + CHUNK_SAMPLES - 1) / CHUNK_SAMPLES).coerceAtLeast(1)
                _state.value = _state.value.copy(
                    progress = 0.10f,
                    stageLabel = "Cargando alineador CTC offline…",
                )
                ensureActive()

                // 4. Inferencia CTC ONNX leyendo vocals.wav por fragmentos de 24 s + cálculo RMS 20 ms
                currentPhase = "Carga sesión CTC"
                val modelFile = modelManager.modelFile(slot)
                val env = OrtEnvironment.getEnvironment()
                val allLogProbs = ArrayList<FloatArray>()
                val rmsAccumulator = FloatGrowable((total16kSamples / RMS_FRAME_SAMPLES) + 16)
                var inferenceMs = 0L
                var observedVocabV = 0

                // Estadísticas de salida cruda de la red neuronal
                var rawMin = Float.POSITIVE_INFINITY
                var rawMax = Float.NEGATIVE_INFINITY
                var rawSum = 0.0
                var rawCount = 0L
                val rawFormatSamples = ArrayList<FloatArray>(RAW_SAMPLE_ROWS_FOR_FORMAT_CHECK)
                var detectedAlreadyLogSoftmax: Boolean? = null

                RandomAccessFile(stems.vocalsWav, "r").use { raf ->
                    val wavReader = StreamingWavMono16kReader(raf, wavMeta)
                    val chunkBuf = FloatArray(CHUNK_SAMPLES)

                    OnnxSessionFactory.create(
                        env = env,
                        modelFile = modelFile,
                        accelerator = aiPrefs.onnxAccelerator,
                        threads = OnnxSessionFactory.DEFAULT_INTRA_OP_THREADS,
                    ).use { managed ->
                        currentPhase = "Inferencia CTC (${managed.activeProvider})"
                        diagnostics.logCtcStart(
                            modelFileName = modelFile.name,
                            provider = managed.activeProvider,
                            fallbackReason = managed.fallbackReason,
                            vocabSize = vocab.size,
                            blankId = initialBlankRes.blankId,
                            blankSymbol = initialBlankRes.symbol,
                            totalChunks = totalChunks,
                            audioDurationMs = audioDurationMs.toLong(),
                            totalLines = rawLines.size,
                            totalWords = inputWordCount,
                        )
                        val session = managed.session
                        val inputName = session.inputNames.first()
                        var logitRow = FloatArray(0)
                        val infStartMs = SystemClock.elapsedRealtime()

                        for (chunkIdx in 0 until totalChunks) {
                            coroutineContext.ensureActive()
                            val outStart = chunkIdx * CHUNK_SAMPLES
                            val len = minOf(CHUNK_SAMPLES, total16kSamples - outStart)
                            wavReader.readChunk16k(outStart, len, chunkBuf)

                            // Calcular envolvente RMS real cada 20 ms ANTES de normalizar media/varianza
                            appendRmsFrames20ms(chunkBuf, len, rmsAccumulator)

                            normalizeZeroMeanUnitVar(chunkBuf, len)

                            val inputBuffer = if (len == chunkBuf.size) {
                                FloatBuffer.wrap(chunkBuf)
                            } else {
                                FloatBuffer.wrap(chunkBuf.copyOf(len))
                            }
                            val shape = longArrayOf(1L, len.toLong())
                            OnnxTensor.createTensor(env, inputBuffer, shape).use { tensor ->
                                session.run(mapOf(inputName to tensor)).use { results ->
                                    val outTensor = results[0] as OnnxTensor
                                    val outShape = outTensor.info.shape
                                    val framesT = outShape.getOrNull(1)?.toInt() ?: 0
                                    val vocabV = outShape.getOrNull(2)?.toInt() ?: 0
                                    if (framesT > 0 && vocabV > 0) {
                                        if (observedVocabV == 0) observedVocabV = vocabV
                                        if (logitRow.size != vocabV) logitRow = FloatArray(vocabV)
                                        val fb = outTensor.floatBuffer
                                        for (t in 0 until framesT) {
                                            fb.get(logitRow)
                                            for (v in 0 until vocabV) {
                                                val rv = logitRow[v]
                                                if (rv.isFinite()) {
                                                    if (rv < rawMin) rawMin = rv
                                                    if (rv > rawMax) rawMax = rv
                                                    rawSum += rv.toDouble()
                                                    rawCount++
                                                }
                                            }
                                            if (rawFormatSamples.size < RAW_SAMPLE_ROWS_FOR_FORMAT_CHECK) {
                                                rawFormatSamples += logitRow.copyOf()
                                                if (rawFormatSamples.size == RAW_SAMPLE_ROWS_FOR_FORMAT_CHECK) {
                                                    detectedAlreadyLogSoftmax =
                                                        CtcViterbiAligner.isAlreadyLogSoftmax(rawFormatSamples)
                                                }
                                            }
                                            val rowLogProb = if (detectedAlreadyLogSoftmax == true) {
                                                logitRow.copyOf()
                                            } else {
                                                CtcViterbiAligner.logSoftmaxFrame(logitRow)
                                            }
                                            allLogProbs.add(rowLogProb)
                                        }
                                    }
                                }
                            }

                            val frac = (chunkIdx + 1).toFloat() / totalChunks.toFloat()
                            val pct = (12f + frac * 73f).coerceIn(12f, 85f)
                            _state.value = _state.value.copy(
                                progress = pct / 100f,
                                stageLabel = "Alineando voz (${pct.roundToInt()} %)…",
                            )
                        }
                        inferenceMs = (SystemClock.elapsedRealtime() - infStartMs).coerceAtLeast(1L)
                    }
                }
                ensureActive()

                if (allLogProbs.isEmpty()) {
                    error("El modelo CTC no devolvió probabilidades de fotograma válidas.")
                }

                // 5. Validar blankId contra la dimensión real V del tensor [1, T, V] y ejecutar Viterbi DP
                currentPhase = "Viterbi DP + Recorte por energía vocal"
                _state.value = _state.value.copy(
                    progress = 0.88f,
                    stageLabel = "Calculando y refinando marcas por palabra…",
                )
                val logProbsArray = allLogProbs.toTypedArray()
                val actualVocabV = observedVocabV.takeIf { it > 0 } ?: logProbsArray[0].size
                val blankRes = CtcViterbiAligner.detectBlankToken(vocab, outputVocabSize = actualVocabV)
                val rawIsLogSoftmax = detectedAlreadyLogSoftmax
                    ?: CtcViterbiAligner.isAlreadyLogSoftmax(rawFormatSamples)
                val rawMean = if (rawCount > 0L) (rawSum / rawCount.toDouble()).toFloat() else 0f
                val safeRawMin = if (rawMin.isFinite()) rawMin else 0f
                val safeRawMax = if (rawMax.isFinite()) rawMax else 0f

                val topTokens = CtcViterbiAligner.computeTopTokens(logProbsArray, vocab, topN = 5)
                val greedyTranscript = CtcViterbiAligner.greedyDecode(
                    logProbs = logProbsArray,
                    vocab = vocab,
                    blankId = blankRes.blankId,
                    maxChars = 80,
                )

                val frameDurationMs = audioDurationMs / logProbsArray.size.toDouble()
                val viterbiStartMs = SystemClock.elapsedRealtime()
                val alignedResult = CtcViterbiAligner.alignLinesWithMetrics(
                    rawLines = rawLines,
                    logProbs = logProbsArray,
                    vocab = vocab,
                    blankId = blankRes.blankId,
                    frameDurationMs = frameDurationMs,
                    baseOffsetMs = 0L,
                )
                val viterbiMs = (SystemClock.elapsedRealtime() - viterbiStartMs).coerceAtLeast(1L)

                // 6. Recorte de palabras estiradas e islas vocales por energía vocal RMS (20 ms/frame)
                val frameRms = rmsAccumulator.toFloatArray()
                val rmsFrameDurationMs = if (frameRms.isNotEmpty()) {
                    audioDurationMs / frameRms.size.toDouble()
                } else {
                    CtcViterbiAligner.DEFAULT_FRAME_DURATION_MS
                }
                val (trimmedAligned, trimStats) = CtcViterbiAligner.trimAlignedLinesByVocalEnergy(
                    lines = alignedResult.lines,
                    frameRms = frameRms,
                    frameDurationMs = rmsFrameDurationMs,
                    minWordDurationMs = CtcViterbiAligner.MIN_TRIMMED_WORD_MS,
                )

                val allFinalWords = trimmedAligned.flatMap { it.words }
                val firstWordMs = allFinalWords.firstOrNull()?.startMs
                val lastWordMs = allFinalWords.lastOrNull()?.endMs

                diagnostics.logCtcDone(
                    chunksProcessed = totalChunks,
                    inferenceMs = inferenceMs,
                    viterbiMs = viterbiMs,
                    totalFrames = logProbsArray.size,
                    outputVocabV = actualVocabV,
                    blankResolution = blankRes,
                    rawMin = safeRawMin,
                    rawMax = safeRawMax,
                    rawMean = rawMean,
                    rawIsLogSoftmax = rawIsLogSoftmax,
                    topTokens = topTokens,
                    greedyTranscript = greedyTranscript,
                    viterbiMetrics = alignedResult.metrics,
                    firstWordMs = firstWordMs,
                    lastWordMs = lastWordMs,
                    audioDurationMs = audioDurationMs.toLong(),
                )

                val lrcLines: List<LrcLine> = trimmedAligned
                    .filter { it.words.isNotEmpty() }
                    .map { it.toLrcLine() }

                val avgWordMs = if (allFinalWords.isNotEmpty()) {
                    allFinalWords.sumOf { (it.endMs - it.startMs).coerceAtLeast(0L) } / allFinalWords.size
                } else 0L

                val anomalousGaps = ArrayList<String>()
                for (i in 1 until allFinalWords.size) {
                    val gap = allFinalWords[i].startMs - allFinalWords[i - 1].endMs
                    if (gap > ANOMALOUS_GAP_MS) {
                        anomalousGaps += "${gap / 1000L}s entre «${allFinalWords[i - 1].text}» y «${allFinalWords[i].text}» " +
                            "(${AiDiagnosticsLogger.formatLrcMmSs(allFinalWords[i - 1].endMs)}→${AiDiagnosticsLogger.formatLrcMmSs(allFinalWords[i].startMs)})"
                    }
                }

                diagnostics.logCoherenceAndTrim(
                    totalLines = rawLines.size,
                    alignedLines = lrcLines.size,
                    totalWords = inputWordCount,
                    alignedWords = allFinalWords.size,
                    avgWordMs = avgWordMs,
                    stats = trimStats,
                    anomalousGaps = anomalousGaps,
                )

                if (lrcLines.isEmpty()) {
                    error("No se pudieron alinear palabras con la pista vocal.")
                }

                // 7. Serializar Enhanced LRC y guardar permanentemente en Room (isManualSelection = true, offsetMs = 0L)
                currentPhase = "Guardado Enhanced LRC en Room"
                val enhancedLrc = LrcParser.serializeEnhancedLrc(lrcLines)
                val plainOut = lrcLines.joinToString("\n") { it.text }
                db.lyrics().upsert(
                    LyricsEntity(
                        trackId = songId,
                        syncedLyrics = enhancedLrc,
                        plainLyrics = plainOut,
                        source = LyricsSource.AI_CTC_ALIGNED.name,
                        instrumental = false,
                        updatedAt = System.currentTimeMillis(),
                        offsetMs = 0L,
                        isManualSelection = true,
                    )
                )

                _state.value = ForcedAlignmentState(
                    running = false,
                    songId = songId,
                    progress = 1f,
                    stageLabel = "Sincronizado palabra por palabra",
                )
                onAligned(enhancedLrc)
            } catch (_: CancellationException) {
                diagnostics.logCancelled(currentPhase)
                _state.value = ForcedAlignmentState(running = false)
            } catch (t: Throwable) {
                diagnostics.logError(currentPhase, t)
                _state.value = ForcedAlignmentState(
                    running = false,
                    songId = songId,
                    errorMessage = "Error al alinear con IA: ${t.message ?: "modelo incompatible"}",
                )
            } finally {
                activeJob = null
            }
        }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
        _state.value = ForcedAlignmentState(running = false)
    }

    private fun appendRmsFrames20ms(chunk: FloatArray, len: Int, out: FloatGrowable) {
        var pos = 0
        while (pos < len) {
            val end = minOf(pos + RMS_FRAME_SAMPLES, len)
            val count = end - pos
            var sumSq = 0.0
            for (i in pos until end) {
                val s = chunk[i].toDouble()
                sumSq += s * s
            }
            out.add(sqrt(sumSq / count.coerceAtLeast(1)).toFloat())
            pos = end
        }
    }

    private fun parseVocabMap(jsonText: String): Map<String, Int> {
        val obj = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull()
            ?: json.parseToJsonElement(AiModelManager.DEFAULT_CTC_VOCAB_JSON).jsonObject
        val map = LinkedHashMap<String, Int>(obj.size)
        for ((k, v) in obj) {
            val id = v.jsonPrimitive.intOrNull ?: continue
            map[k] = id
        }
        return map
    }

    private data class WavMeta(
        val sampleRate: Int,
        val channels: Int,
        val dataOffset: Long,
        val totalFrames: Int,
    )

    private fun parseWavHeader(wavFile: File): WavMeta {
        RandomAccessFile(wavFile, "r").use { raf ->
            val fileLen = raf.length()
            if (fileLen <= 44L) return WavMeta(44_100, 2, 44L, 0)
            var sampleRate = 44_100
            var channels = 2
            var dataOffset = 44L
            var dataBytes = fileLen - 44L

            var pos = 12L
            val hdr = ByteArray(8)
            while (pos + 8L <= fileLen) {
                raf.seek(pos)
                raf.readFully(hdr)
                val id = String(hdr, 0, 4, Charsets.US_ASCII)
                val size = ByteBuffer.wrap(hdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                if (id == "fmt " && size >= 16L) {
                    val fmt = ByteArray(16)
                    raf.readFully(fmt)
                    val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                    bb.short // format
                    channels = bb.short.toInt().coerceAtLeast(1)
                    sampleRate = bb.int.coerceAtLeast(8000)
                } else if (id == "data") {
                    dataOffset = pos + 8L
                    dataBytes = minOf(size, (fileLen - dataOffset).coerceAtLeast(0L))
                    break
                }
                pos += 8L + size + (size and 1L)
            }

            val frameBytes = channels * 2
            val maxFrames = sampleRate * MAX_AUDIO_SECONDS
            val totalFrames = (dataBytes / frameBytes).toInt().coerceIn(0, maxFrames)
            return WavMeta(sampleRate, channels, dataOffset, totalFrames)
        }
    }

    /**
     * Lector en streaming de `vocals.wav` que mezcla a mono y remuestrea a `16,000 Hz` por fragmentos
     * usando una ventana deslizante fija de 16,384 muestras (~64 KB) sin cargar todo el WAV en RAM.
     */
    private class StreamingWavMono16kReader(
        private val raf: RandomAccessFile,
        private val meta: WavMeta,
    ) {
        private val frameBytes = meta.channels * 2
        private val ratio = meta.sampleRate.toDouble() / CTC_SAMPLE_RATE.toDouble()
        private val lastSrcIdx = (meta.totalFrames - 1).coerceAtLeast(0)

        private val ioBuf = ByteArray(64 * 1024)
        private val windowMono = FloatArray(16_384)
        private var windowStart = -1
        private var windowCount = 0

        fun readChunk16k(outStart: Int, outLen: Int, dst: FloatArray) {
            if (meta.totalFrames <= 0) {
                dst.fill(0f, 0, outLen)
                return
            }
            if (meta.sampleRate == CTC_SAMPLE_RATE) {
                for (j in 0 until outLen) {
                    val idx = (outStart + j).coerceIn(0, lastSrcIdx)
                    dst[j] = sampleAt(idx)
                }
                return
            }
            for (j in 0 until outLen) {
                val p = (outStart + j) * ratio
                val i0 = p.toInt().coerceIn(0, lastSrcIdx)
                val i1 = (i0 + 1).coerceAtMost(lastSrcIdx)
                val frac = (p - i0).toFloat()
                val s0 = sampleAt(i0)
                val s1 = if (i1 == i0) s0 else sampleAt(i1)
                dst[j] = s0 + (s1 - s0) * frac
            }
        }

        private fun sampleAt(frameIdx: Int): Float {
            if (windowStart >= 0 && frameIdx >= windowStart && frameIdx < windowStart + windowCount) {
                return windowMono[frameIdx - windowStart]
            }
            refillWindow(frameIdx)
            val rel = frameIdx - windowStart
            return if (rel in 0 until windowCount) windowMono[rel] else 0f
        }

        private fun refillWindow(startFrame: Int) {
            val clampedStart = startFrame.coerceIn(0, lastSrcIdx)
            val wantFrames = minOf(windowMono.size, meta.totalFrames - clampedStart)
            raf.seek(meta.dataOffset + clampedStart.toLong() * frameBytes)
            var filled = 0
            while (filled < wantFrames) {
                val remainBytes = (wantFrames - filled) * frameBytes
                val wantBytes = minOf(ioBuf.size, remainBytes)
                val alignedWant = (wantBytes / frameBytes) * frameBytes
                if (alignedWant <= 0) break
                val r = raf.read(ioBuf, 0, alignedWant)
                if (r <= 0) break
                val gotFrames = r / frameBytes
                var off = 0
                for (i in 0 until gotFrames) {
                    var sum = 0f
                    for (c in 0 until meta.channels) {
                        val lo = ioBuf[off].toInt() and 0xFF
                        val hi = ioBuf[off + 1].toInt()
                        val s = ((hi shl 8) or lo).toShort()
                        sum += s / 32768f
                        off += 2
                    }
                    windowMono[filled++] = sum / meta.channels
                }
            }
            windowStart = clampedStart
            windowCount = filled
        }
    }

    private class FloatGrowable(initialCapacity: Int) {
        private var arr = FloatArray(initialCapacity.coerceAtLeast(256))
        var size: Int = 0
            private set

        fun add(v: Float) {
            if (size >= arr.size) {
                arr = arr.copyOf((arr.size + (arr.size ushr 1)).coerceAtLeast(size + 256))
            }
            arr[size++] = v
        }

        fun toFloatArray(): FloatArray = if (size == arr.size) arr else arr.copyOf(size)
    }

    private fun normalizeZeroMeanUnitVar(x: FloatArray, len: Int) {
        if (len <= 0) return
        var sum = 0.0
        for (i in 0 until len) sum += x[i]
        val mean = (sum / len).toFloat()
        var varSum = 0.0
        for (i in 0 until len) {
            val d = x[i] - mean
            x[i] = d
            varSum += (d * d).toDouble()
        }
        val std = sqrt(varSum / len + 1e-7).toFloat()
        if (std > 1e-5f) {
            val inv = 1f / std
            for (i in 0 until len) x[i] *= inv
        }
    }
}
