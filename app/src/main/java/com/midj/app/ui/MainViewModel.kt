package com.midj.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.midj.app.MiDjApp
import com.midj.app.data.AlbumRow
import com.midj.app.data.ArtistRow
import com.midj.app.data.TrackEntity
import com.midj.app.playback.PlayerConnection
import com.midj.app.scan.ScanWorker
import com.midj.core.TextNorm
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ScanUi(
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val message: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val midj = app as MiDjApp
    private val dao = midj.db.library()

    val player = PlayerConnection(app, viewModelScope)
    val equalizer = midj.equalizer

    val folderUri: StateFlow<String?> = midj.settings.folderUri
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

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
    val decadeReviewCount: StateFlow<Int> =
        dao.decadeReviewCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val decadeReviewTracks: Flow<List<TrackEntity>> = dao.decadeReviewTracks()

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

    fun tracksOfArtist(id: Long) = dao.tracksOfArtist(id)
    fun tracksOfAlbum(album: String, albumArtist: String?) = dao.tracksOfAlbum(album, albumArtist)
    suspend fun artistName(id: Long) = dao.artist(id)?.name ?: ""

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

    override fun onCleared() {
        player.release()
        super.onCleared()
    }
}
