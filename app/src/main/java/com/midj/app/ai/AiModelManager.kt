package com.midj.app.ai

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.net.Uri
import com.midj.core.audio.StemCacheEntry
import com.midj.core.audio.StemCacheLruPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/** Identificador de los motores IA offline (ONNX) descargables en Pulsar. */
enum class OnnxModelSlot(
    val id: String,
    val subDir: String?,
    val fileName: String,
    val vocabFileName: String?,
    val titleEs: String,
    val descriptionEs: String,
    val approxSizeMb: Int,
    val availableNow: Boolean,
    val outputsInstrumental: Boolean,
    val downloadUrls: List<String>,
    val vocabUrls: List<String> = emptyList(),
) {
    VOCAL_SEPARATOR(
        id = "uvr_mdx_vocals",
        subDir = null,
        fileName = "uvr_mdx_vocals.onnx",
        vocabFileName = null,
        titleEs = "Separador Vocal (UVR-MDX-NET)",
        descriptionEs = "Separa voz e instrumental 100 % sin conexión para activar el deslizador «Voz original».",
        approxSizeMb = 53,
        availableNow = true,
        outputsInstrumental = true,
        downloadUrls = listOf(
            "https://huggingface.co/seanghay/uvr_models/resolve/main/UVR-MDX-NET-Inst_HQ_3.onnx?download=true",
            "https://huggingface.co/Politrees/UVR_resources/resolve/main/models/MDXNet/UVR-MDX-NET-Inst_HQ_3.onnx?download=true",
            "https://huggingface.co/lj1995/VoiceConversionWebUI/resolve/main/uvr5_weights/onnx_dereverb_By_FoxJoy/vocals.onnx?download=true",
        ),
    ),
    WORD_ALIGNER_CTC(
        id = "ctc_word_aligner",
        subDir = "ctc_aligner",
        fileName = "ctc_word_aligner.onnx",
        vocabFileName = "vocab.json",
        titleEs = "Alineador Palabra por Palabra (CTC)",
        descriptionEs = "Alineación forzada CTC (Wav2Vec2/MMS) sobre vocals.wav para marcas exactas <mm:ss.xx> en cada palabra.",
        approxSizeMb = 95,
        availableNow = true,
        outputsInstrumental = false,
        downloadUrls = listOf(
            "https://huggingface.co/onnx-community/mms-300m-1130-forced-aligner-ONNX/resolve/main/onnx/model_quantized.onnx?download=true",
            "https://huggingface.co/Xenova/wav2vec2-base-960h/resolve/main/onnx/model_quantized.onnx?download=true",
        ),
        vocabUrls = listOf(
            "https://huggingface.co/onnx-community/mms-300m-1130-forced-aligner-ONNX/resolve/main/vocab.json?download=true",
            "https://huggingface.co/Xenova/wav2vec2-base-960h/resolve/main/vocab.json?download=true",
        ),
    ),
}

enum class ModelInstallStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    VERIFYING,
    READY,
    COMING_SOON,
    ERROR,
}

data class ModelSlotState(
    val slot: OnnxModelSlot,
    val status: ModelInstallStatus,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val errorMessage: String? = null,
) {
    val sizeMbLabel: String
        get() {
            val bytes = if (status == ModelInstallStatus.READY && downloadedBytes > 0L) downloadedBytes
            else if (totalBytes > 0L) totalBytes
            else slot.approxSizeMb * 1024L * 1024L
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return String.format(java.util.Locale.US, "%.1f MB", mb)
        }
}

data class StemCacheSummary(
    val songCount: Int = 0,
    val totalSizeBytes: Long = 0L,
    val readySongIds: Set<Long> = emptySet(),
    val maxSongs: Int = StemCacheLruPolicy.DEFAULT_MAX_CACHED_SONGS,
) {
    val sizeMbLabel: String
        get() = String.format(java.util.Locale.US, "%.1f MB", totalSizeBytes / (1024.0 * 1024.0))
}

data class StemFiles(
    val songId: Long,
    val dir: File,
    val instrumentalWav: File,
    val vocalsWav: File,
) {
    val isComplete: Boolean
        get() = instrumentalWav.isFile && instrumentalWav.length() > 44L &&
            vocalsWav.isFile && vocalsWav.length() > 44L
}

/**
 * Gestor centralizado de modelos ONNX descargables (`filesDir/models/`) y caché privada LRU de
 * pistas separadas (`cacheDir/karaoke_stems/<songId>/`, máx. 15 canciones).
 *
 * - Ningún modelo `.onnx` va empaquetado dentro del APK.
 * - Nunca modifica ni toca los archivos originales de música del usuario.
 */
class AiModelManager(private val context: Context) {

    companion object {
        private const val MIN_VALID_ONNX_BYTES = 1_000_000L // > 1 MB para descartar HTML de error
        private const val USER_AGENT = "Pulsar/1.6 (Android; ONNX model manager)"

        /** Vocabulario estándar Wav2Vec2/MMS de respaldo si se importa un `.onnx` sin `vocab.json`. */
        const val DEFAULT_CTC_VOCAB_JSON =
            """{"<pad>":0,"<s>":1,"</s>":2,"<unk>":3,"|":4,"e":5,"t":6,"a":7,"o":8,"n":9,"i":10,"h":11,"s":12,"r":13,"d":14,"l":15,"u":16,"m":17,"w":18,"c":19,"f":20,"g":21,"y":22,"p":23,"b":24,"v":25,"k":26,"'":27,"x":28,"j":29,"q":30,"z":31}"""
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val modelsDir: File = File(context.filesDir, "models").apply { mkdirs() }
    private val stemsRootDir: File = File(context.cacheDir, "karaoke_stems").apply { mkdirs() }

    private val activeDownloads = HashMap<OnnxModelSlot, Job>()

    private val _models = MutableStateFlow<List<ModelSlotState>>(emptyList())
    val models: StateFlow<List<ModelSlotState>> = _models

    private val _stemCache = MutableStateFlow(StemCacheSummary())
    val stemCache: StateFlow<StemCacheSummary> = _stemCache

    init {
        refreshModels()
        refreshStemCache()
    }

    fun slotDir(slot: OnnxModelSlot): File {
        val dir = if (slot.subDir != null) File(modelsDir, slot.subDir) else modelsDir
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun modelFile(slot: OnnxModelSlot): File = File(slotDir(slot), slot.fileName)

    fun vocabFile(slot: OnnxModelSlot): File? =
        slot.vocabFileName?.let { File(slotDir(slot), it) }

    fun isModelReady(slot: OnnxModelSlot): Boolean {
        val f = modelFile(slot)
        if (!f.isFile || f.length() < MIN_VALID_ONNX_BYTES) return false
        val vf = vocabFile(slot)
        return vf == null || (vf.isFile && vf.length() > 16L)
    }

    fun refreshModels() {
        val currentMap = _models.value.associateBy { it.slot }
        _models.value = OnnxModelSlot.entries.map { slot ->
            val prev = currentMap[slot]
            if (prev != null && (prev.status == ModelInstallStatus.DOWNLOADING || prev.status == ModelInstallStatus.VERIFYING)) {
                prev
            } else if (!slot.availableNow) {
                ModelSlotState(slot = slot, status = ModelInstallStatus.COMING_SOON)
            } else if (isModelReady(slot)) {
                val f = modelFile(slot)
                ModelSlotState(
                    slot = slot,
                    status = ModelInstallStatus.READY,
                    progress = 1f,
                    downloadedBytes = f.length(),
                    totalBytes = f.length(),
                )
            } else {
                ModelSlotState(
                    slot = slot,
                    status = ModelInstallStatus.NOT_DOWNLOADED,
                )
            }
        }
    }

    /** Descarga un modelo ONNX (y su `vocab.json` si aplica) de forma atómica con verificación `OrtSession`. */
    fun downloadModel(slot: OnnxModelSlot) {
        if (!slot.availableNow || slot.downloadUrls.isEmpty()) return
        if (activeDownloads[slot]?.isActive == true) return

        val job = scope.launch {
            val dir = slotDir(slot)
            val dest = modelFile(slot)
            val part = File(dir, "${slot.fileName}.part")
            val vocabDest = vocabFile(slot)
            val vocabPart = vocabDest?.let { File(dir, "${it.name}.part") }

            updateSlot(
                ModelSlotState(
                    slot = slot,
                    status = ModelInstallStatus.DOWNLOADING,
                    progress = 0f,
                )
            )
            var lastError = "No se pudo conectar al servidor de modelos."
            try {
                var downloadedIdx = -1
                for ((idx, url) in slot.downloadUrls.withIndex()) {
                    ensureActive()
                    runCatching {
                        part.delete()
                        val req = Request.Builder()
                            .url(url)
                            .header("User-Agent", USER_AGENT)
                            .build()
                        http.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                error("HTTP ${resp.code}")
                            }
                            val body = resp.body ?: error("Respuesta vacía")
                            val contentLen = body.contentLength()
                            var totalRead = 0L
                            var lastEmitMs = 0L
                            body.byteStream().use { inp ->
                                FileOutputStream(part).use { out ->
                                    val buf = ByteArray(64 * 1024)
                                    while (true) {
                                        ensureActive()
                                        val r = inp.read(buf)
                                        if (r <= 0) break
                                        out.write(buf, 0, r)
                                        totalRead += r
                                        val now = System.currentTimeMillis()
                                        if (now - lastEmitMs >= 120L) {
                                            lastEmitMs = now
                                            val prog = if (contentLen > 0L) {
                                                (totalRead.toFloat() / contentLen.toFloat()).coerceIn(0f, 0.96f)
                                            } else {
                                                (totalRead.toFloat() / (slot.approxSizeMb * 1024f * 1024f)).coerceIn(0f, 0.94f)
                                            }
                                            updateSlot(
                                                ModelSlotState(
                                                    slot = slot,
                                                    status = ModelInstallStatus.DOWNLOADING,
                                                    progress = prog,
                                                    downloadedBytes = totalRead,
                                                    totalBytes = if (contentLen > 0L) contentLen else 0L,
                                                )
                                            )
                                        }
                                    }
                                    out.flush()
                                }
                            }
                            if (totalRead < MIN_VALID_ONNX_BYTES) {
                                error("Archivo incompleto (${totalRead / 1024} KB)")
                            }
                        }
                        downloadedIdx = idx
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        lastError = err.message ?: "error de red"
                        part.delete()
                    }
                    if (downloadedIdx >= 0) break
                }

                if (downloadedIdx < 0) {
                    updateSlot(
                        ModelSlotState(
                            slot = slot,
                            status = ModelInstallStatus.ERROR,
                            errorMessage = "Error de descarga ($lastError). Verifica tu conexión o importa el .onnx localmente.",
                        )
                    )
                    return@launch
                }

                // Descargar vocab.json emparejado si el slot lo requiere (CTC Forced Aligner)
                if (vocabDest != null && vocabPart != null) {
                    vocabPart.delete()
                    val vUrl = slot.vocabUrls.getOrNull(downloadedIdx) ?: slot.vocabUrls.firstOrNull()
                    val vocabOk = if (vUrl != null) {
                        runCatching {
                            val req = Request.Builder().url(vUrl).header("User-Agent", USER_AGENT).build()
                            http.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                                val text = resp.body?.string()?.trim().orEmpty()
                                if (!text.startsWith("{")) error("vocab.json inválido")
                                vocabPart.writeText(text, Charsets.UTF_8)
                            }
                            true
                        }.getOrDefault(false)
                    } else false
                    if (!vocabOk) {
                        vocabPart.writeText(DEFAULT_CTC_VOCAB_JSON, Charsets.UTF_8)
                    }
                }

                // Verificar que el archivo ONNX carga limpiamente en ONNX Runtime
                updateSlot(
                    ModelSlotState(
                        slot = slot,
                        status = ModelInstallStatus.VERIFYING,
                        progress = 0.99f,
                        downloadedBytes = part.length(),
                        totalBytes = part.length(),
                    )
                )
                verifyOnnxFile(part)

                dest.delete()
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                if (vocabDest != null && vocabPart != null && vocabPart.isFile) {
                    vocabDest.delete()
                    if (!vocabPart.renameTo(vocabDest)) {
                        vocabPart.copyTo(vocabDest, overwrite = true)
                        vocabPart.delete()
                    }
                }

                updateSlot(
                    ModelSlotState(
                        slot = slot,
                        status = ModelInstallStatus.READY,
                        progress = 1f,
                        downloadedBytes = dest.length(),
                        totalBytes = dest.length(),
                    )
                )
            } catch (_: CancellationException) {
                part.delete()
                vocabPart?.delete()
                updateSlot(ModelSlotState(slot = slot, status = ModelInstallStatus.NOT_DOWNLOADED))
            } catch (t: Throwable) {
                part.delete()
                vocabPart?.delete()
                updateSlot(
                    ModelSlotState(
                        slot = slot,
                        status = ModelInstallStatus.ERROR,
                        errorMessage = "Modelo inválido o corrupto: ${t.message ?: "verifica el archivo"}",
                    )
                )
            } finally {
                activeDownloads.remove(slot)
            }
        }
        activeDownloads[slot] = job
    }

    /** Permite importar un archivo `.onnx` local ya descargado en el teléfono (respaldo 100 % offline). */
    fun importLocalModel(slot: OnnxModelSlot, uri: Uri) {
        if (!slot.availableNow) return
        if (activeDownloads[slot]?.isActive == true) return
        val job = scope.launch {
            val dir = slotDir(slot)
            val dest = modelFile(slot)
            val part = File(dir, "${slot.fileName}.part")
            updateSlot(ModelSlotState(slot = slot, status = ModelInstallStatus.VERIFYING, progress = 0.5f))
            try {
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    FileOutputStream(part).use { out -> inp.copyTo(out, bufferSize = 64 * 1024) }
                } ?: error("No se pudo abrir el archivo seleccionado.")
                if (part.length() < MIN_VALID_ONNX_BYTES) {
                    error("El archivo es demasiado pequeño para un modelo ONNX válido.")
                }
                verifyOnnxFile(part)
                dest.delete()
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                val vf = vocabFile(slot)
                if (vf != null && (!vf.isFile || vf.length() < 16L)) {
                    vf.writeText(DEFAULT_CTC_VOCAB_JSON, Charsets.UTF_8)
                }
                updateSlot(
                    ModelSlotState(
                        slot = slot,
                        status = ModelInstallStatus.READY,
                        progress = 1f,
                        downloadedBytes = dest.length(),
                        totalBytes = dest.length(),
                    )
                )
            } catch (t: Throwable) {
                part.delete()
                updateSlot(
                    ModelSlotState(
                        slot = slot,
                        status = ModelInstallStatus.ERROR,
                        errorMessage = t.message ?: "No se pudo importar el modelo ONNX.",
                    )
                )
            } finally {
                activeDownloads.remove(slot)
            }
        }
        activeDownloads[slot] = job
    }

    fun cancelDownload(slot: OnnxModelSlot) {
        activeDownloads.remove(slot)?.cancel()
        File(slotDir(slot), "${slot.fileName}.part").delete()
        vocabFile(slot)?.let { File(slotDir(slot), "${it.name}.part").delete() }
        refreshModels()
    }

    fun deleteModel(slot: OnnxModelSlot) {
        cancelDownload(slot)
        modelFile(slot).delete()
        vocabFile(slot)?.delete()
        refreshModels()
    }

    private fun verifyOnnxFile(file: File) {
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(1)
            env.createSession(file.absolutePath, opts).use { session ->
                if (session.inputNames.isEmpty() || session.outputNames.isEmpty()) {
                    error("El archivo ONNX no contiene tensores de entrada/salida válidos.")
                }
            }
        }
    }

    private fun updateSlot(next: ModelSlotState) {
        val list = _models.value.toMutableList()
        val idx = list.indexOfFirst { it.slot == next.slot }
        if (idx >= 0) list[idx] = next else list.add(next)
        _models.value = list
    }

    // ==================== Caché privada LRU de pistas separadas ====================

    fun stemsForSong(songId: Long): StemFiles {
        val dir = File(stemsRootDir, songId.toString())
        return StemFiles(
            songId = songId,
            dir = dir,
            instrumentalWav = File(dir, "instrumental.wav"),
            vocalsWav = File(dir, "vocals.wav"),
        )
    }

    fun hasReadyStems(songId: Long): Boolean = songId > 0L && stemsForSong(songId).isComplete

    /** Actualiza la marca de último uso LRU al abrir o reproducir unos stems cacheados. */
    fun touchStems(songId: Long) {
        val sf = stemsForSong(songId)
        if (!sf.isComplete) return
        val now = System.currentTimeMillis()
        runCatching {
            File(sf.dir, ".last_used").writeText(now.toString())
            sf.dir.setLastModified(now)
        }
    }

    /** Aplica política LRU (máximo 15 canciones en `cacheDir/karaoke_stems/`). */
    fun enforceStemCacheLru(protectedSongIds: Set<Long> = emptySet()) {
        val entries = scanStemEntries()
        val toEvict = StemCacheLruPolicy.selectEntriesToEvict(
            entries = entries,
            maxEntries = StemCacheLruPolicy.DEFAULT_MAX_CACHED_SONGS,
            protectedSongIds = protectedSongIds,
        )
        for (e in toEvict) {
            File(stemsRootDir, e.songId.toString()).deleteRecursively()
        }
        refreshStemCache()
    }

    fun clearAllStems() {
        stemsRootDir.listFiles()?.forEach { it.deleteRecursively() }
        refreshStemCache()
    }

    fun refreshStemCache() {
        val entries = scanStemEntries()
        _stemCache.value = StemCacheSummary(
            songCount = entries.size,
            totalSizeBytes = entries.sumOf { it.sizeBytes },
            readySongIds = entries.map { it.songId }.toSet(),
            maxSongs = StemCacheLruPolicy.DEFAULT_MAX_CACHED_SONGS,
        )
    }

    private fun scanStemEntries(): List<StemCacheEntry> {
        val dirs = stemsRootDir.listFiles { f -> f.isDirectory } ?: return emptyList()
        val out = ArrayList<StemCacheEntry>(dirs.size)
        for (d in dirs) {
            val id = d.name.toLongOrNull() ?: continue
            val sf = stemsForSong(id)
            if (!sf.isComplete) continue
            val touchFile = File(d, ".last_used")
            val lastUsed = runCatching { touchFile.readText().trim().toLong() }
                .getOrElse { maxOf(d.lastModified(), sf.instrumentalWav.lastModified(), sf.vocalsWav.lastModified()) }
            val size = sf.instrumentalWav.length() + sf.vocalsWav.length()
            out.add(StemCacheEntry(songId = id, lastUsedMs = lastUsed, sizeBytes = size))
        }
        return out
    }
}
