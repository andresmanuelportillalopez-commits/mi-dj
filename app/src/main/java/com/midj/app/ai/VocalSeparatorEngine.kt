package com.midj.app.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import com.midj.core.audio.MdxStftProcessor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** Estado observable en vivo del proceso de separación vocal offline. */
data class VocalSeparationState(
    val running: Boolean = false,
    val songId: Long = -1L,
    val songTitle: String = "",
    val progress: Float = 0f,
    val stageLabel: String = "",
    val errorMessage: String? = null,
)

/**
 * Motor de Separación Vocal Offline (`UVR-MDX-NET` vía ONNX Runtime Android):
 *  - Lee el archivo original (`.flac`, `.mp3`, `.m4a`, `.wav`, `.ogg`) estrictamente en modo
 *    solo lectura (`MediaExtractor` + `MediaCodec`) a PCM estéreo `44,100 Hz` en `Dispatchers.Default`.
 *  - Jamás modifica, mueve ni borra el archivo original del usuario.
 *  - Ejecuta STFT -> `OrtSession` (`UVR-MDX-NET`) -> iSTFT por segmentos con *overlap-add* suave
 *    para controlar la RAM y eliminar artefactos en bordes.
 *  - Emite progreso `0%–100%` cancelable y guarda `instrumental.wav` y `vocals.wav` en
 *    `cacheDir/karaoke_stems/<songId>/`, aplicando la política LRU (máx. 15 canciones).
 */
class VocalSeparatorEngine(
    private val context: Context,
    private val modelManager: AiModelManager,
) {
    companion object {
        const val TARGET_SAMPLE_RATE = 44_100
        private const val DEFAULT_HOP_SIZE = 1024
        private const val OVERLAP_RATIO = 0.25f
        private const val MAX_DECODE_MINUTES = 15
        private const val MAX_SAMPLES_PER_CHANNEL = TARGET_SAMPLE_RATE * 60 * MAX_DECODE_MINUTES
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(VocalSeparationState())
    val state: StateFlow<VocalSeparationState> = _state

    /**
     * Inicia la separación vocal offline para [songId] (cancelable).
     * Invoca [onFinished] en el hilo de trabajo si terminó correctamente.
     */
    fun separateSong(
        songId: Long,
        songTitle: String,
        sourceUri: Uri,
        onFinished: (StemFiles) -> Unit = {},
    ) {
        if (songId <= 0L) return
        if (modelManager.hasReadyStems(songId)) {
            modelManager.touchStems(songId)
            onFinished(modelManager.stemsForSong(songId))
            return
        }
        val slot = OnnxModelSlot.VOCAL_SEPARATOR
        if (!modelManager.isModelReady(slot)) {
            _state.value = VocalSeparationState(
                running = false,
                songId = songId,
                songTitle = songTitle,
                errorMessage = "Descarga primero el modelo Separador Vocal en Ajustes → Karaoke y Letras.",
            )
            return
        }

        activeJob?.cancel()
        activeJob = scope.launch {
            _state.value = VocalSeparationState(
                running = true,
                songId = songId,
                songTitle = songTitle,
                progress = 0.02f,
                stageLabel = "Decodificando audio (solo lectura)…",
            )
            try {
                // 1. Decodificar archivo original en modo solo lectura a estéreo 44,100 Hz (0 % -> 15 %)
                val (origL, origR) = decodeToStereo44k(sourceUri) { p ->
                    _state.value = _state.value.copy(
                        progress = (0.02f + p * 0.13f).coerceIn(0.02f, 0.15f),
                        stageLabel = "Decodificando audio (solo lectura)…",
                    )
                }
                ensureActive()
                val totalFrames = origL.size
                if (totalFrames < TARGET_SAMPLE_RATE / 4) {
                    error("El archivo de audio es demasiado corto o no se pudo decodificar.")
                }

                // 2. Abrir sesión ONNX Runtime con hilos controlados para ARM64 (Xiaomi 15T)
                _state.value = _state.value.copy(
                    progress = 0.16f,
                    stageLabel = "Cargando motor UVR-MDX-NET…",
                )
                val modelFile = modelManager.modelFile(slot)
                val env = OrtEnvironment.getEnvironment()
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                val (instL, instR, vocL, vocR) = OrtSession.SessionOptions().use { opts ->
                    opts.setIntraOpNumThreads(cores)
                    opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    env.createSession(modelFile.absolutePath, opts).use { session ->
                        runMdxInferenceOverlapAdd(
                            env = env,
                            session = session,
                            origL = origL,
                            origR = origR,
                            outputsInstrumental = slot.outputsInstrumental,
                        ) { frac ->
                            val pct = (16f + frac * 76f).coerceIn(16f, 92f)
                            _state.value = _state.value.copy(
                                progress = pct / 100f,
                                stageLabel = "Separando voz (${pct.roundToInt()} %)…",
                            )
                        }
                    }
                }
                ensureActive()

                // 3. Escribir instrumental.wav y vocals.wav de forma atómica en caché privada (92 % -> 100 %)
                _state.value = _state.value.copy(
                    progress = 0.93f,
                    stageLabel = "Guardando pistas separadas…",
                )
                val stemFiles = modelManager.stemsForSong(songId)
                stemFiles.dir.mkdirs()

                val tmpInst = File(stemFiles.dir, "instrumental.wav.tmp")
                val tmpVoc = File(stemFiles.dir, "vocals.wav.tmp")
                try {
                    writeStereoWav16(tmpInst, instL, instR, TARGET_SAMPLE_RATE)
                    _state.value = _state.value.copy(progress = 0.96f)
                    writeStereoWav16(tmpVoc, vocL, vocR, TARGET_SAMPLE_RATE)

                    stemFiles.instrumentalWav.delete()
                    stemFiles.vocalsWav.delete()
                    check(tmpInst.renameTo(stemFiles.instrumentalWav)) { "No se pudo guardar instrumental.wav" }
                    check(tmpVoc.renameTo(stemFiles.vocalsWav)) { "No se pudo guardar vocals.wav" }
                } catch (e: Throwable) {
                    tmpInst.delete()
                    tmpVoc.delete()
                    throw e
                }

                modelManager.touchStems(songId)
                modelManager.enforceStemCacheLru(protectedSongIds = setOf(songId))

                _state.value = VocalSeparationState(
                    running = false,
                    songId = songId,
                    songTitle = songTitle,
                    progress = 1f,
                    stageLabel = "Listo",
                )
                onFinished(stemFiles)
            } catch (_: CancellationException) {
                // Limpiar temporales si se canceló
                val dir = modelManager.stemsForSong(songId).dir
                File(dir, "instrumental.wav.tmp").delete()
                File(dir, "vocals.wav.tmp").delete()
                _state.value = VocalSeparationState(running = false)
            } catch (t: Throwable) {
                _state.value = VocalSeparationState(
                    running = false,
                    songId = songId,
                    songTitle = songTitle,
                    errorMessage = "Error al separar la voz: ${t.message ?: "formato no compatible"}",
                )
            } finally {
                activeJob = null
            }
        }
    }

    fun cancel() {
        activeJob?.cancel()
        activeJob = null
        _state.value = VocalSeparationState(running = false)
    }

    fun clearError() {
        if (!_state.value.running && _state.value.errorMessage != null) {
            _state.value = VocalSeparationState()
        }
    }

    /**
     * Ejecuta inferencia UVR-MDX-NET por segmentos con *overlap-add* cosenoidal para cero saltos
     * y control estricto de memoria.
     */
    private suspend fun runMdxInferenceOverlapAdd(
        env: OrtEnvironment,
        session: OrtSession,
        origL: FloatArray,
        origR: FloatArray,
        outputsInstrumental: Boolean,
        onProgress: (Float) -> Unit,
    ): QuadFloatArrays {
        val inputName = session.inputNames.first()
        val info = session.inputInfo[inputName]?.info as? TensorInfo
        val rawShape = info?.shape ?: longArrayOf(1L, 4L, 3072L, 256L)

        val dimF = rawShape.getOrNull(2)?.toInt()?.takeIf { it > 0 } ?: 3072
        val dimT = rawShape.getOrNull(3)?.toInt()?.takeIf { it > 0 } ?: 256
        val nFft = when (dimF) {
            2048 -> 4096
            3072 -> 6144
            4096 -> 8192
            else -> (dimF * 2).coerceAtLeast(1024)
        }

        val stft = MdxStftProcessor(nFft = nFft, hopSize = DEFAULT_HOP_SIZE, dimF = dimF, dimT = dimT)
        val segLen = stft.segmentSamples
        val overlap = (segLen * OVERLAP_RATIO).toInt().coerceIn(DEFAULT_HOP_SIZE, segLen / 2)
        val step = (segLen - overlap).coerceAtLeast(DEFAULT_HOP_SIZE)
        val total = origL.size

        // Ventana de fundido trapezoidal con bordes cosenoidales para overlap-add limpio
        val fadeWindow = FloatArray(segLen) { i ->
            when {
                i < overlap -> (0.5 - 0.5 * cos(PI * i / overlap)).toFloat()
                i >= segLen - overlap -> (0.5 - 0.5 * cos(PI * (segLen - 1 - i) / overlap)).toFloat()
                else -> 1f
            }
        }

        val outModelL = FloatArray(total)
        val outModelR = FloatArray(total)
        val weightAcc = FloatArray(total)

        val segStarts = ArrayList<Int>()
        var pos = 0
        while (pos < total) {
            segStarts.add(pos)
            if (pos + segLen >= total) break
            pos += step
        }
        val numSegs = segStarts.size.coerceAtLeast(1)
        val segL = FloatArray(segLen)
        val segR = FloatArray(segLen)
        val tensorShape = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())

        for ((segIdx, start) in segStarts.withIndex()) {
            coroutineContext.ensureActive()
            val copyCount = minOf(segLen, total - start)
            System.arraycopy(origL, start, segL, 0, copyCount)
            System.arraycopy(origR, start, segR, 0, copyCount)
            if (copyCount < segLen) {
                segL.fill(0f, copyCount, segLen)
                segR.fill(0f, copyCount, segLen)
            }

            val inputTensorData = stft.stftToMdxTensor(segL, segR)
            val outputFlat = OnnxTensor.createTensor(env, FloatBuffer.wrap(inputTensorData), tensorShape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { results ->
                    val outTensor = results[0] as OnnxTensor
                    val fb = outTensor.floatBuffer
                    val arr = FloatArray(fb.remaining())
                    fb.get(arr)
                    arr
                }
            }

            val (recL, recR) = stft.mdxTensorToStereo(outputFlat)
            for (i in 0 until copyCount) {
                val w = if (numSegs == 1) 1f else {
                    when {
                        segIdx == 0 && i < overlap -> 1f
                        segIdx == numSegs - 1 && i >= copyCount - overlap -> 1f
                        else -> fadeWindow[i]
                    }
                }
                val dst = start + i
                outModelL[dst] += recL[i] * w
                outModelR[dst] += recR[i] * w
                weightAcc[dst] += w
            }
            onProgress((segIdx + 1).toFloat() / numSegs.toFloat())
        }

        // Normalizar overlap-add y calcular el stem complementario exacto (mix = instrumental + vocals)
        val instL = FloatArray(total)
        val instR = FloatArray(total)
        val vocL = FloatArray(total)
        val vocR = FloatArray(total)
        for (i in 0 until total) {
            val w = weightAcc[i]
            val mL = if (w > 1e-5f) (outModelL[i] / w).coerceIn(-1.2f, 1.2f) else 0f
            val mR = if (w > 1e-5f) (outModelR[i] / w).coerceIn(-1.2f, 1.2f) else 0f
            if (outputsInstrumental) {
                instL[i] = mL.coerceIn(-1f, 1f)
                instR[i] = mR.coerceIn(-1f, 1f)
                vocL[i] = (origL[i] - mL).coerceIn(-1f, 1f)
                vocR[i] = (origR[i] - mR).coerceIn(-1f, 1f)
            } else {
                vocL[i] = mL.coerceIn(-1f, 1f)
                vocR[i] = mR.coerceIn(-1f, 1f)
                instL[i] = (origL[i] - mL).coerceIn(-1f, 1f)
                instR[i] = (origR[i] - mR).coerceIn(-1f, 1f)
            }
        }
        return QuadFloatArrays(instL, instR, vocL, vocR)
    }

    private data class QuadFloatArrays(
        val instL: FloatArray,
        val instR: FloatArray,
        val vocL: FloatArray,
        val vocR: FloatArray,
    )

    /**
     * Decodifica cualquier pista (FLAC, MP3, M4A, WAV, OGG) en modo solo lectura con
     * `MediaExtractor` + `MediaCodec` hacia PCM estéreo `44,100 Hz` (`FloatArray` L y R).
     */
    private suspend fun decodeToStereo44k(
        uri: Uri,
        onProgress: (Float) -> Unit,
    ): Pair<FloatArray, FloatArray> {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIdx = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    trackFormat = fmt
                    break
                }
            }
            if (audioTrackIdx < 0 || trackFormat == null) {
                error("No se encontró ninguna pista de audio legible.")
            }
            extractor.selectTrack(audioTrackIdx)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
            val durationUs = if (trackFormat.containsKey(MediaFormat.KEY_DURATION)) {
                trackFormat.getLong(MediaFormat.KEY_DURATION)
            } else 0L

            var srcSampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT

            val estFrames = if (durationUs > 0L) {
                ((durationUs / 1_000_000.0) * srcSampleRate).toInt().coerceIn(44_100, MAX_SAMPLES_PER_CHANNEL)
            } else {
                srcSampleRate * 180
            }
            val leftAcc = FloatBufferGrowable(estFrames)
            val rightAcc = FloatBufferGrowable(estFrames)

            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(trackFormat, null, null, 0)
                codec.start()

                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var lastProgMs = 0L

                while (!outputDone) {
                    coroutineContext.ensureActive()
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val fmt = codec.outputFormat
                            if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                srcSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                srcChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmEncoding = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                appendDecodedStereo(outBuf, srcChannels, pcmEncoding, leftAcc, rightAcc)
                            }
                            codec.releaseOutputBuffer(outIdx, false)

                            if (durationUs > 0L) {
                                val now = System.currentTimeMillis()
                                if (now - lastProgMs >= 100L) {
                                    lastProgMs = now
                                    onProgress((info.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                                leftAcc.size >= MAX_SAMPLES_PER_CHANNEL
                            ) {
                                outputDone = true
                            }
                        }
                    }
                }
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }

            val rawL = leftAcc.toFloatArray()
            val rawR = rightAcc.toFloatArray()
            return if (srcSampleRate == TARGET_SAMPLE_RATE) {
                rawL to rawR
            } else {
                resampleLinear(rawL, srcSampleRate, TARGET_SAMPLE_RATE) to
                    resampleLinear(rawR, srcSampleRate, TARGET_SAMPLE_RATE)
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun appendDecodedStereo(
        buf: ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
        left: FloatBufferGrowable,
        right: FloatBufferGrowable,
    ) {
        when (pcmEncoding) {
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * 4
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = buf.float.coerceIn(-1f, 1f)
                    val r = if (channels >= 2) buf.float.coerceIn(-1f, 1f) else l
                    for (c in 2 until channels) buf.float
                    left.add(l)
                    right.add(r)
                }
            }
            android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                val frameBytes = channels * 3
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = read24(buf)
                    val r = if (channels >= 2) read24(buf) else l
                    for (c in 2 until channels) read24(buf)
                    left.add(l)
                    right.add(r)
                }
            }
            android.media.AudioFormat.ENCODING_PCM_32BIT -> {
                val frameBytes = channels * 4
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = (buf.int.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f)
                    val r = if (channels >= 2) (buf.int.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f) else l
                    for (c in 2 until channels) buf.int
                    left.add(l)
                    right.add(r)
                }
            }
            else -> {
                // Estándar ENCODING_PCM_16BIT
                val frameBytes = channels * 2
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = buf.short.toFloat() / 32768f
                    val r = if (channels >= 2) buf.short.toFloat() / 32768f else l
                    for (c in 2 until channels) buf.short
                    left.add(l)
                    right.add(r)
                }
            }
        }
    }

    private fun read24(buf: ByteBuffer): Float {
        val b0 = buf.get().toInt() and 0xFF
        val b1 = buf.get().toInt() and 0xFF
        val b2 = buf.get().toInt()
        return (((b2 shl 16) or (b1 shl 8) or b0).toFloat() / 8388608f).coerceIn(-1f, 1f)
    }

    private fun resampleLinear(src: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (src.isEmpty() || srcRate <= 0 || srcRate == dstRate) return src
        val outLen = ((src.size.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val lastIdx = src.lastIndex
        for (i in 0 until outLen) {
            val pos = i * ratio
            val i0 = pos.toInt().coerceIn(0, lastIdx)
            val i1 = (i0 + 1).coerceAtMost(lastIdx)
            val frac = (pos - i0).toFloat()
            out[i] = src[i0] + (src[i1] - src[i0]) * frac
        }
        return out
    }

    /** Escribe un archivo RIFF WAV PCM 16-bit estéreo estándar a [sampleRate] Hz. */
    private fun writeStereoWav16(dest: File, left: FloatArray, right: FloatArray, sampleRate: Int) {
        val frames = minOf(left.size, right.size)
        val dataBytes = frames.toLong() * 4L // 2 canales * 2 bytes
        val riffChunkSize = (36L + dataBytes).toInt()
        val byteRate = sampleRate * 4

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM format
            putShort(2) // Stereo
            putInt(sampleRate)
            putInt(byteRate)
            putShort(4) // Block align = 2ch * 2bytes
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }.array()

        BufferedOutputStream(FileOutputStream(dest), 64 * 1024).use { out ->
            out.write(header)
            val chunk = ByteArray(16 * 1024)
            var off = 0
            for (i in 0 until frames) {
                val ql = (left[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
                val qr = (right[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
                chunk[off++] = (ql and 0xFF).toByte()
                chunk[off++] = ((ql ushr 8) and 0xFF).toByte()
                chunk[off++] = (qr and 0xFF).toByte()
                chunk[off++] = ((qr ushr 8) and 0xFF).toByte()
                if (off == chunk.size) {
                    out.write(chunk, 0, off)
                    off = 0
                }
            }
            if (off > 0) out.write(chunk, 0, off)
            out.flush()
        }
    }

    private class FloatBufferGrowable(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtLeast(4096))
        var size: Int = 0
            private set

        fun add(v: Float) {
            if (size >= data.size) {
                val nextCap = (data.size + (data.size ushr 1)).coerceAtLeast(size + 4096)
                data = data.copyOf(nextCap)
            }
            data[size++] = v
        }

        fun toFloatArray(): FloatArray = if (size == data.size) data else data.copyOf(size)
    }
}
