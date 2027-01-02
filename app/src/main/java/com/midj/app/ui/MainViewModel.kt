package com.midj.app.ui

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.midj.app.MiDjApp
import com.midj.app.classify.ClassifyWorker
import com.midj.app.data.AiSettings
import com.midj.app.data.AlbumRow
import com.midj.app.data.AppFontScale
import com.midj.app.data.AppLanguage
import com.midj.app.data.AppearanceSettings
import com.midj.app.data.ArtistRow
import com.midj.app.data.ArtistWithClassRow
import com.midj.app.data.CoverStyle
import com.midj.app.data.ExclusionEntity
import com.midj.app.data.SavedListEntity
import com.midj.app.data.SourcedJson
import com.midj.app.data.TrackEntity
import com.midj.app.data.TrackWithClass
import com.midj.app.playback.PlayerConnection
import com.midj.app.scan.ScanWorker
import com.midj.core.Taxonomy
import com.midj.core.TextNorm
import com.midj.core.classify.BulkExportMode
import com.midj.core.classify.BulkImportPreview
import com.midj.core.classify.DataSource
import com.midj.core.classify.MoodClassifier
import com.midj.core.filter.CommandParser
import com.midj.core.filter.DjFilter
import com.midj.core.filter.DjFilterCodec
import com.midj.core.filter.ExclusionRule
import com.midj.core.filter.ExclusionScope
import com.midj.core.filter.ExclusionType
import com.midj.core.filter.FacetEngine
import com.midj.core.filter.FacetState
import com.midj.core.filter.FilterEngine
import com.midj.core.filter.FilterableTrack
import com.midj.core.filter.OriginFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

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

data class UndoMessage(
    val message: String,
    val undoExclusionType: String? = null,
    val undoExclusionValue: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val midj = app as MiDjApp
    private val dao = midj.db.library()
    private val clsDao = midj.db.classification()
    private val djDao = midj.db.dj()

    val player = PlayerConnection(app, viewModelScope)
    val equalizer = midj.equalizer
    val audioTap = midj.audioTap
    val visualizerBars: StateFlow<FloatArray> = midj.visualizer.bars
    val runLogLines: StateFlow<List<String>> = midj.runLog.lines
    val aiModels = midj.aiModels.models
    val stemCache = midj.aiModels.stemCache
    val vocalSeparation = midj.vocalSeparator.state
    val forcedAlignment = midj.forcedAligner.state
    val aiDiagnosticsReport: StateFlow<String> = midj.aiDiagnostics.report
    val stemVocalGain: StateFlow<Float> = midj.stemMixer.vocalGain
    val stemInstrumentalGain: StateFlow<Float> = midj.stemMixer.instrumentalGain
    val activeStemTrackId: StateFlow<Long> = midj.stemMixer.activeStemTrackId

    val folderUri: StateFlow<String?> = midj.settings.folderUri
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val aiSettings: StateFlow<AiSettings> = midj.settings.ai
        .stateIn(viewModelScope, SharingStarted.Eagerly, AiSettings())

    val offlineAiSettings: StateFlow<com.midj.app.data.OfflineAiSettings> = midj.settings.offlineAi
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.midj.app.data.OfflineAiSettings())

    val appearance: StateFlow<AppearanceSettings> = midj.settings.appearance
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppearanceSettings())

    // ---------- Biblioteca ----------
    val query = MutableStateFlow("")

    private val librarySortShuffleSeed = MutableStateFlow(System.currentTimeMillis())

    val librarySortConfig: StateFlow<com.midj.core.filter.TrackSortConfig> = combine(
        midj.settings.librarySortConfig,
        librarySortShuffleSeed,
    ) { saved, seed ->
        saved.copy(shuffleSeed = seed)
    }.distinctUntilChanged().stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        com.midj.core.filter.TrackSortConfig(),
    )

    private val allTracks: StateFlow<List<TrackEntity>> =
        dao.tracks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val tracks: StateFlow<List<TrackEntity>> = combine(allTracks, query, librarySortConfig) { list, q, sort ->
        val n = TextNorm.normalize(q)
        val filtered = if (n.isEmpty()) list else list.filter {
            TextNorm.normalize(it.title).contains(n) ||
                TextNorm.normalize(it.artistDisplay).contains(n) ||
                TextNorm.normalize(it.album ?: "").contains(n)
        }
        com.midj.core.filter.TrackSortEngine.sort(filtered, sort) { t ->
            com.midj.core.filter.SortableTrackMeta(
                id = t.id,
                title = t.title,
                artist = t.artistDisplay,
                album = t.album,
                year = t.year,
                durationMs = t.durationMs,
                addedAt = t.scannedAt,
                modifiedAt = t.lastModified,
                trackNumber = t.trackNumber,
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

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

    // ---------- Clasificación & Por revisar ----------
    val trackCount: StateFlow<Int> = dao.trackCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val classifiedCount: StateFlow<Int> = clsDao.classifiedCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val reviewCount: StateFlow<Int> = clsDao.reviewTrackCount().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val reviewTracks: StateFlow<List<TrackWithClass>> =
        clsDao.reviewTracks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val reviewArtists: StateFlow<List<ArtistWithClassRow>> =
        clsDao.reviewArtists().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val backupStatus = MutableStateFlow<String?>(null)
    val singleClassifyingTrackId = MutableStateFlow<Long?>(null)

    // ---------- Fase 6: Exportador/Importador texto plano y re-evaluación offline ----------
    val bulkExportText = MutableStateFlow("")
    val bulkExportCount = MutableStateFlow(0)
    val bulkExportMode = MutableStateFlow(BulkExportMode.INCOMPLETE_ONLY)
    val bulkExportBusy = MutableStateFlow(false)

    val bulkImportRawText = MutableStateFlow("")
    val bulkImportOverwriteManual = MutableStateFlow(false)
    val bulkImportMarkReviewed = MutableStateFlow(true)
    val bulkImportPreview = MutableStateFlow<BulkImportPreview?>(null)
    val bulkImportBusy = MutableStateFlow(false)
    val bulkImportMessage = MutableStateFlow<String?>(null)

    val lyricsCacheCount: StateFlow<Int> = midj.db.lyrics().count()
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    val offlineReevalBusy = MutableStateFlow(false)
    val offlineReevalMessage = MutableStateFlow<String?>(null)

    private val _events = MutableSharedFlow<UndoMessage>(extraBufferCapacity = 8)
    val events: SharedFlow<UndoMessage> = _events

    // ---------- Fase 3–v1.1: Mi DJ (órdenes sin conexión, chips, artistas, listas guardadas y exclusiones) ----------
    val djQuery = MutableStateFlow("")
    val djChips = MutableStateFlow(DjFilter())

    val djEffectiveFilter: StateFlow<DjFilter> = combine(djQuery, djChips) { q, chips ->
        CommandParser.parse(q).mergeWith(chips)
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.Eagerly, DjFilter())

    val exclusions: StateFlow<List<ExclusionRule>> = djDao.exclusions()
        .map { list ->
            val today = todayIso()
            list.mapNotNull { it.toRule() }.filter { it.isActiveOn(today) }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val savedLists: StateFlow<List<SavedListEntity>> = djDao.savedLists()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val allTracksWithClass: StateFlow<List<TrackWithClass>> =
        djDao.allTracksWithClass().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val artistLinksByTrack: StateFlow<Map<Long, Map<String, String>>> = djDao.allArtistLinksFlow()
        .map { links ->
            val out = HashMap<Long, LinkedHashMap<String, String>>()
            for (l in links) {
                val norm = TextNorm.normalize(l.artistName)
                if (norm.isNotEmpty()) {
                    out.getOrPut(l.trackId) { LinkedHashMap() }.putIfAbsent(norm, l.artistName)
                }
            }
            out
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val projectedTracks: StateFlow<List<FilterableTrack>> = combine(
        allTracksWithClass,
        artistLinksByTrack,
    ) { all, linksMap ->
        all.map { twc -> toFilterable(twc, linksMap[twc.track.id].orEmpty()) }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val djFacets: StateFlow<FacetState> = combine(
        projectedTracks,
        djEffectiveFilter,
        exclusions,
        appearance.map { it.advancedFiltersDefault }.distinctUntilChanged(),
    ) { project, filter, excl, advanced ->
        FacetEngine.compute(project, filter, excl, todayIso(), showAllSubgenres = advanced)
    }.flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            FacetState(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
        )

    private val sortShuffleSeed = MutableStateFlow(System.currentTimeMillis())

    val sortConfig: StateFlow<com.midj.core.filter.TrackSortConfig> = combine(
        midj.settings.sortConfig,
        sortShuffleSeed,
    ) { saved, seed ->
        saved.copy(shuffleSeed = seed)
    }.distinctUntilChanged().stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        com.midj.core.filter.TrackSortConfig(),
    )

    val djFilteredTracks: StateFlow<List<TrackWithClass>> = combine(
        allTracksWithClass,
        projectedTracks,
        djEffectiveFilter,
        exclusions,
        sortConfig,
    ) { all, project, filter, excl, sort ->
        val byId = all.associateBy { it.track.id }
        val matched = FilterEngine.filter(project, filter, excl, todayIso())
            .mapNotNull { byId[it.trackId] }
        com.midj.core.filter.TrackSortEngine.sort(matched, sort) { twc ->
            com.midj.core.filter.SortableTrackMeta(
                id = twc.track.id,
                title = twc.track.title,
                artist = twc.track.artistDisplay,
                album = twc.track.album,
                year = twc.track.year ?: twc.clsDecade,
                durationMs = twc.track.durationMs,
                addedAt = twc.track.scannedAt,
                modifiedAt = twc.track.lastModified,
                trackNumber = twc.track.trackNumber,
            )
        }
    }.flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            djDao.deleteExpiredToday(todayIso())
        }
        viewModelScope.launch {
            appearance.map { it.visualizerEnabled }.distinctUntilChanged().collect { on ->
                midj.visualizer.enabled = on
            }
        }
    }

    private fun toFilterable(twc: TrackWithClass, artistMap: Map<String, String>): FilterableTrack {
        val g = SourcedJson.decode(twc.genresJson)
        val s = SourcedJson.decode(twc.subgenresJson)
        val (migG, migS) = Taxonomy.migrateLegacy(g.map { it.value }, s.map { it.value })
        val storedMoods = SourcedJson.decode(twc.moodsJson)
        val moods = if (storedMoods.isNotEmpty()) storedMoods else MoodClassifier.classify(
            manualMoods = emptyList(),
            genres = migG,
            subgenres = migS,
            fileTagGenres = twc.track.tagGenres.split('\u001F').filter { it.isNotBlank() },
            language = twc.clsLanguage,
        )
        val srcs = LinkedHashSet<DataSource>()
        g.forEach { srcs += it.source }
        s.forEach { srcs += it.source }
        moods.forEach { srcs += it.source }
        twc.clsCountrySource?.let { runCatching { srcs += DataSource.valueOf(it) } }
        twc.clsLanguageSource?.let { runCatching { srcs += DataSource.valueOf(it) } }
        twc.clsDecadeSource?.let { runCatching { srcs += DataSource.valueOf(it) } }
        val resolvedArtistMap = if (artistMap.isNotEmpty()) artistMap else {
            val norm = TextNorm.normalize(twc.track.artistDisplay)
            if (norm.isNotEmpty()) mapOf(norm to twc.track.artistDisplay) else emptyMap()
        }
        return FilterableTrack(
            trackId = twc.track.id,
            title = twc.track.title,
            album = twc.track.album,
            artistDisplay = twc.track.artistDisplay,
            allArtistsNormalized = resolvedArtistMap.keys,
            genres = migG.toSet(),
            subgenres = migS.toSet(),
            moods = moods.map { it.value }.toSet(),
            country = twc.clsCountry,
            language = twc.clsLanguage,
            decade = twc.clsDecade,
            sources = srcs,
            needsReview = twc.needsReview ?: !twc.track.decadeConfirmed,
            artistDisplayByNorm = resolvedArtistMap,
            year = twc.track.year,
        )
    }

    // ---------- Workers ----------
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
    fun observeMainArtistTrackCount(artistId: Long): Flow<Int> = clsDao.observeMainArtistTrackCount(artistId)
    fun trackWithClassSnapshot(trackId: Long): TrackWithClass? =
        allTracksWithClass.value.firstOrNull { it.track.id == trackId }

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

    /** Clasifica únicamente UNA canción con la cascada gratuita (+ Gemini solo si Usar IA está activo). */
    fun classifySingleTrack(trackId: Long) {
        if (singleClassifyingTrackId.value != null) return
        singleClassifyingTrackId.value = trackId
        viewModelScope.launch {
            val summary = withContext(Dispatchers.IO) {
                midj.classifier.classifySingleTrack(
                    trackId = trackId,
                    settings = midj.settings,
                    isOnline = isOnline(),
                    runLog = midj.runLog,
                )
            }
            singleClassifyingTrackId.value = null
            _events.tryEmit(UndoMessage(summary))
        }
    }

    /** Propaga país, género base y estado de ánimo (si se marcó) a todas las canciones del artista principal. */
    fun applyTrackManualWithArtistPropagation(
        trackId: Long,
        artistId: Long?,
        artistName: String,
        genres: List<String>?,
        subgenres: List<String>?,
        language: String?,
        decade: Int?,
        artistCountry: String?,
        moods: List<String>? = null,
    ) {
        viewModelScope.launch {
            val count = withContext(Dispatchers.IO) {
                midj.classifier.saveTrackManualWithArtistPropagation(
                    trackId, artistId, genres, subgenres, language, decade, artistCountry, moods
                )
            }
            _events.tryEmit(UndoMessage("Corrección manual aplicada a $count canciones de $artistName."))
        }
    }

    // ---------- Chips de Mi DJ ----------
    fun toggleMoodChip(id: String) = updateChips { f ->
        f.copy(moods = if (id in f.moods) f.moods - id else f.moods + id)
    }

    fun toggleGenreChip(id: String) = updateChips { f ->
        val nextGenres = if (id in f.genres) f.genres - id else f.genres + id
        val nextSubs = if (nextGenres.isEmpty()) emptySet()
        else f.subgenres.filter { sub -> Taxonomy.parentOf(sub) in nextGenres }.toSet()
        f.copy(genres = nextGenres, subgenres = nextSubs)
    }

    fun toggleSubgenreChip(id: String) = updateChips { f ->
        f.copy(subgenres = if (id in f.subgenres) f.subgenres - id else f.subgenres + id)
    }

    fun toggleArtistChip(normArtist: String) = updateChips { f ->
        f.copy(artists = if (normArtist in f.artists) f.artists - normArtist else f.artists + normArtist)
    }

    fun setSelectedArtists(artists: Set<String>) = updateChips { f ->
        f.copy(artists = artists)
    }

    fun toggleCountryChip(code: String) = updateChips { f ->
        f.copy(countries = if (code in f.countries) f.countries - code else f.countries + code)
    }

    fun toggleLanguageChip(code: String) = updateChips { f ->
        f.copy(languages = if (code in f.languages) f.languages - code else f.languages + code)
    }

    fun toggleDecadeChip(dec: Int) = updateChips { f ->
        f.copy(decades = if (dec in f.decades) f.decades - dec else f.decades + dec)
    }

    fun setYearExpression(expr: String) = updateChips { f ->
        f.copy(yearExpression = expr)
    }

    fun toggleOriginChip(origin: OriginFilter) = updateChips { f ->
        f.copy(origins = if (origin in f.origins) f.origins - origin else f.origins + origin)
    }

    fun clearDjFilters() {
        djQuery.value = ""
        djChips.value = DjFilter()
    }

    // ---------- v1.1: Ordenamiento y agrupación persistente ----------
    fun setSortField(field: com.midj.core.filter.TrackSortField) {
        val cur = sortConfig.value
        val nextDir = if (cur.field == field) cur.direction
        else when (field) {
            com.midj.core.filter.TrackSortField.YEAR,
            com.midj.core.filter.TrackSortField.DATE_ADDED -> com.midj.core.filter.SortDirection.DESC
            else -> com.midj.core.filter.SortDirection.ASC
        }
        if (field == com.midj.core.filter.TrackSortField.SHUFFLE) {
            sortShuffleSeed.value = System.nanoTime()
        }
        viewModelScope.launch { midj.settings.saveSortConfig(field, nextDir, cur.showArtistHeaders) }
    }

    fun toggleSortDirection() {
        val cur = sortConfig.value
        val next = cur.direction.toggle()
        viewModelScope.launch { midj.settings.saveSortConfig(cur.field, next, cur.showArtistHeaders) }
    }

    fun setShowArtistHeaders(show: Boolean) {
        val cur = sortConfig.value
        viewModelScope.launch { midj.settings.saveSortConfig(cur.field, cur.direction, show) }
    }

    fun reshuffleSortOrder() {
        sortShuffleSeed.value = System.nanoTime()
        val cur = sortConfig.value
        if (cur.field != com.midj.core.filter.TrackSortField.SHUFFLE) {
            viewModelScope.launch {
                midj.settings.saveSortConfig(
                    com.midj.core.filter.TrackSortField.SHUFFLE,
                    cur.direction,
                    cur.showArtistHeaders,
                )
            }
        }
    }

    // ---------- Ordenamiento persistente para Biblioteca → Canciones ----------
    fun setLibrarySortField(field: com.midj.core.filter.TrackSortField) {
        val cur = librarySortConfig.value
        val nextDir = if (cur.field == field) cur.direction
        else when (field) {
            com.midj.core.filter.TrackSortField.YEAR,
            com.midj.core.filter.TrackSortField.DATE_ADDED -> com.midj.core.filter.SortDirection.DESC
            else -> com.midj.core.filter.SortDirection.ASC
        }
        if (field == com.midj.core.filter.TrackSortField.SHUFFLE) {
            librarySortShuffleSeed.value = System.nanoTime()
        }
        viewModelScope.launch { midj.settings.saveLibrarySortConfig(field, nextDir, cur.showArtistHeaders) }
    }

    fun toggleLibrarySortDirection() {
        val cur = librarySortConfig.value
        val next = cur.direction.toggle()
        viewModelScope.launch { midj.settings.saveLibrarySortConfig(cur.field, next, cur.showArtistHeaders) }
    }

    fun setLibraryShowArtistHeaders(show: Boolean) {
        val cur = librarySortConfig.value
        viewModelScope.launch { midj.settings.saveLibrarySortConfig(cur.field, cur.direction, show) }
    }

    fun reshuffleLibrarySortOrder() {
        librarySortShuffleSeed.value = System.nanoTime()
        val cur = librarySortConfig.value
        if (cur.field != com.midj.core.filter.TrackSortField.SHUFFLE) {
            viewModelScope.launch {
                midj.settings.saveLibrarySortConfig(
                    com.midj.core.filter.TrackSortField.SHUFFLE,
                    cur.direction,
                    cur.showArtistHeaders,
                )
            }
        }
    }

    // ---------- v1.1: Apariencia, Idioma, Visualizador y Modo avanzado ----------
    fun setCoverStyle(style: CoverStyle) {
        viewModelScope.launch { midj.settings.setCoverStyle(style) }
    }

    fun setFontScale(scale: AppFontScale) {
        viewModelScope.launch { midj.settings.setFontScale(scale) }
    }

    fun setLanguage(lang: AppLanguage) {
        viewModelScope.launch { midj.settings.setLanguage(lang) }
    }

    fun setVisualizerEnabled(enabled: Boolean) {
        midj.visualizer.enabled = enabled
        viewModelScope.launch { midj.settings.setVisualizerEnabled(enabled) }
    }

    fun setAdvancedFiltersDefault(enabled: Boolean) {
        viewModelScope.launch { midj.settings.setAdvancedFiltersDefault(enabled) }
    }

    // ---------- v1.3: Pulsar AccentTheme, AMOLED, Notificaciones Media3 y Karaoke ----------
    fun setAccentMode(mode: com.midj.core.theme.AccentMode) {
        viewModelScope.launch { midj.settings.setAccentMode(mode) }
    }

    fun setAmoledPureBlack(enabled: Boolean) {
        viewModelScope.launch { midj.settings.setAmoledPureBlack(enabled) }
    }

    fun setNotificationExtraControls(enabled: Boolean) {
        viewModelScope.launch { midj.settings.setNotificationExtraControls(enabled) }
    }

    fun setKaraokeDefaultMode(mode: com.midj.app.data.KaraokeDefaultMode) {
        viewModelScope.launch { midj.settings.setKaraokeDefaultMode(mode) }
    }

    fun setKaraokeKeepScreenOn(enabled: Boolean) {
        viewModelScope.launch { midj.settings.setKaraokeKeepScreenOn(enabled) }
    }

    fun setKaraokeMicSensitivity(percent: Int) {
        viewModelScope.launch { midj.settings.setKaraokeMicSensitivity(percent) }
    }

    fun setKaraokeElasticSweep(enabled: Boolean) {
        viewModelScope.launch { midj.settings.setKaraokeElasticSweep(enabled) }
    }

    fun setKaraokeBluetoothLatencyMs(ms: Int) {
        viewModelScope.launch { midj.settings.setKaraokeBluetoothLatencyMs(ms) }
    }

    // ---------- v1.6 Parte 1: Modelos ONNX offline y Separación Vocal ----------
    fun isVocalSeparatorModelReady(): Boolean =
        midj.aiModels.isModelReady(com.midj.app.ai.OnnxModelSlot.VOCAL_SEPARATOR)

    fun downloadAiModel(slot: com.midj.app.ai.OnnxModelSlot) {
        if (!isOnline()) {
            _events.tryEmit(UndoMessage("Sin conexión a internet para descargar el modelo ONNX."))
            return
        }
        midj.aiModels.downloadModel(slot)
    }

    fun cancelAiModelDownload(slot: com.midj.app.ai.OnnxModelSlot) {
        midj.aiModels.cancelDownload(slot)
    }

    fun deleteAiModel(slot: com.midj.app.ai.OnnxModelSlot) {
        midj.aiModels.deleteModel(slot)
        _events.tryEmit(UndoMessage("Modelo ${slot.titleEs} eliminado."))
    }

    fun importLocalAiModel(slot: com.midj.app.ai.OnnxModelSlot, uri: Uri) {
        midj.aiModels.importLocalModel(slot, uri)
    }

    fun clearAllSeparatedStems() {
        val currentStem = midj.stemMixer.activeStemTrackId.value
        if (currentStem > 0L) {
            player.setKaraokeStemMode(currentStem, enabled = false)
        }
        viewModelScope.launch(Dispatchers.IO) {
            midj.aiModels.clearAllStems()
            _events.tryEmit(UndoMessage("Caché de pistas separadas limpiada."))
        }
    }

    fun setSeparationProfile(profile: com.midj.app.data.SeparationProfile) {
        viewModelScope.launch { midj.settings.setSeparationProfile(profile) }
    }

    fun setOnnxAccelerator(mode: com.midj.app.data.OnnxAcceleratorMode) {
        viewModelScope.launch { midj.settings.setOnnxAccelerator(mode) }
    }

    fun setAutoSyncLyricsOnPrepare(enabled: Boolean) {
        viewModelScope.launch { midj.settings.setAutoSyncLyricsOnPrepare(enabled) }
    }

    fun setStemVocalGain(trackId: Long, gain: Float) {
        val vg = gain.coerceIn(0f, 1f)
        val ig = midj.stemMixer.instrumentalGain.value
        midj.stemMixer.setVocalGain(vg)
        if (trackId > 0L && midj.stemMixer.activeStemTrackId.value != trackId && midj.aiModels.hasReadyStems(trackId)) {
            player.setKaraokeStemMode(trackId, enabled = true, vocalGain = vg, instrumentalGain = ig)
        } else {
            player.setKaraokeStemMix(vocalGain = vg, instrumentalGain = ig)
        }
    }

    fun setStemInstrumentalGain(trackId: Long, gain: Float) {
        val ig = gain.coerceIn(0f, 1f)
        val vg = midj.stemMixer.vocalGain.value
        midj.stemMixer.setInstrumentalGain(ig)
        if (trackId > 0L && midj.stemMixer.activeStemTrackId.value != trackId && midj.aiModels.hasReadyStems(trackId)) {
            player.setKaraokeStemMode(trackId, enabled = true, vocalGain = vg, instrumentalGain = ig)
        } else {
            player.setKaraokeStemMix(vocalGain = vg, instrumentalGain = ig)
        }
    }

    fun applyStemMixPreset(trackId: Long, preset: com.midj.core.audio.StemMixPreset) {
        val vg = preset.vocalGain
        val ig = preset.instrumentalGain
        midj.stemMixer.setStemMix(vocalGain = vg, instrumentalGain = ig)
        if (trackId > 0L && midj.stemMixer.activeStemTrackId.value != trackId && midj.aiModels.hasReadyStems(trackId)) {
            player.setKaraokeStemMode(trackId, enabled = true, vocalGain = vg, instrumentalGain = ig)
        } else {
            player.setKaraokeStemMix(vocalGain = vg, instrumentalGain = ig)
        }
    }

    fun cancelVocalSeparation() {
        midj.vocalSeparator.cancel()
    }

    fun cancelForcedAlignment() {
        midj.forcedAligner.cancel()
    }

    fun clearAiDiagnostics() {
        midj.aiDiagnostics.clear()
    }

    /** Ejecuta Alineación Forzada CTC palabra por palabra sobre vocals.wav y actualiza la UI al instante. */
    fun alignLyricsWithAi(
        trackId: Long,
        songTitle: String = "",
        continueDiagnosticLog: Boolean = false,
    ) {
        if (trackId <= 0L) return
        if (midj.vocalSeparator.state.value.running) {
            _events.tryEmit(UndoMessage("Espera a que termine la separación vocal antes de alinear con IA."))
            return
        }
        if (!midj.aiModels.isModelReady(com.midj.app.ai.OnnxModelSlot.WORD_ALIGNER_CTC)) {
            _events.tryEmit(UndoMessage("Descarga el Alineador CTC (ONNX) en Ajustes → Karaoke y Letras."))
            return
        }
        if (!midj.aiModels.hasReadyStems(trackId)) {
            _events.tryEmit(UndoMessage("Primero prepara la pista (Separador Vocal) para obtener vocals.wav."))
            return
        }
        midj.forcedAligner.alignSong(
            songId = trackId,
            songTitle = songTitle,
            continueDiagnosticLog = continueDiagnosticLog,
            onAligned = { enhancedLrc ->
                viewModelScope.launch {
                    val parsed = com.midj.core.lyrics.LrcParser.parse(enhancedLrc)
                    if (lyricsUi.value.trackId == trackId) {
                        lyricsUi.value = lyricsUi.value.copy(
                            loading = false,
                            showSearchPicker = false,
                            resolution = com.midj.app.lyrics.LyricsResolution.Ready(
                                parsed = parsed,
                                rawSynced = enhancedLrc,
                                rawPlain = parsed.plainText,
                                source = com.midj.core.lyrics.LyricsSource.AI_CTC_ALIGNED,
                                offsetMs = 0L,
                                isManualSelection = true,
                            ),
                        )
                    }
                    _events.tryEmit(UndoMessage("Letra sincronizada palabra por palabra con IA offline."))
                }
            },
        )
    }

    /**
     * Activa o desactiva Modo Karaoke IA (pistas separadas) para [trackId]:
     *  - Si ya está activo en stems, vuelve al archivo original.
     *  - Si los stems están listos en caché, cambia al flujo dual sincronizado al instante.
     *  - Si no existen stems aún y el modelo está descargado, inicia la separación en segundo plano,
     *    activa el flujo dual al terminar y, si «Auto-sincronizar letra al preparar pista» está activo
     *    y el Alineador CTC está descargado, alinea palabra por palabra automáticamente.
     */
    fun toggleOrPrepareKaraokeStems(trackId: Long) {
        if (trackId <= 0L) return
        if (midj.stemMixer.activeStemTrackId.value == trackId) {
            player.setKaraokeStemMode(trackId, enabled = false)
            return
        }
        if (midj.aiModels.hasReadyStems(trackId)) {
            midj.stemMixer.setStemMix(vocalGain = 0f, instrumentalGain = 1f)
            player.setKaraokeStemMode(trackId, enabled = true, vocalGain = 0f, instrumentalGain = 1f)
            return
        }
        if (!midj.aiModels.isModelReady(com.midj.app.ai.OnnxModelSlot.VOCAL_SEPARATOR)) {
            _events.tryEmit(UndoMessage("Descarga el Separador Vocal (ONNX) en Ajustes → Karaoke y Letras."))
            return
        }
        // Asegura que la sesión CTC no siga viva en memoria nativa al iniciar UVR-MDX-NET
        midj.forcedAligner.cancel()
        viewModelScope.launch {
            val track = withContext(Dispatchers.IO) { dao.track(trackId) } ?: return@launch
            midj.vocalSeparator.separateSong(
                songId = track.id,
                songTitle = track.title,
                sourceUri = Uri.parse(track.uri),
                onFinished = {
                    viewModelScope.launch {
                        // Si sigue sonando esta misma canción al terminar, activa Modo Karaoke IA al instante
                        val playingId = player.state.value.queue
                            .getOrNull(player.state.value.currentIndex)?.mediaId?.toLongOrNull()
                        if (playingId == track.id) {
                            midj.stemMixer.setStemMix(vocalGain = 0f, instrumentalGain = 1f)
                            player.setKaraokeStemMode(track.id, enabled = true, vocalGain = 0f, instrumentalGain = 1f)
                        }
                        _events.tryEmit(UndoMessage("Pista Karaoke lista para «${track.title}»."))

                        // Flujo automático integrado: respeta la preferencia «Auto-sincronizar letra al preparar pista»
                        val autoSync = midj.settings.offlineAiNow().autoSyncLyricsOnPrepare
                        if (autoSync && midj.aiModels.isModelReady(com.midj.app.ai.OnnxModelSlot.WORD_ALIGNER_CTC)) {
                            val hasLyrics = withContext(Dispatchers.IO) { midj.db.lyrics().get(track.id) != null }
                            if (hasLyrics) {
                                alignLyricsWithAi(
                                    trackId = track.id,
                                    songTitle = track.title,
                                    continueDiagnosticLog = true,
                                )
                            }
                        }
                    }
                },
            )
        }
    }

    fun clearAllLyricsCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { midj.db.lyrics().clearAll() }
            lyricsUi.value = LyricsUiState()
            _events.tryEmit(UndoMessage("Caché de letras limpiada."))
        }
    }

    fun setBulkImportMarkReviewed(enabled: Boolean) {
        bulkImportMarkReviewed.value = enabled
    }

    private fun updateChips(fn: (DjFilter) -> DjFilter) {
        djChips.value = fn(djChips.value)
    }

    // ---------- Listas guardadas ----------
    fun saveCurrentDjList(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val q = djQuery.value.trim()
        val json = DjFilterCodec.encode(djChips.value)
        viewModelScope.launch(Dispatchers.IO) {
            djDao.insertSavedList(
                SavedListEntity(
                    name = clean,
                    queryText = q,
                    filterJson = json,
                    createdAt = System.currentTimeMillis(),
                )
            )
            _events.tryEmit(UndoMessage("Lista «$clean» guardada."))
        }
    }

    fun loadSavedList(list: SavedListEntity) {
        djQuery.value = list.queryText
        djChips.value = DjFilterCodec.decode(list.filterJson)
    }

    fun deleteSavedList(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { djDao.deleteSavedList(id) }
    }

    // ---------- Exclusiones (por hoy / siempre + Deshacer) ----------
    fun addExclusion(type: ExclusionType, rawValue: String, displayName: String, scope: ExclusionScope) {
        val normalized = when (type) {
            ExclusionType.TRACK, ExclusionType.GENRE -> rawValue.trim()
            ExclusionType.ARTIST, ExclusionType.ALBUM -> TextNorm.normalize(rawValue)
        }
        if (normalized.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            djDao.upsertExclusion(
                ExclusionEntity(
                    type = type.name,
                    value = normalized,
                    displayName = displayName,
                    scope = scope.name,
                    activeDate = todayIso(),
                    createdAt = System.currentTimeMillis(),
                )
            )
            _events.tryEmit(
                UndoMessage(
                    message = "${type.label} «$displayName» excluido (${scope.label.lowercase()}).",
                    undoExclusionType = type.name,
                    undoExclusionValue = normalized,
                )
            )
        }
    }

    fun undoExclusion(type: String, value: String) {
        viewModelScope.launch(Dispatchers.IO) { djDao.deleteExclusionByKey(type, value) }
    }

    fun removeExclusion(id: Long) {
        viewModelScope.launch(Dispatchers.IO) { djDao.deleteExclusion(id) }
    }

    fun clearAllExclusions() {
        viewModelScope.launch(Dispatchers.IO) { djDao.clearAllExclusions() }
    }

    // ---------- Registro de análisis ----------
    fun clearRunLog() = midj.runLog.clear()
    fun runLogFullText(): String = midj.runLog.fullText()

    // ---------- Ajustes IA y correcciones ----------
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
        moods: List<String>? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            midj.classifier.saveBatchTrackCorrection(trackIds, genres, subgenres, language, decade, artistCountry, moods)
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

    // ---------- Fase 6: Exportador / Importador inteligente en texto plano ----------
    fun generateBulkArtistList(mode: BulkExportMode) {
        bulkExportMode.value = mode
        if (bulkExportBusy.value) return
        bulkExportBusy.value = true
        viewModelScope.launch {
            val (text, count) = withContext(Dispatchers.IO) {
                midj.classifier.exportCompactArtistsForAi(mode)
            }
            bulkExportText.value = text
            bulkExportCount.value = count
            bulkExportBusy.value = false
        }
    }

    fun saveBulkExportTxtTo(uri: Uri) {
        val text = bulkExportText.value
        if (text.isBlank()) return
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    } ?: error("No se pudo abrir el archivo de destino")
                    "Lista de ${bulkExportCount.value} artistas guardada como .txt."
                }.getOrElse { "Error al guardar .txt: ${it.message ?: it.javaClass.simpleName}" }
            }
            _events.tryEmit(UndoMessage(msg))
        }
    }

    fun updateBulkImportRawText(raw: String) {
        bulkImportRawText.value = raw
        bulkImportPreview.value = null
        bulkImportMessage.value = null
    }

    fun setBulkImportOverwriteManual(overwrite: Boolean) {
        bulkImportOverwriteManual.value = overwrite
        // Si ya había una vista previa analizada, la recalculamos al vuelo para reflejar el cambio.
        if (bulkImportPreview.value != null && bulkImportRawText.value.isNotBlank()) {
            analyzeBulkImportText()
        }
    }

    fun loadBulkImportTxtFrom(uri: Uri) {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { inp ->
                        inp.bufferedReader(Charsets.UTF_8).readText()
                    }
                }.getOrNull()
            }
            if (loaded != null) {
                bulkImportRawText.value = loaded
                bulkImportPreview.value = null
                bulkImportMessage.value = "Archivo .txt cargado (${loaded.lines().count { it.isNotBlank() }} líneas). Pulsa «Analizar»."
            } else {
                bulkImportMessage.value = "No se pudo leer el archivo .txt seleccionado."
            }
        }
    }

    fun analyzeBulkImportText() {
        val raw = bulkImportRawText.value
        if (raw.isBlank() || bulkImportBusy.value) return
        bulkImportBusy.value = true
        bulkImportMessage.value = null
        val overwrite = bulkImportOverwriteManual.value
        viewModelScope.launch {
            val preview = withContext(Dispatchers.IO) {
                midj.classifier.previewBulkTextImport(raw, overwrite)
            }
            bulkImportPreview.value = preview
            bulkImportBusy.value = false
        }
    }

    fun applyBulkImportPreview() {
        val preview = bulkImportPreview.value ?: return
        if (!preview.hasApplicableChanges || bulkImportBusy.value) return
        bulkImportBusy.value = true
        val overwrite = bulkImportOverwriteManual.value
        val markReviewed = bulkImportMarkReviewed.value
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                midj.classifier.applyBulkTextImport(preview, overwrite, markReviewed, midj.runLog)
            }
            bulkImportBusy.value = false
            bulkImportPreview.value = null
            val reviewedNote = if (markReviewed) " · Marcadas como revisadas." else "."
            val msg = "Clasificación aplicada [Manual]: ${res.artistsUpdated} artistas y ${res.tracksUpdated} canciones" +
                (if (res.exceptionsApplied > 0) " (${res.exceptionsApplied} excepciones por pista)" else "") +
                reviewedNote
            bulkImportMessage.value = msg
            _events.tryEmit(UndoMessage(msg))
        }
    }

    fun clearBulkImportSession() {
        bulkImportRawText.value = ""
        bulkImportPreview.value = null
        bulkImportMessage.value = null
    }

    /** Re-evaluación instantánea 100 % sin internet: reglas locales + idiomas + moods (sin pisar [Manual]). */
    fun reevaluateOfflineNow() {
        if (offlineReevalBusy.value) return
        offlineReevalBusy.value = true
        offlineReevalMessage.value = "Re-evaluando reglas, idiomas y estados de ánimo…"
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                midj.classifier.reevaluateOfflineRulesAndMoods(midj.runLog)
            }
            offlineReevalBusy.value = false
            val msg = "Listo (sin internet): ${res.totalTracks} canciones evaluadas · " +
                "Idioma: ${res.withLanguage} · Estado de ánimo: ${res.withMoods} · Por revisar: ${res.reviewTracks}."
            offlineReevalMessage.value = msg
            _events.tryEmit(UndoMessage(msg))
        }
    }

    fun exportCorrectionsTo(uri: Uri) {
        viewModelScope.launch {
            backupStatus.value = "Exportando respaldo JSON…"
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val res = midj.classifier.exportCorrectionsJson()
                    getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(res.json.toByteArray(Charsets.UTF_8))
                    } ?: error("No se pudo abrir el archivo de destino")
                    "Respaldo JSON exportado: ${res.artistCount} artistas y ${res.trackCount} canciones " +
                        "(géneros, subgéneros, país, idioma, década y estado de ánimo)."
                }.getOrElse { "Error al exportar: ${it.message ?: it.javaClass.simpleName}" }
            }
            backupStatus.value = msg
            _events.tryEmit(UndoMessage(msg))
        }
    }

    fun importCorrectionsFrom(uri: Uri) {
        viewModelScope.launch {
            backupStatus.value = "Restaurando respaldo JSON…"
            val msg = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = getApplication<Application>().contentResolver.openInputStream(uri)?.use { inp ->
                        inp.bufferedReader(Charsets.UTF_8).readText()
                    } ?: error("No se pudo leer el archivo")
                    val (artistsN, tracksN) = midj.classifier.importCorrectionsJson(raw)
                    "Respaldo restaurado: $artistsN artistas y $tracksN canciones actualizadas."
                }.getOrElse { "Error al importar: ${it.message ?: it.javaClass.simpleName}" }
            }
            backupStatus.value = msg
            _events.tryEmit(UndoMessage(msg))
        }
    }

    // ---------- Letras en tiempo real (Karaoke bajo demanda + LRCLIB + caché Room) ----------
    data class LyricsUiState(
        val trackId: Long = -1L,
        val title: String = "",
        val artist: String = "",
        val loading: Boolean = false,
        val resolution: com.midj.app.lyrics.LyricsResolution? = null,
        val searchCandidates: List<com.midj.core.lyrics.LyricsCandidate> = emptyList(),
        val searchBusy: Boolean = false,
        val searchError: String? = null,
        val showSearchPicker: Boolean = false,
        val cleanedQuery: String = "",
    )

    val lyricsUi = MutableStateFlow(LyricsUiState())
    private var lyricsJob: kotlinx.coroutines.Job? = null

    /** Carga la letra únicamente bajo demanda cuando el usuario abre la vista de letras. */
    fun loadLyricsForTrack(trackId: Long, bypassCache: Boolean = false) {
        if (trackId <= 0L) {
            lyricsUi.value = LyricsUiState()
            return
        }
        val cur = lyricsUi.value
        if (!bypassCache && cur.trackId == trackId && !cur.loading && cur.resolution != null) {
            return
        }
        lyricsJob?.cancel()
        lyricsJob = viewModelScope.launch {
            val track = withContext(Dispatchers.IO) { dao.track(trackId) }
            if (track == null) {
                lyricsUi.value = LyricsUiState(trackId = trackId)
                return@launch
            }
            val defaultQuery = listOf(
                com.midj.core.lyrics.LyricsQueryCleaner.cleanArtist(track.artistDisplay),
                com.midj.core.lyrics.LyricsQueryCleaner.cleanTitle(track.title),
            ).filter { it.isNotBlank() }.joinToString(" ")

            lyricsUi.value = LyricsUiState(
                trackId = track.id,
                title = track.title,
                artist = track.artistDisplay,
                loading = true,
                cleanedQuery = defaultQuery,
            )

            val res = withContext(Dispatchers.IO) {
                midj.lyrics.loadForTrack(
                    track = track,
                    treeUriStr = folderUri.value,
                    isOnline = isOnline(),
                    bypassCache = bypassCache,
                )
            }

            lyricsUi.value = when (res) {
                is com.midj.app.lyrics.LyricsResolution.ChooseCandidate -> LyricsUiState(
                    trackId = track.id,
                    title = track.title,
                    artist = track.artistDisplay,
                    loading = false,
                    resolution = res,
                    searchCandidates = res.candidates,
                    showSearchPicker = true,
                    cleanedQuery = listOf(res.cleanedArtist, res.cleanedTitle)
                        .filter { it.isNotBlank() }.joinToString(" "),
                )
                else -> LyricsUiState(
                    trackId = track.id,
                    title = track.title,
                    artist = track.artistDisplay,
                    loading = false,
                    resolution = res,
                    cleanedQuery = defaultQuery,
                )
            }
        }
    }

    fun pickLyricsCandidate(trackId: Long, candidate: com.midj.core.lyrics.LyricsCandidate) {
        viewModelScope.launch {
            val ready = withContext(Dispatchers.IO) {
                midj.lyrics.saveCandidate(
                    trackId = trackId,
                    candidate = candidate,
                    source = com.midj.core.lyrics.LyricsSource.LRCLIB_MANUAL_PICK,
                    isManualSelection = true,
                )
            }
            lyricsUi.value = lyricsUi.value.copy(
                resolution = ready,
                showSearchPicker = false,
                searchError = null,
            )
            _events.tryEmit(UndoMessage("Letra fijada en caché local (protegida)."))
        }
    }

    fun searchLyricsAlternatives(trackId: Long, customQuery: String) {
        val q = customQuery.trim()
        if (q.isEmpty()) return
        if (!isOnline()) {
            lyricsUi.value = lyricsUi.value.copy(
                showSearchPicker = true,
                searchBusy = false,
                searchError = "Sin conexión a internet para buscar en LRCLIB.",
            )
            return
        }
        viewModelScope.launch {
            lyricsUi.value = lyricsUi.value.copy(
                showSearchPicker = true,
                searchBusy = true,
                searchError = null,
                cleanedQuery = q,
            )
            val track = withContext(Dispatchers.IO) { dao.track(trackId) }
            val result = withContext(Dispatchers.IO) {
                midj.lyrics.searchAlternatives(
                    query = q,
                    durationMs = track?.durationMs ?: 0L,
                    targetTitle = track?.title.orEmpty(),
                    targetArtist = track?.artistDisplay.orEmpty(),
                )
            }
            result.onSuccess { list ->
                lyricsUi.value = lyricsUi.value.copy(
                    searchBusy = false,
                    searchCandidates = list,
                    searchError = if (list.isEmpty()) "No se encontraron resultados en LRCLIB para «$q»." else null,
                )
            }.onFailure { err ->
                lyricsUi.value = lyricsUi.value.copy(
                    searchBusy = false,
                    searchError = "Error al consultar LRCLIB: ${err.message ?: "red no disponible"}",
                )
            }
        }
    }

    fun openLyricsSearchPicker() {
        val cur = lyricsUi.value
        lyricsUi.value = cur.copy(showSearchPicker = true)
        if (cur.searchCandidates.isEmpty() && cur.cleanedQuery.isNotBlank() && !cur.searchBusy) {
            searchLyricsAlternatives(cur.trackId, cur.cleanedQuery)
        }
    }

    fun closeLyricsSearchPicker() {
        lyricsUi.value = lyricsUi.value.copy(showSearchPicker = false)
    }

    fun saveManualLyrics(trackId: Long, rawText: String) {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                midj.lyrics.saveManualLyrics(trackId, rawText)
            }
            if (saved != null) {
                lyricsUi.value = lyricsUi.value.copy(
                    resolution = saved,
                    showSearchPicker = false,
                    searchError = null,
                )
                val kind = if (saved.parsed.isSynced) "sincronizada (.lrc)" else "en texto plano"
                _events.tryEmit(UndoMessage("Letra $kind fijada en caché local."))
            } else {
                lyricsUi.value = lyricsUi.value.copy(
                    resolution = com.midj.app.lyrics.LyricsResolution.NotFound(
                        message = "Letra eliminada de la caché local.",
                        cleanedTitle = lyricsUi.value.title,
                        cleanedArtist = lyricsUi.value.artist,
                    ),
                    showSearchPicker = false,
                )
                _events.tryEmit(UndoMessage("Letra eliminada de la caché."))
            }
        }
    }

    /** Ajusta la sincronía fina y la guarda automáticamente por canción en Room. */
    fun adjustLyricsOffset(trackId: Long, deltaMs: Long) {
        val ready = lyricsUi.value.resolution as? com.midj.app.lyrics.LyricsResolution.Ready ?: return
        if (lyricsUi.value.trackId != trackId) return
        val maxOff = com.midj.app.lyrics.LyricsRepository.MAX_OFFSET_MS
        val next = (ready.offsetMs + deltaMs).coerceIn(-maxOff, maxOff)
        setLyricsOffset(trackId, next)
    }

    fun setLyricsOffset(trackId: Long, newOffsetMs: Long) {
        val ready = lyricsUi.value.resolution as? com.midj.app.lyrics.LyricsResolution.Ready ?: return
        if (lyricsUi.value.trackId != trackId) return
        val maxOff = com.midj.app.lyrics.LyricsRepository.MAX_OFFSET_MS
        val clamped = newOffsetMs.coerceIn(-maxOff, maxOff)
        lyricsUi.value = lyricsUi.value.copy(resolution = ready.copy(offsetMs = clamped))
        viewModelScope.launch(Dispatchers.IO) {
            midj.lyrics.updateOffset(trackId, clamped)
        }
    }

    /** Tap-to-Sync: calcula el offset exacto sin límite de ±2.5 s y lo guarda al instante en Room. */
    fun applyTapToSync(trackId: Long, targetLineTimeMs: Long, currentPositionMs: Long) {
        val exactOffset = com.midj.core.lyrics.KaraokeTimeline.computeTapToSyncOffset(
            targetLineTimeMs = targetLineTimeMs,
            currentPositionMs = currentPositionMs,
        )
        setLyricsOffset(trackId, exactOffset)
    }

    private fun isOnline(): Boolean {
        val cm = getApplication<Application>().getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun todayIso(): String = LocalDate.now().toString()

    override fun onCleared() {
        lyricsJob?.cancel()
        player.release()
        super.onCleared()
    }
}
