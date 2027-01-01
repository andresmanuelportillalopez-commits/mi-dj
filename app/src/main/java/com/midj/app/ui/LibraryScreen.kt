package com.midj.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.midj.app.data.AlbumRow
import com.midj.app.data.ArtistRow
import com.midj.app.data.TrackEntity
import com.midj.core.TextNorm
import com.midj.core.filter.FastScrollLabelFormatter
import com.midj.core.filter.SortDirection
import com.midj.core.filter.SortableTrackMeta
import com.midj.core.filter.TrackSortConfig
import com.midj.core.filter.TrackSortField

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    vm: MainViewModel,
    onPickFolder: () -> Unit,
    onOpenArtist: (Long) -> Unit,
    onOpenAlbum: (String, String?) -> Unit,
    onOpenTrackClassify: (Long) -> Unit,
    onRequestExclude: (TrackEntity) -> Unit,
) {
    val folder by vm.folderUri.collectAsState()
    val scan by vm.scan.collectAsState()
    val query by vm.query.collectAsState()
    val tracks by vm.tracks.collectAsState()
    val artists by vm.artists.collectAsState()
    val albums by vm.albums.collectAsState()
    val totalCount by vm.trackCount.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val libSort by vm.librarySortConfig.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showSortSheet by remember { mutableStateOf(false) }

    val s = LocalAppStrings.current
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(s.libraryTitle)
                    if (totalCount > 0) {
                        Text(
                            if (s.isEnglish) "$totalCount tracks" else "$totalCount canciones",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            actions = {
                if (tab == 0 && totalCount > 0) {
                    IconButton(onClick = { showSortSheet = true }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            MiDjIcons.SortGroup,
                            "Ordenar canciones",
                            tint = if (libSort.field != TrackSortField.TITLE || libSort.direction != SortDirection.ASC)
                                MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (folder != null && !scan.running) {
                    IconButton(onClick = vm::rescan, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Refresh, "Volver a escanear")
                    }
                }
            },
        )

        if (scan.running) {
            ScanProgressCard(scan)
        } else if (scan.message?.startsWith("Error") == true) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    scan.message!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        if (folder == null && totalCount == 0 && !scan.running) {
            EmptyFolderState(onPickFolder)
            return
        }

        OutlinedTextField(
            value = query,
            onValueChange = { vm.query.value = it },
            placeholder = { Text("Buscar canción, artista o álbum") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { vm.query.value = "" }) {
                        Icon(Icons.Filled.Close, "Borrar búsqueda")
                    }
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )

        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Canciones (${tracks.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Artistas (${artists.size})") })
            Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Álbumes (${albums.size})") })
        }

        when (tab) {
            0 -> TracksTab(
                tracks = tracks,
                currentId = playerState.queue.getOrNull(playerState.currentIndex)?.mediaId,
                vm = vm,
                sortConfig = libSort,
                onOpenSort = { showSortSheet = true },
                onOpenTrackClassify = onOpenTrackClassify,
                onRequestExclude = onRequestExclude,
            )
            1 -> ArtistsTab(artists, onOpenArtist)
            2 -> AlbumsTab(albums, onOpenAlbum)
        }
    }

    if (showSortSheet) {
        SortGroupBottomSheet(
            config = libSort,
            onSelectField = vm::setLibrarySortField,
            onToggleDirection = vm::toggleLibrarySortDirection,
            onSetShowArtistHeaders = vm::setLibraryShowArtistHeaders,
            onReshuffle = vm::reshuffleLibrarySortOrder,
            onDismiss = { showSortSheet = false },
        )
    }
}

@Composable
private fun ScanProgressCard(scan: ScanUi) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val label = if (scan.total > 0) "Escaneando: ${scan.done} de ${scan.total}" else "Buscando archivos…"
            Text(label, style = MaterialTheme.typography.titleMedium)
            if (scan.total > 0) {
                LinearProgressIndicator(
                    progress = { (scan.done.toFloat() / scan.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(8.dp))
            }
        }
    }
}

@Composable
private fun EmptyFolderState(onPickFolder: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(Icons.Filled.FolderOpen, null, modifier = Modifier.size(64.dp),
                tint = MaterialTheme.colorScheme.primary)
            Text("Elige tu carpeta de música", style = MaterialTheme.typography.titleLarge)
            Text(
                "Pulsar solo lee tus archivos. Nunca los borra, mueve ni modifica.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BigButton("Elegir carpeta", Icons.Filled.FolderOpen, onClick = onPickFolder,
                modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun TracksTab(
    tracks: List<TrackEntity>,
    currentId: String?,
    vm: MainViewModel,
    sortConfig: TrackSortConfig = TrackSortConfig(),
    onOpenSort: (() -> Unit)? = null,
    extraSubtitle: ((TrackEntity) -> String?)? = null,
    onOpenTrackClassify: ((Long) -> Unit)? = null,
    onRequestExclude: ((TrackEntity) -> Unit)? = null,
) {
    val s = LocalAppStrings.current
    if (tracks.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("No hay canciones que coincidan.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val listState = rememberLazyListState()
    val showArtistDividers = sortConfig.field == TrackSortField.ARTIST && sortConfig.showArtistHeaders

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item(key = "lib_tracks_header") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BigButton("Reproducir", Icons.Filled.PlayArrow, onClick = { vm.player.play(tracks, 0) },
                            modifier = Modifier.weight(1f))
                        BigButton("Aleatorio", Icons.Filled.Shuffle, onClick = { vm.player.play(tracks, 0, shuffle = true) },
                            modifier = Modifier.weight(1f), tonal = true)
                    }
                    if (onOpenSort != null) {
                        val fieldLabel = if (s.isEnglish) sortConfig.field.labelEn else sortConfig.field.labelEs
                        val dirArrow = if (sortConfig.field == TrackSortField.SHUFFLE) ""
                        else if (sortConfig.direction == SortDirection.ASC) " ↑" else " ↓"
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${tracks.size} canciones",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ActionPillButton(
                                text = "${s.sortGroupBtn} · $fieldLabel$dirArrow",
                                icon = MiDjIcons.SortGroup,
                                active = sortConfig.field != TrackSortField.TITLE ||
                                    sortConfig.direction != SortDirection.ASC,
                                onClick = onOpenSort,
                            )
                        }
                    }
                }
            }
            itemsIndexed(tracks, key = { _, t -> t.id }) { index, t ->
                if (showArtistDividers) {
                    val currNorm = TextNorm.normalize(t.artistDisplay)
                    val prevNorm = tracks.getOrNull(index - 1)?.let { TextNorm.normalize(it.artistDisplay) }
                    if (currNorm != prevNorm) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                t.artistDisplay,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
                val dateSubtitle = if (extraSubtitle == null && sortConfig.field == TrackSortField.DATE_ADDED) {
                    FastScrollLabelFormatter.monthYearOf(
                        t.lastModified.takeIf { it > 0L } ?: t.scannedAt,
                        english = s.isEnglish,
                    )
                } else extraSubtitle?.invoke(t)

                TrackRow(
                    track = t,
                    highlighted = currentId == t.id.toString(),
                    extraSubtitle = dateSubtitle,
                    onClick = { vm.player.play(tracks, index) },
                    onPlayNext = { vm.player.playNext(t) },
                    onAddToQueue = { vm.player.addToQueue(t) },
                    onEditClassification = onOpenTrackClassify?.let { cb -> { cb(t.id) } },
                    onClassifyNow = { vm.classifySingleTrack(t.id) },
                    onExclude = onRequestExclude?.let { cb -> { cb(t) } },
                )
            }
        }

        SmartFastScroller(
            listState = listState,
            itemCount = tracks.size,
            headerItemCount = 1,
            labelForIndex = { idx ->
                val t = tracks[idx]
                FastScrollLabelFormatter.labelForTrack(
                    meta = SortableTrackMeta(
                        id = t.id,
                        title = t.title,
                        artist = t.artistDisplay,
                        album = t.album,
                        year = t.year,
                        durationMs = t.durationMs,
                        addedAt = t.scannedAt,
                        modifiedAt = t.lastModified,
                        trackNumber = t.trackNumber,
                    ),
                    field = sortConfig.field,
                    index = idx,
                    english = s.isEnglish,
                )
            },
        )
    }
}

@Composable
private fun ArtistsTab(artists: List<ArtistRow>, onOpen: (Long) -> Unit) {
    if (artists.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("No hay artistas.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val listState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            items(artists, key = { it.id }) { a ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 68.dp).clickable { onOpen(a.id) }
                        .padding(start = 16.dp, end = 24.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Person, null, tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(a.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val s = if (a.trackCount == 1) "1 canción" else "${a.trackCount} canciones"
                        Text(s, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        SmartFastScroller(
            listState = listState,
            itemCount = artists.size,
            headerItemCount = 0,
            labelForIndex = { idx -> FastScrollLabelFormatter.initialOf(artists[idx].name) },
        )
    }
}

@Composable
private fun AlbumsTab(albums: List<AlbumRow>, onOpen: (String, String?) -> Unit) {
    if (albums.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text("No hay álbumes.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val listState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            items(albums, key = { "${it.album}|${it.albumArtist}" }) { a ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable { onOpen(a.album, a.albumArtist) }
                        .padding(start = 16.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (a.artPath != null) Artwork(a.artPath, 52.dp)
                    else Icon(Icons.Filled.Album, null, modifier = Modifier.size(52.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(a.album, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val meta = listOfNotNull(
                            a.albumArtist,
                            a.year?.toString(),
                            if (a.trackCount == 1) "1 canción" else "${a.trackCount} canciones",
                        ).joinToString(" · ")
                        Text(meta, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        SmartFastScroller(
            listState = listState,
            itemCount = albums.size,
            headerItemCount = 0,
            labelForIndex = { idx -> FastScrollLabelFormatter.initialOf(albums[idx].album) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackListDetailScreen(
    title: String,
    subtitle: String?,
    tracks: List<TrackEntity>,
    vm: MainViewModel,
    onBack: () -> Unit,
    extraSubtitle: ((TrackEntity) -> String?)? = null,
    onOpenTrackClassify: ((Long) -> Unit)? = null,
    onRequestExclude: ((TrackEntity) -> Unit)? = null,
) {
    val playerState by vm.player.state.collectAsState()
    val currentId = playerState.queue.getOrNull(playerState.currentIndex)?.mediaId

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (subtitle != null) {
                            Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
            )
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            TracksTab(
                tracks = tracks,
                currentId = currentId,
                vm = vm,
                extraSubtitle = extraSubtitle,
                onOpenTrackClassify = onOpenTrackClassify,
                onRequestExclude = onRequestExclude,
            )
        }
    }
}
