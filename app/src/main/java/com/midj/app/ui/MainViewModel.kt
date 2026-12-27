package com.midj.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.midj.app.MiDjApp
import com.midj.app.classify.ClassifyWorker
import com.midj.app.data.AiSettings
import com.midj.app.data.AlbumRow
import com.midj.app.data.ArtistRow
import com.midj.app.data.ArtistWithClassRow
import com.midj.app.data.TrackEntity
import com.midj.app.data.TrackWithClass
import com.midj.app.playback.PlayerConnection
import com.midj.app.scan.ScanWorker
import com.midj.core.TextNorm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ScanUi(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val message: String? = null,
)

data class ClassifyUi(
    val running: Boolean = false,
    val phase: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val message: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val midj = app as MiDjApp
    private val dao = midj.db.library()
    private val clsDao = midj.db.classification()

    val player = PlayerConnection(app, viewModelScope)
    val equalizer = midj.equalizer

    val folderUri: StateFlow<String?> = midj.settings.folderUri
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val aiSettings: StateFlow<AiSettings> = midj.settings.ai
        .stateIn(viewModelScope, SharingStarted.Eagerly, AiSettings())

    val query = MutableStateFlow("")

    private val allTracks: StateFlow<List<TrackEntity>> =
        dao.tracks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val tracks: StateFlow<List<TrackEntity>> = combine(allTracks, query) { list, q ->
        val n = TextNorm.normalize(q)
        if (n.isEmpty()) list else list.filter {
            TextNorm.normalize(it.title).contains(n) ||
                TextNorm.normalize(it.artistDisplay).contains(n) ||
                TextNorm.normalize(it.album ?: "").contains(n)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val artists: StateFlow<List<ArtistRow>> = combine(dao.artists(), query) { list, q ->
        val n = TextNorm.normalize(q)
        if (n.isEmpty()) list else list.filter { TextNorm.normalize(it.name).contains(n) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val albums: StateFlow<List<AlbumRow>> = combine(dao.albums(), query) { list, q ->
        val n = TextNorm.normalize(q)
        if (n.isEmpty()) list else list.filter {
            TextNorm.normalize(it.album).contains(n) || TextNorm.normalize(it.albumArtist ?: "").contains(n)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val trackCount: StateFlow<Int> = dao.trackCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val classifiedCount: StateFlow<Int> = clsDao.classifiedCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val reviewCount: StateFlow<Int> = clsDao.reviewTrackCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val reviewTracks: StateFlow<List<TrackWithClass>> =
        clsDao.reviewTracks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val reviewArtists: StateFlow<List<ArtistWithClassRow>> =
        clsDao.reviewArtists().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val backupStatus = MutableStateFlow<String?>(null)

    val scan: StateFlow<ScanUi> = WorkManager.getInstance(app)
        .getWorkInfosForUniqueWorkFlow(ScanWorker.NAME)
        .map { infos ->
            val info = infos.lastOrNull() ?: return@map ScanUi()
            when (info.state) {
                WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ScanUi(
                    running = true,
                    done = info.progress.getInt(ScanWorker.KEY_DONE, 0),
                    total = info.progress.getInt(ScanWorker.KEY_TOTAL, 0),
                )
                WorkInfo.State.SUCCEEDED -> ScanUi(
                    message = "Escaneo terminado: ${info.outputData.getInt(ScanWorker.KEY_CHANGED, 0)} nuevas o actualizadas, " +
                        "${info.outputData.getInt(ScanWorker.KEY_REMOVED, 0)} quitadas de la biblioteca.",
                )
                WorkInfo.State.FAILED -> ScanUi(
                    message = "Error al escanear: " + (info.outputData.getString(ScanWorker.KEY_ERROR) ?: "desconocido"),
                )
                WorkInfo.State.CANCELLED -> ScanUi(message = "Escaneo cancelado.")
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ScanUi())

    val classify: StateFlow<ClassifyUi> = WorkManager.getInstance(app)
        .getWorkInfosForUniqueWorkFlow(ClassifyWorker.NAME)
        .map { infos ->
            val info = infos.lastOrNull() ?: return@map ClassifyUi()
            when (info.state) {
                WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ClassifyUi(
                    running = true,
                    phase = info.progress.getString(ClassifyWorker.KEY_PHASE)
                        ?: if (info.runAttemptCount > 0) "Esperando reintento tras 429…" else "Iniciando…",
                    done = info.progress.getInt(ClassifyWorker.KEY_DONE, 0),
                    total = info.progress.getInt(ClassifyWorker.KEY_TOTAL, 0),
                )
                WorkInfo.State.SUCCEEDED -> ClassifyUi(
                    message = info.outputData.getString(ClassifyWorker.KEY_MESSAGE) ?: "Clasificación completada.",
                )
                WorkInfo.State.FAILED -> ClassifyUi(
                    message = info.outputData.getString(ClassifyWorker.KEY_MESSAGE) ?: "Error al clasificar.",
                )
                WorkInfo.State.CANCELLED -> ClassifyUi(message = "Clasificación detenida (progreso guardado).")
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ClassifyUi())

    fun tracksOfArtist(id: Long) = dao.tracksOfArtist(id)
    fun tracksOfAlbum(album: String, albumArtist: String?) = dao.tracksOfAlbum(album, albumArtist)
    suspend fun artistName(id: Long) = dao.artist(id)?.name ?: ""
    fun observeTrackWithClass(trackId: Long): Flow<TrackWithClass?> = clsDao.observeTrackWithClass(trackId)

    /** Guarda la carpeta con permiso persistente de SOLO LECTURA e inicia el escaneo. */
    fun onFolderPicked(uri: Uri) {
        val ctx = getApplication<Application>()
        runCatching {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        viewModelScope.launch {
            midj.settings.setFolderUri(uri.toString())
            ScanWorker.start(ctx)
        }
    }

    fun rescan() = ScanWorker.start(getApplication())

    fun startClassification(useNetwork: Boolean) = ClassifyWorker.start(getApplication(), useNetwork)
    fun cancelClassification() = ClassifyWorker.cancel(getApplication())

    fun setAiEnabled(enabled: Boolean) {
        viewModelScope.launch { midj.settings.setAiEnabled(enabled) }
    }

    fun saveGeminiApiKey(key: String) {
        viewModelScope.launch { midj.settings.setGeminiApiKey(key) }
    }

    fun clearGeminiApiKey() {
        viewModelScope.launch { midj.settings.setGeminiApiKey(null) }
    }

    fun saveGeminiModel(model: String) {
        viewModelScope.launch { midj.settings.setGeminiModel(model) }
    }

    fun saveMbContact(contact: String) {
        viewModelScope.launch { midj.settings.setMbContact(contact) }
    }

    fun applyBatchTrackCorrection(
        trackIds: List<Long>,
        genres: List<String>?,
        subgenres: List<String>?,
        language: String?,
        decade: Int?,
        artistCountry: String?,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            midj.classifier.saveBatchTrackCorrection(trackIds, genres, subgenres, language, decade, artistCountry)
        }
    }

    fun applyBatchArtistCountry(artistIds: List<Long>, country: String) {
        viewModelScope.launch(Dispatchers.IO) {
            midj.classifier.saveBatchArtistCountry(artistIds, country)
        }
    }

    fun clearTrackManual(trackId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            midj.classifier.clearTrackManual(trackId)
        }
    }

    fun exportCorrectionsTo(uri: Uri) {
        viewModelScope.launch {
            backupStatus.value = "Exportando…"
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val json = midj.classifier.exportCorrectionsJson()
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("No se pudo abrir el archivo de destino")
                    "Correcciones exportadas correctamente."
                }.getOrElse { "Error al exportar: ${it.message ?: it.javaClass.simpleName}" }
            }
            backupStatus.value = msg
        }
    }

    fun importCorrectionsFrom(uri: Uri) {
        viewModelScope.launch {
            backupStatus.value = "Importando…"
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = getApplication<Application>().contentResolver.openInputStream(uri)?.use { inp ->
                        inp.bufferedReader(Charsets.UTF_8).readText()
                    } ?: error("No se pudo leer el archivo")
                    val (artistsN, tracksN) = midj.classifier.importCorrectionsJson(raw)
                    "Importación lista: $artistsN artistas y $tracksN canciones actualizadas."
                }.getOrElse { "Error al importar: ${it.message ?: it.javaClass.simpleName}" }
            }
            backupStatus.value = msg
        }
    }

    override fun onCleared() {
        player.release()
        super.onCleared()
    }
}
