package com.midj.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.midj.app.data.ArtistWithClassRow
import com.midj.app.data.SourcedJson
import com.midj.app.data.TrackWithClass
import com.midj.core.Taxonomy
import com.midj.core.classify.Countries
import com.midj.core.classify.DataSource
import com.midj.core.classify.Languages
import com.midj.core.classify.Mood

private fun sourceLabel(raw: String?): String =
    raw?.let { runCatching { DataSource.valueOf(it).label }.getOrNull() } ?: "Sin datos"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReviewScreen(
    vm: MainViewModel,
    onOpenTrack: (Long) -> Unit,
    onOpenRunLog: () -> Unit,
) {
    val reviewTracks by vm.reviewTracks.collectAsState()
    val reviewArtists by vm.reviewArtists.collectAsState()
    val classify by vm.classify.collectAsState()
    val ai by vm.aiSettings.collectAsState()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selectedTrackIds by remember { mutableStateOf(setOf<Long>()) }
    var selectedArtistIds by remember { mutableStateOf(setOf<Long>()) }
    var showBatchTrackDialog by remember { mutableStateOf(false) }
    var showBatchArtistDialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        val s = LocalAppStrings.current
        TopAppBar(
            title = {
                Column {
                    Text(s.reviewTitle)
                    Text(
                        if (s.isEnglish) "${reviewTracks.size} tracks · ${reviewArtists.size} artists"
                        else "${reviewTracks.size} canciones · ${reviewArtists.size} artistas",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            actions = {
                IconButton(onClick = onOpenRunLog, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.Description, "Registro de análisis")
                }
                if (tab == 0 && reviewTracks.isNotEmpty()) {
                    val allSelected = selectedTrackIds.size == reviewTracks.size
                    IconButton(
                        onClick = {
                            selectedTrackIds = if (allSelected) emptySet() else reviewTracks.map { it.track.id }.toSet()
                        },
                        modifier = Modifier.size(52.dp),
                    ) {
                        Icon(
                            if (allSelected) Icons.Filled.ClearAll else Icons.Filled.DoneAll,
                            if (allSelected) "Quitar selección" else "Seleccionar todo",
                        )
                    }
                } else if (tab == 1 && reviewArtists.isNotEmpty()) {
                    val allSelected = selectedArtistIds.size == reviewArtists.size
                    IconButton(
                        onClick = {
                            selectedArtistIds = if (allSelected) emptySet() else reviewArtists.map { it.id }.toSet()
                        },
                        modifier = Modifier.size(52.dp),
                    ) {
                        Icon(
                            if (allSelected) Icons.Filled.ClearAll else Icons.Filled.DoneAll,
                            if (allSelected) "Quitar selección" else "Seleccionar todo",
                        )
                    }
                }
            },
        )

        if (classify.running) {
            ClassifyProgressCard(classify, onCancel = vm::cancelClassification)
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val aiTag = if (ai.enabled && ai.hasApiKey) " + IA" else ""
                BigButton(
                    "Cascada gratis$aiTag",
                    Icons.Filled.AutoAwesome,
                    onClick = { vm.startClassification(useNetwork = true) },
                    modifier = Modifier.weight(1f),
                )
                BigButton(
                    "Solo reglas",
                    Icons.AutoMirrored.Filled.Rule,
                    onClick = { vm.startClassification(useNetwork = false) },
                    modifier = Modifier.weight(0.85f),
                    tonal = true,
                )
            }
            if (classify.message != null) {
                Text(
                    classify.message!!,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Canciones (${reviewTracks.size})") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Artistas (${reviewArtists.size})") })
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == 0) {
                if (reviewTracks.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "No hay canciones pendientes por revisar.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = if (selectedTrackIds.isNotEmpty()) 96.dp else 16.dp),
                    ) {
                        items(reviewTracks, key = { it.track.id }) { item ->
                            val checked = item.track.id in selectedTrackIds
                            ReviewTrackRow(
                                item = item,
                                checked = checked,
                                onToggle = {
                                    selectedTrackIds = if (checked) selectedTrackIds - item.track.id
                                    else selectedTrackIds + item.track.id
                                },
                                onOpen = { onOpenTrack(item.track.id) },
                                onPlay = { vm.player.play(listOf(item.track), 0) },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        }
                    }
                }
            } else {
                if (reviewArtists.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "No hay artistas pendientes por revisar.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = if (selectedArtistIds.isNotEmpty()) 96.dp else 16.dp),
                    ) {
                        items(reviewArtists, key = { it.id }) { artist ->
                            val checked = artist.id in selectedArtistIds
                            ReviewArtistRow(
                                artist = artist,
                                checked = checked,
                                onToggle = {
                                    selectedArtistIds = if (checked) selectedArtistIds - artist.id
                                    else selectedArtistIds + artist.id
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        }
                    }
                }
            }

            if (tab == 0 && selectedTrackIds.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    tonalElevation = 6.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BigButton(
                            "Clasificar (${selectedTrackIds.size})",
                            Icons.Filled.Edit,
                            onClick = { showBatchTrackDialog = true },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { selectedTrackIds = emptySet() }) { Text("Limpiar") }
                    }
                }
            }

            if (tab == 1 && selectedArtistIds.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    tonalElevation = 6.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BigButton(
                            "Asignar país (${selectedArtistIds.size})",
                            Icons.Filled.Public,
                            onClick = { showBatchArtistDialog = true },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { selectedArtistIds = emptySet() }) { Text("Limpiar") }
                    }
                }
            }
        }
    }

    if (showBatchTrackDialog) {
        BatchTrackEditDialog(
            count = selectedTrackIds.size,
            onDismiss = { showBatchTrackDialog = false },
            onApply = { genres, subs, lang, decade, country ->
                vm.applyBatchTrackCorrection(
                    trackIds = selectedTrackIds.toList(),
                    genres = genres,
                    subgenres = subs,
                    language = lang,
                    decade = decade,
                    artistCountry = country,
                )
                selectedTrackIds = emptySet()
                showBatchTrackDialog = false
            },
        )
    }

    if (showBatchArtistDialog) {
        BatchArtistCountryDialog(
            count = selectedArtistIds.size,
            onDismiss = { showBatchArtistDialog = false },
            onApply = { country ->
                vm.applyBatchArtistCountry(selectedArtistIds.toList(), country)
                selectedArtistIds = emptySet()
                showBatchArtistDialog = false
            },
        )
    }
}

@Composable
fun ClassifyProgressCard(classify: ClassifyUi, onCancel: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val label = if (classify.total > 0) "${classify.phase}: ${classify.done}/${classify.total}"
                else classify.phase.ifEmpty { "Clasificando…" }
                Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onCancel, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Stop, "Detener clasificación")
                }
            }
            if (classify.total > 0) {
                LinearProgressIndicator(
                    progress = { (classify.done.toFloat() / classify.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(8.dp),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(8.dp))
            }
        }
    }
}

@Composable
private fun ReviewTrackRow(
    item: TrackWithClass,
    checked: Boolean,
    onToggle: () -> Unit,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
) {
    val genres = remember(item.genresJson) { SourcedJson.decode(item.genresJson) }
    val subs = remember(item.subgenresJson) { SourcedJson.decode(item.subgenresJson) }
    val reasons = remember(item.reviewReasons, item.track.decadeReview) {
        val list = SourcedJson.decodeReasons(item.reviewReasons).map { it.label }
        if (list.isNotEmpty()) list else listOfNotNull(item.track.decadeReview ?: "Sin clasificar todavía")
    }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(onClick = onOpen)
            .padding(start = 6.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(item.track.artistDisplay, item.track.album).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            // Datos ya confirmados + origen
            val confirmedParts = buildList {
                if (genres.isNotEmpty()) {
                    add(genres.joinToString(", ") { "${Taxonomy.genre(it.value)?.name ?: it.value} (${it.source.label})" })
                }
                if (subs.isNotEmpty()) {
                    add(subs.joinToString(", ") { "${Taxonomy.subgenreName(it.value) ?: it.value} (${it.source.label})" })
                }
                if (item.clsCountry != null) {
                    add("${Countries.name(item.clsCountry)} (${sourceLabel(item.clsCountrySource)})")
                }
                if (item.clsDecade != null) {
                    add("${item.clsDecade}s (${sourceLabel(item.clsDecadeSource)})")
                }
            }
            if (confirmedParts.isNotEmpty()) {
                Text(
                    confirmedParts.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                reasons.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.tertiary,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onPlay, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Filled.PlayArrow, "Escuchar")
        }
    }
}

@Composable
private fun ReviewArtistRow(
    artist: ArtistWithClassRow,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).clickable(onClick = onToggle)
            .padding(start = 6.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Spacer(Modifier.width(4.dp))
        Column(Modifier.weight(1f)) {
            Text(artist.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val countryText = if (artist.country != null) {
                "País: ${Countries.name(artist.country)} (${sourceLabel(artist.countrySource)})"
            } else "Sin país confirmado"
            Text(
                "$countryText · ${artist.reviewCount}/${artist.trackCount} canciones por revisar",
                style = MaterialTheme.typography.bodyMedium,
                color = if (artist.country == null) MaterialTheme.colorScheme.tertiary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Pantalla individual de clasificación de una canción: muestra el origen de cada dato y permite editar. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TrackClassifyScreen(
    trackId: Long,
    vm: MainViewModel,
    onBack: () -> Unit,
) {
    val item by remember(trackId) { vm.observeTrackWithClass(trackId) }.collectAsState(null)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Clasificación y origen") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
            )
        },
    ) { pad ->
        val data = item
        if (data == null) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Text("Cargando…")
            }
            return@Scaffold
        }

        val currentGenres = remember(data.genresJson) { SourcedJson.decode(data.genresJson) }
        val currentSubs = remember(data.subgenresJson) { SourcedJson.decode(data.subgenresJson) }
        val currentMoods = remember(data.moodsJson) { SourcedJson.decode(data.moodsJson) }
        val (initialGenres, initialSubs) = remember(data.genresJson, data.subgenresJson) {
            Taxonomy.migrateLegacy(currentGenres.map { it.value }, currentSubs.map { it.value })
        }
        val reasons = remember(data.reviewReasons) { SourcedJson.decodeReasons(data.reviewReasons) }

        var selectedGenres by remember(data.track.id, data.genresJson) {
            mutableStateOf(initialGenres.toSet())
        }
        var selectedSubs by remember(data.track.id, data.subgenresJson) {
            mutableStateOf(initialSubs.toSet())
        }
        var selectedMoods by remember(data.track.id, data.moodsJson) {
            mutableStateOf(currentMoods.map { it.value }.toSet())
        }
        var selectedCountry by remember(data.track.id, data.clsCountry) {
            mutableStateOf(data.clsCountry)
        }
        var selectedLang by remember(data.track.id, data.clsLanguage) {
            mutableStateOf(data.clsLanguage)
        }
        var selectedDecade by remember(data.track.id, data.clsDecade) {
            mutableStateOf(data.clsDecade)
        }
        var propagateToArtist by remember(data.track.id) { mutableStateOf(false) }

        val mainArtistId = data.mainArtistId
        var mainArtistName by remember(mainArtistId) { mutableStateOf(data.track.artistDisplay) }
        androidx.compose.runtime.LaunchedEffect(mainArtistId) {
            if (mainArtistId != null) {
                val n = vm.artistName(mainArtistId)
                if (n.isNotBlank()) mainArtistName = n
            }
        }
        val artistTrackCount by remember(mainArtistId) {
            if (mainArtistId != null) vm.observeMainArtistTrackCount(mainArtistId)
            else kotlinx.coroutines.flow.flowOf(1)
        }.collectAsState(1)

        val hasManual = currentGenres.any { it.source == DataSource.MANUAL } ||
            currentSubs.any { it.source == DataSource.MANUAL } ||
            currentMoods.any { it.source == DataSource.MANUAL } ||
            data.clsLanguageSource == DataSource.MANUAL.name ||
            data.clsDecadeSource == DataSource.MANUAL.name

        val classifyingId by vm.singleClassifyingTrackId.collectAsState()
        val isAnalyzing = classifyingId == data.track.id
        var logExpanded by rememberSaveable(data.track.id) { mutableStateOf(false) }
        val context = LocalContext.current

        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Encabezado de canción + etiquetas crudas
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(data.track.title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        listOfNotNull(data.track.artistDisplay, data.track.album).joinToString(" · "),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val rawGenres = data.track.tagGenres.split('\u001F').filter { it.isNotBlank() }.joinToString(", ")
                    Text(
                        "Etiquetas del archivo — GENRE: ${rawGenres.ifEmpty { "—" }} · DATE: ${data.track.date ?: "—"} · ISRC: ${data.track.isrc ?: "—"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (reasons.isNotEmpty()) {
                        Text(
                            "Por revisar: ${reasons.joinToString(" · ") { it.label }}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }

            // Clasificar únicamente esta canción
            if (isAnalyzing) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                        Text("Analizando (MusicBrainz → Deezer → iTunes → Wikidata)…",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                }
            } else {
                BigButton(
                    "Clasificar esta canción",
                    Icons.Filled.AutoAwesome,
                    onClick = { vm.classifySingleTrack(data.track.id) },
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
            }

            // Sección plegable «Último análisis» con botón rápido para copiar
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().clickable { logExpanded = !logExpanded }
                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Último análisis", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (!data.analysisLog.isNullOrBlank()) {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm.setPrimaryClip(ClipData.newPlainText("Análisis Pulsar", data.analysisLog))
                                },
                                modifier = Modifier.size(44.dp),
                            ) {
                                Icon(Icons.Filled.ContentCopy, "Copiar análisis")
                            }
                        }
                        IconButton(onClick = { logExpanded = !logExpanded }, modifier = Modifier.size(44.dp)) {
                            Icon(
                                if (logExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                if (logExpanded) "Ocultar análisis" else "Ver análisis",
                            )
                        }
                    }
                    if (logExpanded) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                        val logBody = data.analysisLog?.takeIf { it.isNotBlank() }
                            ?: "Sin análisis registrado todavía. Pulsa «Clasificar esta canción» para ver el detalle."
                        Text(
                            logBody,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            }

            // Origen de cada dato actual (incluyendo Estado de ánimo)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Origen de los datos actuales", style = MaterialTheme.typography.titleMedium)
                    OriginLine(
                        "Estado de ánimo",
                        if (currentMoods.isEmpty()) "Sin asignar"
                        else currentMoods.joinToString(", ") { "${Mood.fromId(it.value)?.label ?: it.value} [${it.source.label}]" },
                    )
                    OriginLine(
                        "Géneros",
                        if (currentGenres.isEmpty()) "Sin confirmar"
                        else currentGenres.joinToString(", ") { "${Taxonomy.genre(it.value)?.name ?: it.value} [${it.source.label}]" },
                    )
                    OriginLine(
                        "Subgéneros",
                        if (currentSubs.isEmpty()) "—"
                        else currentSubs.joinToString(", ") { "${Taxonomy.subgenreName(it.value) ?: it.value} [${it.source.label}]" },
                    )
                    OriginLine(
                        "País (artista)",
                        if (data.clsCountry == null) "Sin confirmar"
                        else "${Countries.name(data.clsCountry)} [${sourceLabel(data.clsCountrySource)}]",
                    )
                    OriginLine(
                        "Idioma",
                        if (data.clsLanguage == null) "Sin confirmar"
                        else "${Languages.name(data.clsLanguage)} [${sourceLabel(data.clsLanguageSource)}]",
                    )
                    OriginLine(
                        "Década",
                        if (data.clsDecade == null) "Sin confirmar"
                        else "${data.clsDecade}s [${sourceLabel(data.clsDecadeSource)}]",
                    )
                }
            }

            // Editor manual (siempre gana)
            Text("Corrección manual (tu corrección siempre manda)", style = MaterialTheme.typography.titleMedium)

            Text("Estado de ánimo / Ambiente", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Mood.entries.forEach { m ->
                    val on = m.id in selectedMoods
                    FilterChip(
                        selected = on,
                        onClick = { selectedMoods = if (on) selectedMoods - m.id else selectedMoods + m.id },
                        label = { Text(m.label) },
                    )
                }
            }

            Text("Géneros (puedes marcar varios para fusiones)", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Taxonomy.genres.forEach { g ->
                    val on = g.id in selectedGenres
                    FilterChip(
                        selected = on,
                        onClick = { selectedGenres = if (on) selectedGenres - g.id else selectedGenres + g.id },
                        label = { Text(g.name) },
                    )
                }
            }

            val subOptions = Taxonomy.genres
                .filter { selectedGenres.isEmpty() || it.id in selectedGenres }
                .flatMap { it.subgenres }
            if (subOptions.isNotEmpty()) {
                Text("Subgéneros", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    subOptions.forEach { s ->
                        val on = s.id in selectedSubs
                        FilterChip(
                            selected = on,
                            onClick = {
                                selectedSubs = if (on) selectedSubs - s.id else selectedSubs + s.id
                                if (!on) Taxonomy.parentOf(s.id)?.let { selectedGenres = selectedGenres + it }
                            },
                            label = { Text(s.name) },
                        )
                    }
                }
            }

            Text("País del artista principal", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Countries.all.forEach { c ->
                    FilterChip(
                        selected = selectedCountry == c.code,
                        onClick = { selectedCountry = if (selectedCountry == c.code) null else c.code },
                        label = { Text("${c.name} (${c.code})") },
                    )
                }
            }

            Text("Idioma", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Languages.all.forEach { l ->
                    FilterChip(
                        selected = selectedLang == l.code,
                        onClick = { selectedLang = if (selectedLang == l.code) null else l.code },
                        label = { Text(l.name) },
                    )
                }
            }

            Text("Década", style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1950, 1960, 1970, 1980, 1990, 2000, 2010, 2020).forEach { dec ->
                    FilterChip(
                        selected = selectedDecade == dec,
                        onClick = { selectedDecade = if (selectedDecade == dec) null else dec },
                        label = { Text("${dec}s") },
                    )
                }
            }

            // Propagación manual por artista (incluye país, género base y estado de ánimo)
            if (mainArtistId != null && artistTrackCount > 1) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.fillMaxWidth().clickable { propagateToArtist = !propagateToArtist },
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Checkbox(checked = propagateToArtist, onCheckedChange = { propagateToArtist = it })
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Aplicar país, género base y estado de ánimo a todas las canciones de $mainArtistName ($artistTrackCount canciones)",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                "Respeta la década y el subgénero individual que ya tenga cada canción.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            BigButton(
                if (propagateToArtist && artistTrackCount > 1) "Guardar y aplicar a $artistTrackCount canciones"
                else "Guardar corrección manual",
                Icons.Filled.Check,
                onClick = {
                    val gArg = selectedGenres.toList().takeIf { it.isNotEmpty() }
                    val sArg = selectedSubs.toList().takeIf { it.isNotEmpty() || selectedGenres.isNotEmpty() }
                    val mArg = selectedMoods.toList().takeIf { it.isNotEmpty() }
                    if (propagateToArtist && mainArtistId != null && artistTrackCount > 1) {
                        vm.applyTrackManualWithArtistPropagation(
                            trackId = data.track.id,
                            artistId = mainArtistId,
                            artistName = mainArtistName,
                            genres = gArg,
                            subgenres = sArg,
                            language = selectedLang,
                            decade = selectedDecade,
                            artistCountry = selectedCountry,
                            moods = mArg,
                        )
                    } else {
                        vm.applyBatchTrackCorrection(
                            trackIds = listOf(data.track.id),
                            genres = gArg,
                            subgenres = sArg,
                            language = selectedLang,
                            decade = selectedDecade,
                            artistCountry = selectedCountry,
                            moods = mArg,
                        )
                    }
                    onBack()
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (hasManual) {
                BigButton(
                    "Quitar corrección manual de esta canción",
                    Icons.Filled.Delete,
                    onClick = {
                        vm.clearTrackManual(data.track.id)
                        onBack()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun OriginLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchTrackEditDialog(
    count: Int,
    onDismiss: () -> Unit,
    onApply: (genres: List<String>?, subs: List<String>?, lang: String?, decade: Int?, country: String?) -> Unit,
) {
    var genres by remember { mutableStateOf(setOf<String>()) }
    var subs by remember { mutableStateOf(setOf<String>()) }
    var country by remember { mutableStateOf<String?>(null) }
    var lang by remember { mutableStateOf<String?>(null) }
    var decade by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clasificar $count canciones") },
        text = {
            Column(
                Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Solo se aplicarán los campos que marques. Lo que dejes vacío no cambia.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("Género(s)", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Taxonomy.genres.forEach { g ->
                        val on = g.id in genres
                        FilterChip(
                            selected = on,
                            onClick = { genres = if (on) genres - g.id else genres + g.id },
                            label = { Text(g.name) },
                        )
                    }
                }
                val subOptions = Taxonomy.genres.filter { it.id in genres }.flatMap { it.subgenres }
                if (subOptions.isNotEmpty()) {
                    Text("Subgénero(s)", style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        subOptions.forEach { s ->
                            val on = s.id in subs
                            FilterChip(
                                selected = on,
                                onClick = { subs = if (on) subs - s.id else subs + s.id },
                                label = { Text(s.name) },
                            )
                        }
                    }
                }
                Text("País del artista", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Countries.all.forEach { c ->
                        FilterChip(
                            selected = country == c.code,
                            onClick = { country = if (country == c.code) null else c.code },
                            label = { Text("${c.name} (${c.code})") },
                        )
                    }
                }
                Text("Idioma", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Languages.all.forEach { l ->
                        FilterChip(
                            selected = lang == l.code,
                            onClick = { lang = if (lang == l.code) null else l.code },
                            label = { Text(l.name) },
                        )
                    }
                }
                Text("Década", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1950, 1960, 1970, 1980, 1990, 2000, 2010, 2020).forEach { dec ->
                        FilterChip(
                            selected = decade == dec,
                            onClick = { decade = if (decade == dec) null else dec },
                            label = { Text("${dec}s") },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onApply(
                        genres.toList().takeIf { it.isNotEmpty() },
                        subs.toList().takeIf { it.isNotEmpty() },
                        lang,
                        decade,
                        country,
                    )
                },
                enabled = genres.isNotEmpty() || subs.isNotEmpty() || country != null || lang != null || decade != null,
            ) { Text("Aplicar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchArtistCountryDialog(
    count: Int,
    onDismiss: () -> Unit,
    onApply: (country: String) -> Unit,
) {
    var country by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("País para $count artistas") },
        text = {
            Column(
                Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Countries.all.forEach { c ->
                        FilterChip(
                            selected = country == c.code,
                            onClick = { country = c.code },
                            label = { Text("${c.name} (${c.code})") },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { country?.let(onApply) }, enabled = country != null) { Text("Aplicar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
