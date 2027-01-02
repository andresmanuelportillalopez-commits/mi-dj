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
import android.os.SystemClock
import com.midj.app.data.SeparationProfile
import com.midj.app.data.SettingsRepository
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
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
 * Motor de Separación Vocal Offline (`UVR-MDX-NET` vía ONNX Runtime Android) en **streaming en disco**
 * (Pulsar v1.6.3 — aceleración configurable `XNNPACK puro` / `NNAPI FP16`, perfil de overlap
 * configurable 12.5 % / 25 % / 50 %, telemetría de tensores/latencia/balance RMS y heap O(1)):
 *  - Lee el archivo original (`.flac`, `.mp3`, `.m4a`, `.wav`, `.ogg`) estrictamente en modo
 *    solo lectura (`MediaExtractor` + `MediaCodec`) y escribe PCM estéreo `44,100 Hz` 16-bit en
 *    un archivo temporal `input_44k.pcm` en `cacheDir`.
 *  - Carga el modelo ONNX vía [OnnxSessionFactory] siempre por ruta de archivo (memoria nativa C++),
 *    cerrando la sesión antes de invocar `onFinished` para no solapar con CTC.
 *  - Ejecuta STFT -> `OrtSession` -> iSTFT segmento por segmento con ventana cosenoidal solo en
 *    bordes de solapamiento, escribiendo directamente en `instrumental.wav.tmp` y `vocals.wav.tmp`.
 */
class VocalSeparatorEngine(
    private val context: Context,
    private val modelManager: AiModelManager,
    private val diagnostics: AiDiagnosticsLogger,
    private val settings: SettingsRepository,
) {
    companion object {
        const val TARGET_SAMPLE_RATE = 44_100
        private const val DEFAULT_HOP_SIZE = 1024
        private const val MAX_DECODE_MINUTES = 15
        private const val MAX_SAMPLES_PER_CHANNEL = TARGET_SAMPLE_RATE * 60 * MAX_DECODE_MINUTES
        private const val STEREO_16_FRAME_BYTES = 4
        private const val WAV_HEADER_BYTES = 44
    }

    private data class DecodeMeta(
        val totalFrames: Int,
        val origSampleRate: Int,
        val origChannels: Int,
        val decodeMs: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null

    private val _state = MutableStateFlow(VocalSeparationState())
    val state: StateFlow<VocalSeparationState> = _state

    /**
     * Inicia la separación vocal offline para [songId] (cancelable).
     * Cierra la `OrtSession` de UVR-MDX-NET antes de invocar [onFinished] para no solapar
     * memoria nativa con el alineador CTC.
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
            var currentPhase = "Inicio separación vocal"
            val aiPrefs = settings.offlineAiNow()
            val modeLabel = if (aiPrefs.autoSyncLyricsOnPrepare) {
                "Preparar pista (Separación + CTC)"
            } else {
                "Preparar pista (solo Separación vocal)"
            }
            diagnostics.startRun(
                title = songTitle.ifBlank { "Canción #$songId" },
                songId = songId,
                modeLabel = modeLabel,
            )
            _state.value = VocalSeparationState(
                running = true,
                songId = songId,
                songTitle = songTitle,
                progress = 0.02f,
                stageLabel = "Decodificando audio en streaming…",
            )
            val stemFiles = modelManager.stemsForSong(songId)
            stemFiles.dir.mkdirs()
            val rawInputPcm = File(stemFiles.dir, "input_44k.pcm")
            val tmpInst = File(stemFiles.dir, "instrumental.wav.tmp")
            val tmpVoc = File(stemFiles.dir, "vocals.wav.tmp")

            try {
                rawInputPcm.delete()
                tmpInst.delete()
                tmpVoc.delete()

                // 1. Decodificar archivo original en solo lectura directo a input_44k.pcm (0 % -> 15 %)
                currentPhase = "Decodificación PCM streaming"
                val decodeMeta = decodeToRawStereo44kPcm(sourceUri, rawInputPcm) { p ->
                    _state.value = _state.value.copy(
                        progress = (0.02f + p * 0.13f).coerceIn(0.02f, 0.15f),
                        stageLabel = "Decodificando audio en streaming…",
                    )
                }
                ensureActive()
                if (decodeMeta.totalFrames < TARGET_SAMPLE_RATE / 4) {
                    error("El archivo de audio es demasiado corto o no se pudo decodificar.")
                }
                val audioDurationMs = ((decodeMeta.totalFrames.toDouble() / TARGET_SAMPLE_RATE.toDouble()) * 1000.0).toLong()
                diagnostics.logDecodeSummary(
                    origSampleRate = decodeMeta.origSampleRate,
                    origChannels = decodeMeta.origChannels,
                    durationMs = audioDurationMs,
                    decodeMs = decodeMeta.decodeMs,
                )

                // 2. Inferencia UVR-MDX-NET por streaming respetando perfil y acelerador ONNX
                currentPhase = "Carga sesión UVR-MDX-NET"
                _state.value = _state.value.copy(
                    progress = 0.16f,
                    stageLabel = "Cargando motor UVR-MDX-NET…",
                )
                val modelFile = modelManager.modelFile(slot)
                val env = OrtEnvironment.getEnvironment()

                val writtenFrames = OnnxSessionFactory.create(
                    env = env,
                    modelFile = modelFile,
                    accelerator = aiPrefs.onnxAccelerator,
                    threads = OnnxSessionFactory.DEFAULT_INTRA_OP_THREADS,
                ).use { managed ->
                    currentPhase = "Inferencia UVR-MDX-NET (${managed.activeProvider})"
                    runMdxStreamingOverlapAdd(
                        env = env,
                        session = managed.session,
                        modelFileName = modelFile.name,
                        activeProvider = managed.activeProvider,
                        fallbackReason = managed.fallbackReason,
                        profile = aiPrefs.separationProfile,
                        rawInputPcm = rawInputPcm,
                        totalFrames = decodeMeta.totalFrames,
                        audioDurationMs = audioDurationMs,
                        outputsInstrumental = slot.outputsInstrumental,
                        tmpInst = tmpInst,
                        tmpVoc = tmpVoc,
                    ) { frac ->
                        val pct = (16f + frac * 78f).coerceIn(16f, 94f)
                        _state.value = _state.value.copy(
                            progress = pct / 100f,
                            stageLabel = "Separando voz (${pct.roundToInt()} %)…",
                        )
                    }
                }
                // OrtSession ya está cerrada aquí antes de finalizar WAVs e invocar onFinished (CTC)
                ensureActive()

                // 3. Actualizar encabezados WAV (44 bytes) y confirmar archivos de forma atómica
                currentPhase = "Escritura encabezados WAV"
                _state.value = _state.value.copy(
                    progress = 0.96f,
                    stageLabel = "Finalizando pistas separadas…",
                )
                patchStereoWav16Header(tmpInst, writtenFrames, TARGET_SAMPLE_RATE)
                patchStereoWav16Header(tmpVoc, writtenFrames, TARGET_SAMPLE_RATE)

                stemFiles.instrumentalWav.delete()
                stemFiles.vocalsWav.delete()
                check(tmpInst.renameTo(stemFiles.instrumentalWav)) { "No se pudo guardar instrumental.wav" }
                check(tmpVoc.renameTo(stemFiles.vocalsWav)) { "No se pudo guardar vocals.wav" }

                rawInputPcm.delete()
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
                tmpInst.delete()
                tmpVoc.delete()
                diagnostics.logCancelled(currentPhase)
                _state.value = VocalSeparationState(running = false)
            } catch (t: Throwable) {
                tmpInst.delete()
                tmpVoc.delete()
                diagnostics.logError(currentPhase, t)
                _state.value = VocalSeparationState(
                    running = false,
                    songId = songId,
                    songTitle = songTitle,
                    errorMessage = "Error al separar la voz: ${t.message ?: "formato no compatible"}",
                )
            } finally {
                rawInputPcm.delete()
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
     * Ejecuta inferencia UVR-MDX-NET por segmentos en **streaming directo desde/hacia disco**
     * usando el [profile] configurado (overlap 12.5 % / 25 % / 50 %) y fundido cosenoidal en bordes.
     */
    private suspend fun runMdxStreamingOverlapAdd(
        env: OrtEnvironment,
        session: OrtSession,
        modelFileName: String,
        activeProvider: String,
        fallbackReason: String?,
        profile: SeparationProfile,
        rawInputPcm: File,
        totalFrames: Int,
        audioDurationMs: Long,
        outputsInstrumental: Boolean,
        tmpInst: File,
        tmpVoc: File,
        onProgress: (Float) -> Unit,
    ): Int {
        val inputName = session.inputNames.first()
        val outputName = session.outputNames.firstOrNull()
        val inInfo = session.inputInfo[inputName]?.info as? TensorInfo
        val outInfo = outputName?.let { session.outputInfo[it]?.info as? TensorInfo }
        val rawInShape = inInfo?.shape ?: longArrayOf(1L, 4L, 3072L, 256L)

        val dimF = rawInShape.getOrNull(2)?.toInt()?.takeIf { it > 0 } ?: 3072
        val dimT = rawInShape.getOrNull(3)?.toInt()?.takeIf { it > 0 } ?: 256
        val nFft = when (dimF) {
            2048 -> 4096
            3072 -> 6144
            4096 -> 8192
            else -> (dimF * 2).coerceAtLeast(1024)
        }

        val stft = MdxStftProcessor(nFft = nFft, hopSize = DEFAULT_HOP_SIZE, dimF = dimF, dimT = dimT)
        val segLen = stft.segmentSamples
        val overlap = (segLen * profile.overlapRatio).toInt().coerceIn(DEFAULT_HOP_SIZE, segLen / 2)
        val step = (segLen - overlap).coerceAtLeast(DEFAULT_HOP_SIZE)

        // Ventana de fundido cosenoidal/Hann aplicada exclusivamente sobre los bordes de solapamiento
        val fadeWindow = FloatArray(segLen) { i ->
            when {
                i < overlap -> (0.5 - 0.5 * cos(PI * i / overlap)).toFloat()
                i >= segLen - overlap -> (0.5 - 0.5 * cos(PI * (segLen - 1 - i) / overlap)).toFloat()
                else -> 1f
            }
        }

        val segStarts = ArrayList<Int>()
        var pos = 0
        while (pos < totalFrames) {
            segStarts.add(pos)
            if (pos + segLen >= totalFrames) break
            pos += step
        }
        val numSegs = segStarts.size.coerceAtLeast(1)

        val tensorShape = longArrayOf(1L, 4L, dimF.toLong(), dimT.toLong())
        val inputShapeStr = AiDiagnosticsLogger.formatTensorShape(tensorShape)
        val declaredOutShapeStr = AiDiagnosticsLogger.formatTensorShape(outInfo?.shape ?: tensorShape)

        diagnostics.logVocalSeparationStart(
            modelFileName = modelFileName,
            provider = activeProvider,
            fallbackReason = fallbackReason,
            inputShape = inputShapeStr,
            outputShape = declaredOutShapeStr,
            profileLabel = profile.labelEs,
            overlapLabel = profile.overlapLabel,
            stepLabel = profile.stepLabel,
            segSamples = segLen,
            totalBlocks = numSegs,
        )

        // Búferes fijos reutilizados en TODAS las iteraciones (O(1) RAM)
        val origSegL = FloatArray(segLen)
        val origSegR = FloatArray(segLen)
        val recL = FloatArray(segLen)
        val recR = FloatArray(segLen)
        val accL = FloatArray(segLen)
        val accR = FloatArray(segLen)
        val accW = FloatArray(segLen)
        val tensorBuf = FloatArray(stft.tensorElementCount)
        val stftWork = stft.createWorkBuffers()

        val ioReadBuf = ByteArray(64 * 1024)
        val instChunk = ByteArray(16 * 1024)
        val vocChunk = ByteArray(16 * 1024)
        val blankHeader = ByteArray(WAV_HEADER_BYTES)
        var writtenFrames = 0

        val totalStartMs = SystemClock.elapsedRealtime()
        var accBlockMs = 0L
        var minBlockMs = Long.MAX_VALUE
        var maxBlockMs = 0L
        var instSumSq = 0.0
        var vocSumSq = 0.0
        var rmsFramesCount = 0L
        var observedOutShapeStr: String? = null

        RandomAccessFile(rawInputPcm, "r").use { pcmRaf ->
            BufferedOutputStream(FileOutputStream(tmpInst), 64 * 1024).use { instOut ->
                BufferedOutputStream(FileOutputStream(tmpVoc), 64 * 1024).use { vocOut ->
                    // Reservar 44 bytes iniciales para el encabezado RIFF/WAVE
                    instOut.write(blankHeader)
                    vocOut.write(blankHeader)

                    for ((segIdx, start) in segStarts.withIndex()) {
                        coroutineContext.ensureActive()
                        val blockStart = SystemClock.elapsedRealtime()
                        val copyCount = minOf(segLen, totalFrames - start)

                        readStereo16Segment(
                            raf = pcmRaf,
                            startFrame = start,
                            frameCount = copyCount,
                            dstL = origSegL,
                            dstR = origSegR,
                            ioBuf = ioReadBuf,
                        )
                        if (copyCount < segLen) {
                            origSegL.fill(0f, copyCount, segLen)
                            origSegR.fill(0f, copyCount, segLen)
                        }

                        // STFT -> tensorBuf (reutilizado sin asignación extra)
                        stft.stftToMdxTensorInto(origSegL, origSegR, tensorBuf, stftWork)

                        // Inferencia ONNX reutilizando tensorBuf para la salida
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(tensorBuf), tensorShape).use { tensor ->
                            session.run(mapOf(inputName to tensor)).use { results ->
                                val outTensor = results[0] as OnnxTensor
                                if (observedOutShapeStr == null) {
                                    observedOutShapeStr = AiDiagnosticsLogger.formatTensorShape(outTensor.info.shape)
                                }
                                val fb = outTensor.floatBuffer
                                val rem = fb.remaining()
                                if (rem == tensorBuf.size) {
                                    fb.get(tensorBuf)
                                } else {
                                    tensorBuf.fill(0f)
                                    fb.get(tensorBuf, 0, minOf(rem, tensorBuf.size))
                                }
                            }
                        }

                        // iSTFT -> recL, recR (sin nuevas asignaciones)
                        stft.mdxTensorToStereoInto(tensorBuf, recL, recR, stftWork)

                        // Acumulación overlap-add sobre el segmento actual
                        for (i in 0 until copyCount) {
                            val w = if (numSegs == 1) 1f else {
                                when {
                                    segIdx == 0 && i < overlap -> 1f
                                    segIdx == numSegs - 1 && i >= copyCount - overlap -> 1f
                                    else -> fadeWindow[i]
                                }
                            }
                            accL[i] += recL[i] * w
                            accR[i] += recR[i] * w
                            accW[i] += w
                        }

                        // Emitir inmediatamente el bloque definitivo directo a disco y acumular RMS global
                        val emitCount = if (segIdx < numSegs - 1) minOf(step, copyCount) else copyCount
                        var chunkOff = 0
                        for (i in 0 until emitCount) {
                            val w = accW[i]
                            val mL = if (w > 1e-5f) (accL[i] / w).coerceIn(-1.2f, 1.2f) else 0f
                            val mR = if (w > 1e-5f) (accR[i] / w).coerceIn(-1.2f, 1.2f) else 0f
                            val iL: Float
                            val iR: Float
                            val vL: Float
                            val vR: Float
                            if (outputsInstrumental) {
                                iL = mL.coerceIn(-1f, 1f)
                                iR = mR.coerceIn(-1f, 1f)
                                vL = (origSegL[i] - mL).coerceIn(-1f, 1f)
                                vR = (origSegR[i] - mR).coerceIn(-1f, 1f)
                            } else {
                                vL = mL.coerceIn(-1f, 1f)
                                vR = mR.coerceIn(-1f, 1f)
                                iL = (origSegL[i] - mL).coerceIn(-1f, 1f)
                                iR = (origSegR[i] - mR).coerceIn(-1f, 1f)
                            }

                            instSumSq += iL.toDouble() * iL.toDouble() + iR.toDouble() * iR.toDouble()
                            vocSumSq += vL.toDouble() * vL.toDouble() + vR.toDouble() * vR.toDouble()
                            rmsFramesCount++

                            val qiL = (iL * 32767f).roundToInt().coerceIn(-32768, 32767)
                            val qiR = (iR * 32767f).roundToInt().coerceIn(-32768, 32767)
                            instChunk[chunkOff] = (qiL and 0xFF).toByte()
                            instChunk[chunkOff + 1] = ((qiL ushr 8) and 0xFF).toByte()
                            instChunk[chunkOff + 2] = (qiR and 0xFF).toByte()
                            instChunk[chunkOff + 3] = ((qiR ushr 8) and 0xFF).toByte()

                            val qvL = (vL * 32767f).roundToInt().coerceIn(-32768, 32767)
                            val qvR = (vR * 32767f).roundToInt().coerceIn(-32768, 32767)
                            vocChunk[chunkOff] = (qvL and 0xFF).toByte()
                            vocChunk[chunkOff + 1] = ((qvL ushr 8) and 0xFF).toByte()
                            vocChunk[chunkOff + 2] = (qvR and 0xFF).toByte()
                            vocChunk[chunkOff + 3] = ((qvR ushr 8) and 0xFF).toByte()

                            chunkOff += 4
                            if (chunkOff == instChunk.size) {
                                instOut.write(instChunk, 0, chunkOff)
                                vocOut.write(vocChunk, 0, chunkOff)
                                chunkOff = 0
                            }
                        }
                        if (chunkOff > 0) {
                            instOut.write(instChunk, 0, chunkOff)
                            vocOut.write(vocChunk, 0, chunkOff)
                        }
                        writtenFrames += emitCount

                        // Desplazar solo el solapamiento pendiente al inicio de accL/accR/accW
                        val carryLen = (copyCount - emitCount).coerceAtLeast(0)
                        if (carryLen > 0) {
                            System.arraycopy(accL, emitCount, accL, 0, carryLen)
                            System.arraycopy(accR, emitCount, accR, 0, carryLen)
                            System.arraycopy(accW, emitCount, accW, 0, carryLen)
                        }
                        accL.fill(0f, carryLen, segLen)
                        accR.fill(0f, carryLen, segLen)
                        accW.fill(0f, carryLen, segLen)

                        val blockElapsed = (SystemClock.elapsedRealtime() - blockStart).coerceAtLeast(1L)
                        accBlockMs += blockElapsed
                        if (blockElapsed < minBlockMs) minBlockMs = blockElapsed
                        if (blockElapsed > maxBlockMs) maxBlockMs = blockElapsed
                        onProgress((segIdx + 1).toFloat() / numSegs.toFloat())
                    }

                    instOut.flush()
                    vocOut.flush()
                }
            }
        }

        val totalMs = (SystemClock.elapsedRealtime() - totalStartMs).coerceAtLeast(1L)
        val denom = (rmsFramesCount * 2L).coerceAtLeast(1L).toDouble()
        val instRms = sqrt(instSumSq / denom).toFloat()
        val vocRms = sqrt(vocSumSq / denom).toFloat()

        diagnostics.logVocalSeparationDone(
            blocksProcessed = numSegs,
            minBlockMs = if (minBlockMs == Long.MAX_VALUE) 0L else minBlockMs,
            avgMsPerBlock = accBlockMs.toDouble() / numSegs.toDouble(),
            maxBlockMs = maxBlockMs,
            totalInferenceMs = totalMs,
            audioDurationMs = audioDurationMs,
            vocalsRms = vocRms,
            instrumentalRms = instRms,
            observedOutputShape = observedOutShapeStr?.takeIf { it != declaredOutShapeStr },
        )
        return writtenFrames
    }

    /** Lee [frameCount] frames estéreo 16-bit LE desde [raf] a partir de [startFrame] usando [ioBuf]. */
    private fun readStereo16Segment(
        raf: RandomAccessFile,
        startFrame: Int,
        frameCount: Int,
        dstL: FloatArray,
        dstR: FloatArray,
        ioBuf: ByteArray,
    ) {
        raf.seek(startFrame.toLong() * STEREO_16_FRAME_BYTES)
        var filled = 0
        while (filled < frameCount) {
            val remainingBytes = (frameCount - filled) * STEREO_16_FRAME_BYTES
            val want = minOf(ioBuf.size, remainingBytes)
            val alignedWant = (want / STEREO_16_FRAME_BYTES) * STEREO_16_FRAME_BYTES
            if (alignedWant <= 0) break
            val read = raf.read(ioBuf, 0, alignedWant)
            if (read <= 0) break
            val gotFrames = read / STEREO_16_FRAME_BYTES
            var off = 0
            for (i in 0 until gotFrames) {
                val lLo = ioBuf[off].toInt() and 0xFF
                val lHi = ioBuf[off + 1].toInt()
                val rLo = ioBuf[off + 2].toInt() and 0xFF
                val rHi = ioBuf[off + 3].toInt()
                dstL[filled] = ((lHi shl 8) or lLo).toShort().toFloat() / 32768f
                dstR[filled] = ((rHi shl 8) or rLo).toShort().toFloat() / 32768f
                filled++
                off += 4
            }
        }
        if (filled < frameCount) {
            dstL.fill(0f, filled, frameCount)
            dstR.fill(0f, filled, frameCount)
        }
    }

    /**
     * Decodifica cualquier pista (FLAC, MP3, M4A, WAV, OGG) en modo solo lectura con
     * `MediaExtractor` + `MediaCodec` y escribe PCM estéreo `44,100 Hz` 16-bit directamente en
     * [destRawPcm] con remuestreo lineal en streaming (uso de RAM < 256 KB).
     */
    private suspend fun decodeToRawStereo44kPcm(
        uri: Uri,
        destRawPcm: File,
        onProgress: (Float) -> Unit,
    ): DecodeMeta {
        val decodeStartMs = SystemClock.elapsedRealtime()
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

            BufferedOutputStream(FileOutputStream(destRawPcm), 64 * 1024).use { outStream ->
                val writer = StreamingStereo44kWriter(
                    out = outStream,
                    targetRate = TARGET_SAMPLE_RATE,
                    maxFrames = MAX_SAMPLES_PER_CHANNEL,
                )
                writer.updateSourceRate(srcSampleRate)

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
                                    writer.updateSourceRate(srcSampleRate)
                                }
                                if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                    srcChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                                    fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                                ) {
                                    pcmEncoding = fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                                }
                            }
                            outIdx >= 0 -> {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null && info.size > 0) {
                                    outBuf.position(info.offset)
                                    outBuf.limit(info.offset + info.size)
                                    outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                    streamDecodedStereo(outBuf, srcChannels, pcmEncoding, writer)
                                }
                                codec.releaseOutputBuffer(outIdx, false)

                                if (durationUs > 0L) {
                                    val now = System.currentTimeMillis()
                                    if (now - lastProgMs >= 100L) {
                                        lastProgMs = now
                                        onProgress(
                                            (info.presentationTimeUs.toFloat() / durationUs.toFloat())
                                                .coerceIn(0f, 1f)
                                        )
                                    }
                                }
                                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 ||
                                    writer.writtenFrames >= MAX_SAMPLES_PER_CHANNEL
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
                writer.flush()
                return DecodeMeta(
                    totalFrames = writer.writtenFrames,
                    origSampleRate = srcSampleRate,
                    origChannels = srcChannels,
                    decodeMs = (SystemClock.elapsedRealtime() - decodeStartMs).coerceAtLeast(1L),
                )
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun streamDecodedStereo(
        buf: ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
        writer: StreamingStereo44kWriter,
    ) {
        when (pcmEncoding) {
            android.media.AudioFormat.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * 4
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = buf.float.coerceIn(-1f, 1f)
                    val r = if (channels >= 2) buf.float.coerceIn(-1f, 1f) else l
                    for (c in 2 until channels) buf.float
                    writer.pushSample(l, r)
                }
            }
            android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                val frameBytes = channels * 3
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = read24(buf)
                    val r = if (channels >= 2) read24(buf) else l
                    for (c in 2 until channels) read24(buf)
                    writer.pushSample(l, r)
                }
            }
            android.media.AudioFormat.ENCODING_PCM_32BIT -> {
                val frameBytes = channels * 4
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = (buf.int.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f)
                    val r = if (channels >= 2) (buf.int.toDouble() / 2147483648.0).toFloat().coerceIn(-1f, 1f) else l
                    for (c in 2 until channels) buf.int
                    writer.pushSample(l, r)
                }
            }
            else -> {
                val frameBytes = channels * 2
                val frames = buf.remaining() / frameBytes
                for (i in 0 until frames) {
                    val l = buf.short.toFloat() / 32768f
                    val r = if (channels >= 2) buf.short.toFloat() / 32768f else l
                    for (c in 2 until channels) buf.short
                    writer.pushSample(l, r)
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

    /** Escribe en los primeros 44 bytes del archivo WAV el encabezado RIFF/WAVE con el tamaño exacto. */
    private fun patchStereoWav16Header(wavFile: File, frames: Int, sampleRate: Int) {
        val dataBytes = frames.toLong() * STEREO_16_FRAME_BYTES
        val riffChunkSize = (36L + dataBytes).toInt()
        val byteRate = sampleRate * STEREO_16_FRAME_BYTES
        val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(riffChunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM fmt chunk size
            putShort(1) // PCM format
            putShort(2) // Stereo
            putInt(sampleRate)
            putInt(byteRate)
            putShort(STEREO_16_FRAME_BYTES.toShort()) // Block align = 2ch * 2bytes
            putShort(16) // Bits per sample
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes.toInt())
        }.array()

        RandomAccessFile(wavFile, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header)
        }
    }

    /**
     * Remuestreador estéreo lineal en streaming que escribe PCM 16-bit LE directo al disco
     * con un búfer fijo de 16 KB (0 arreglos grandes en heap JVM).
     */
    private class StreamingStereo44kWriter(
        private val out: OutputStream,
        private val targetRate: Int,
        private val maxFrames: Int,
    ) {
        private var srcRate: Int = targetRate
        private var ratio: Double = 1.0
        private var srcIdx: Long = 0L
        private var hasPrev: Boolean = false
        private var prevL: Float = 0f
        private var prevR: Float = 0f
        private var nextOutSrcPos: Double = 0.0

        private val chunk = ByteArray(16 * 1024)
        private var chunkOff = 0

        var writtenFrames: Int = 0
            private set

        fun updateSourceRate(rate: Int) {
            if (rate > 0) {
                srcRate = rate
                ratio = rate.toDouble() / targetRate.toDouble()
            }
        }

        fun pushSample(l: Float, r: Float) {
            if (writtenFrames >= maxFrames) return
            if (srcRate == targetRate) {
                emitFrame(l, r)
                srcIdx++
                return
            }
            if (!hasPrev) {
                emitFrame(l, r)
                prevL = l
                prevR = r
                hasPrev = true
                nextOutSrcPos = ratio
                srcIdx = 1L
                return
            }
            val curPos = srcIdx.toDouble()
            val prevPos = (srcIdx - 1L).toDouble()
            while (nextOutSrcPos <= curPos && writtenFrames < maxFrames) {
                val frac = (nextOutSrcPos - prevPos).toFloat().coerceIn(0f, 1f)
                emitFrame(
                    prevL + (l - prevL) * frac,
                    prevR + (r - prevR) * frac,
                )
                nextOutSrcPos += ratio
            }
            prevL = l
            prevR = r
            srcIdx++
        }

        private fun emitFrame(l: Float, r: Float) {
            val ql = (l.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
            val qr = (r.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
            chunk[chunkOff++] = (ql and 0xFF).toByte()
            chunk[chunkOff++] = ((ql ushr 8) and 0xFF).toByte()
            chunk[chunkOff++] = (qr and 0xFF).toByte()
            chunk[chunkOff++] = ((qr ushr 8) and 0xFF).toByte()
            writtenFrames++
            if (chunkOff == chunk.size) {
                out.write(chunk, 0, chunkOff)
                chunkOff = 0
            }
        }

        fun flush() {
            if (chunkOff > 0) {
                out.write(chunk, 0, chunkOff)
                chunkOff = 0
            }
            out.flush()
        }
    }
}
