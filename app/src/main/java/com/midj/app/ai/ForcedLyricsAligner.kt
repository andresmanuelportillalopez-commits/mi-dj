package com.midj.app.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.midj.app.data.AppDatabase
import com.midj.app.data.LyricsEntity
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
 * Motor de Alineación Forzada palabra por palabra (CTC Forced Aligner sobre `vocals.wav`) — Pulsar v1.6.1:
 *  - Lee `cacheDir/karaoke_stems/<songId>/vocals.wav` **por fragmentos en streaming** con
 *    `RandomAccessFile` (ventana de lectura de 64 KB + 1 búfer reutilizable de 24 s = 1.5 MB),
 *    sin cargar jamás todo `vocals.wav` en RAM.
 *  - Carga el modelo ONNX siempre por ruta (`modelFile.absolutePath`, memoria nativa C++) y cierra
 *    `OrtSession` antes de ejecutar Viterbi DP.
 *  - Serializa a **Enhanced LRC** (`[mm:ss.xx] <mm:ss.xx>palabra<mm:ss.xx>`) y lo guarda en Room
 *    con `isManualSelection = true` y `offsetMs = 0L` para sincronía permanente sin *Tap-to-Sync*.
 */
class ForcedLyricsAligner(
    private val db: AppDatabase,
    private val modelManager: AiModelManager,
) {
    companion object {
        const val CTC_SAMPLE_RATE = 16_000
        private const val CHUNK_SECONDS = 24
        private const val CHUNK_SAMPLES = CTC_SAMPLE_RATE * CHUNK_SECONDS
        private const val MAX_AUDIO_SECONDS = 900 // 15 min
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(ForcedAlignmentState())
    val state: StateFlow<ForcedAlignmentState> = _state

    /**
     * Ejecuta alineación forzada CTC para [songId] usando su `vocals.wav` y la letra actual guardada en Room.
     * Al terminar guarda el Enhanced LRC en `lyrics_cache` (`isManualSelection = true`, `offsetMs = 0L`)
     * e invoca [onAligned] con el texto Enhanced LRC generado.
     */
    fun alignSong(
        songId: Long,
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
            _state.value = ForcedAlignmentState(
                running = true,
                songId = songId,
                progress = 0.03f,
                stageLabel = "Leyendo letra y encabezado de vocals.wav…",
            )
            try {
                // 1. Obtener texto de la letra actual desde Room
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

                // 2. Cargar vocabulario CTC desde vocab.json
                val vocabFile = modelManager.vocabFile(slot)
                val vocabJsonText = if (vocabFile != null && vocabFile.isFile) {
                    vocabFile.readText(Charsets.UTF_8)
                } else {
                    AiModelManager.DEFAULT_CTC_VOCAB_JSON
                }
                val (vocab, blankId) = parseVocab(vocabJsonText)
                ensureActive()

                // 3. Inspeccionar encabezado de vocals.wav (0 MB en RAM) y preparar lectura por fragmentos
                val wavMeta = parseWavHeader(stems.vocalsWav)
                val total16kSamples = ((wavMeta.totalFrames.toLong() * CTC_SAMPLE_RATE) / wavMeta.sampleRate)
                    .toInt()
                    .coerceAtLeast(0)
                if (total16kSamples < CTC_SAMPLE_RATE / 4) {
                    error("El archivo vocals.wav es demasiado corto.")
                }
                val audioDurationMs = (wavMeta.totalFrames.toDouble() / wavMeta.sampleRate.toDouble()) * 1000.0
                _state.value = _state.value.copy(
                    progress = 0.10f,
                    stageLabel = "Cargando alineador CTC offline…",
                )
                ensureActive()

                // 4. Inferencia CTC ONNX leyendo vocals.wav por fragmentos de 24 s (reutilizando 1 búfer de 1.5 MB)
                val env = OrtEnvironment.getEnvironment()
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                val allLogProbs = ArrayList<FloatArray>()

                RandomAccessFile(stems.vocalsWav, "r").use { raf ->
                    val wavReader = StreamingWavMono16kReader(raf, wavMeta)
                    val chunkBuf = FloatArray(CHUNK_SAMPLES)
                    val totalChunks = ((total16kSamples + CHUNK_SAMPLES - 1) / CHUNK_SAMPLES).coerceAtLeast(1)

                    OrtSession.SessionOptions().use { opts ->
                        opts.setIntraOpNumThreads(cores)
                        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        env.createSession(modelManager.modelFile(slot).absolutePath, opts).use { session ->
                            val inputName = session.inputNames.first()
                            var logitRow = FloatArray(0)

                            for (chunkIdx in 0 until totalChunks) {
                                coroutineContext.ensureActive()
                                val outStart = chunkIdx * CHUNK_SAMPLES
                                val len = minOf(CHUNK_SAMPLES, total16kSamples - outStart)
                                wavReader.readChunk16k(outStart, len, chunkBuf)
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
                                            if (logitRow.size != vocabV) logitRow = FloatArray(vocabV)
                                            val fb = outTensor.floatBuffer
                                            for (t in 0 until framesT) {
                                                fb.get(logitRow)
                                                allLogProbs.add(CtcViterbiAligner.logSoftmaxFrame(logitRow))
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
                        }
                    }
                }
                ensureActive()

                if (allLogProbs.isEmpty()) {
                    error("El modelo CTC no devolvió probabilidades de fotograma válidas.")
                }

                // 5. Ejecutar Viterbi DP sobre la matriz logProbs[T][V] (con OrtSession ya cerrada)
                _state.value = _state.value.copy(
                    progress = 0.88f,
                    stageLabel = "Calculando marcas exactas por palabra…",
                )
                val frameDurationMs = audioDurationMs / allLogProbs.size.toDouble()
                val aligned = CtcViterbiAligner.alignLines(
                    rawLines = rawLines,
                    logProbs = allLogProbs.toTypedArray(),
                    vocab = vocab,
                    blankId = blankId,
                    frameDurationMs = frameDurationMs,
                    baseOffsetMs = 0L,
                )

                val lrcLines: List<LrcLine> = aligned
                    .filter { it.words.isNotEmpty() }
                    .map { it.toLrcLine() }
                if (lrcLines.isEmpty()) {
                    error("No se pudieron alinear palabras con la pista vocal.")
                }

                // 6. Serializar Enhanced LRC y guardar permanentemente en Room (isManualSelection = true, offsetMs = 0L)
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
                _state.value = ForcedAlignmentState(running = false)
            } catch (t: Throwable) {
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

    private fun parseVocab(jsonText: String): Pair<Map<String, Int>, Int> {
        val obj = runCatching { json.parseToJsonElement(jsonText).jsonObject }.getOrNull()
            ?: json.parseToJsonElement(AiModelManager.DEFAULT_CTC_VOCAB_JSON).jsonObject
        val map = HashMap<String, Int>(obj.size)
        for ((k, v) in obj) {
            val id = v.jsonPrimitive.intOrNull ?: continue
            map[k] = id
        }
        val blankId = map["<pad>"] ?: map["<blk>"] ?: map["<blank>"] ?: map["[PAD]"] ?: 0
        return map to blankId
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
