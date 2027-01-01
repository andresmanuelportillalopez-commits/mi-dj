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
 * Motor de Alineación Forzada palabra por palabra (CTC Forced Aligner sobre `vocals.wav`) — Pulsar v1.6:
 *  - Lee `cacheDir/karaoke_stems/<songId>/vocals.wav` en modo solo lectura, mezcla a mono y remuestrea
 *    a `16,000 Hz` con normalización media-0/varianza-1 (formato estándar Wav2Vec2 / MMS-300M).
 *  - Ejecuta `OrtSession` en `Dispatchers.Default` por bloques de 24 s (RAM controlada), calcula
 *    `logProbs[T][V]` y ejecuta [CtcViterbiAligner] para recuperar `[startMs, endMs]` exactos por palabra.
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
                stageLabel = "Leyendo letra y vocals.wav…",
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

                // 3. Leer vocals.wav y remuestrear a 16,000 Hz mono (0.03 -> 0.15)
                val mono16k = readWavToMono16k(stems.vocalsWav)
                if (mono16k.size < CTC_SAMPLE_RATE / 4) {
                    error("El archivo vocals.wav es demasiado corto.")
                }
                val audioDurationMs = (mono16k.size.toDouble() / CTC_SAMPLE_RATE.toDouble()) * 1000.0
                _state.value = _state.value.copy(
                    progress = 0.15f,
                    stageLabel = "Cargando alineador CTC offline…",
                )
                ensureActive()

                // 4. Ejecutar inferencia CTC ONNX por bloques de 24 s (0.15 -> 0.85)
                val env = OrtEnvironment.getEnvironment()
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                val allLogProbs = ArrayList<FloatArray>()

                OrtSession.SessionOptions().use { opts ->
                    opts.setIntraOpNumThreads(cores)
                    opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    env.createSession(modelManager.modelFile(slot).absolutePath, opts).use { session ->
                        val inputName = session.inputNames.first()
                        val totalSamples = mono16k.size
                        val totalChunks = ((totalSamples + CHUNK_SAMPLES - 1) / CHUNK_SAMPLES).coerceAtLeast(1)

                        for (chunkIdx in 0 until totalChunks) {
                            coroutineContext.ensureActive()
                            val start = chunkIdx * CHUNK_SAMPLES
                            val len = minOf(CHUNK_SAMPLES, totalSamples - start)
                            val chunk = FloatArray(len)
                            System.arraycopy(mono16k, start, chunk, 0, len)
                            normalizeZeroMeanUnitVar(chunk)

                            val shape = longArrayOf(1L, len.toLong())
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(chunk), shape).use { tensor ->
                                session.run(mapOf(inputName to tensor)).use { results ->
                                    val outTensor = results[0] as OnnxTensor
                                    val outShape = outTensor.info.shape
                                    val framesT = outShape.getOrNull(1)?.toInt() ?: 0
                                    val vocabV = outShape.getOrNull(2)?.toInt() ?: 0
                                    if (framesT > 0 && vocabV > 0) {
                                        val fb = outTensor.floatBuffer
                                        val row = FloatArray(vocabV)
                                        for (t in 0 until framesT) {
                                            fb.get(row)
                                            allLogProbs.add(CtcViterbiAligner.logSoftmaxFrame(row))
                                        }
                                    }
                                }
                            }

                            val frac = (chunkIdx + 1).toFloat() / totalChunks.toFloat()
                            val pct = (15f + frac * 70f).coerceIn(15f, 85f)
                            _state.value = _state.value.copy(
                                progress = pct / 100f,
                                stageLabel = "Alineando voz (${pct.roundToInt()} %)…",
                            )
                        }
                    }
                }
                ensureActive()

                if (allLogProbs.isEmpty()) {
                    error("El modelo CTC no devolvió probabilidades de fotograma válidas.")
                }

                // 5. Ejecutar Viterbi DP sobre la matriz logProbs[T][V] (0.85 -> 0.96)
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

    /** Lee `vocals.wav` (PCM 16-bit estéreo o mono) en modo solo lectura y lo remuestrea a 16 kHz mono. */
    private fun readWavToMono16k(wavFile: File): FloatArray {
        RandomAccessFile(wavFile, "r").use { raf ->
            val fileLen = raf.length()
            if (fileLen <= 44L) return FloatArray(0)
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
            if (totalFrames <= 0) return FloatArray(0)

            val monoSrc = FloatArray(totalFrames)
            raf.seek(dataOffset)
            val ioBuf = ByteArray(64 * 1024)
            var frameIdx = 0
            while (frameIdx < totalFrames) {
                val wantBytes = minOf(ioBuf.size, (totalFrames - frameIdx) * frameBytes)
                val alignedWant = (wantBytes / frameBytes) * frameBytes
                if (alignedWant <= 0) break
                val r = raf.read(ioBuf, 0, alignedWant)
                if (r <= 0) break
                val gotFrames = r / frameBytes
                var off = 0
                for (i in 0 until gotFrames) {
                    var sum = 0f
                    for (c in 0 until channels) {
                        val lo = ioBuf[off].toInt() and 0xFF
                        val hi = ioBuf[off + 1].toInt()
                        val s = ((hi shl 8) or lo).toShort()
                        sum += s / 32768f
                        off += 2
                    }
                    monoSrc[frameIdx++] = sum / channels
                }
            }

            if (sampleRate == CTC_SAMPLE_RATE) return monoSrc
            val outLen = ((monoSrc.size.toLong() * CTC_SAMPLE_RATE) / sampleRate).toInt().coerceAtLeast(1)
            val out = FloatArray(outLen)
            val ratio = sampleRate.toDouble() / CTC_SAMPLE_RATE.toDouble()
            val lastIdx = monoSrc.lastIndex
            for (i in 0 until outLen) {
                val p = i * ratio
                val i0 = p.toInt().coerceIn(0, lastIdx)
                val i1 = (i0 + 1).coerceAtMost(lastIdx)
                val f = (p - i0).toFloat()
                out[i] = monoSrc[i0] + (monoSrc[i1] - monoSrc[i0]) * f
            }
            return out
        }
    }

    private fun normalizeZeroMeanUnitVar(x: FloatArray) {
        if (x.isEmpty()) return
        var sum = 0.0
        for (v in x) sum += v
        val mean = (sum / x.size).toFloat()
        var varSum = 0.0
        for (i in x.indices) {
            val d = x[i] - mean
            x[i] = d
            varSum += (d * d).toDouble()
        }
        val std = sqrt(varSum / x.size + 1e-7).toFloat()
        if (std > 1e-5f) {
            val inv = 1f / std
            for (i in x.indices) x[i] *= inv
        }
    }
}
