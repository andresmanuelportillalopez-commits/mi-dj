package com.midj.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.midj.app.data.SourcedJson
import com.midj.app.data.TrackEntity
import com.midj.app.data.TrackWithClass
import com.midj.core.Taxonomy
import com.midj.core.classify.Countries
import com.midj.core.classify.Languages
import com.midj.core.classify.Mood
import com.midj.core.filter.ExclusionScope
import com.midj.core.filter.ExclusionType
import com.midj.core.filter.FacetItem

/**
 * Pantalla principal «Mi DJ» (Fases 5 y 6 — 100 % sin conexión):
 * Mapa conceptual de 3 niveles con filtros facetados en vivo, CERO chips muertos y claves
 * estables por ID en LazyRow para evitar parpadeos en pantalla AMOLED al tocar rápido.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DjScreen(
    vm: MainViewModel,
    onVoiceInput: () -> Unit,
    onOpenExclusions: () -> Unit,
    onOpenTrackClassify: (Long) -> Unit,
    onRequestExclude: (TrackEntity) -> Unit,
) {
    val query by vm.djQuery.collectAsState()
    val chips by vm.djChips.collectAsState()
    val effective by vm.djEffectiveFilter.collectAsState()
    val facets by vm.djFacets.collectAsState()
    val filtered by vm.djFilteredTracks.collectAsState()
    val exclusions by vm.exclusions.collectAsState()
    val savedLists by vm.savedLists.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val currentId = playerState.queue.getOrNull(playerState.currentIndex)?.mediaId

    var showLevel3 by rememberSaveable { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }

    val level3ActiveCount = chips.countries.size + chips.languages.size + chips.decades.size + chips.origins.size

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text("Mi DJ")
                    Text(
                        "${filtered.size} canciones exactas",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            },
            actions = {
                if (!effective.isEmpty) {
                    IconButton(onClick = { showSaveDialog = true }, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Filled.BookmarkAdd, "Guardar lista")
                    }
                    IconButton(onClick = vm::clearDjFilters, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Filled.Clear, "Limpiar filtros")
                    }
                }
                IconButton(onClick = onOpenExclusions, modifier = Modifier.size(52.dp)) {
                    BadgedBox(badge = {
                        if (exclusions.isNotEmpty()) Badge { Text("${exclusions.size}") }
                    }) {
                        Icon(Icons.Filled.Block, "Exclusiones")
                    }
                }
            },
        )

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
            // Barra de orden por texto y voz (100% sin conexión)
            item(key = "dj_query_bar") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { vm.djQuery.value = it },
                        placeholder = { Text("Ej.: rock triste, música romántica sin bachata") },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { vm.djQuery.value = "" }) {
                                    Icon(Icons.Filled.Close, "Borrar orden")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onVoiceInput, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Mic, "Orden por voz", tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(30.dp))
                    }
                }
            }

            // Listas guardadas (1 toque para aplicar)
            if (savedLists.isNotEmpty()) {
                item(key = "dj_saved_lists") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(
                            "Listas guardadas",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        LazyRow(
                            Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(savedLists, key = { it.id }) { saved ->
                                InputChip(
                                    selected = false,
                                    onClick = { vm.loadSavedList(saved) },
                                    label = { Text(saved.name) },
                                    trailingIcon = {
                                        Icon(
                                            Icons.Filled.Close, "Borrar lista",
                                            modifier = Modifier.size(18.dp).clickable { vm.deleteSavedList(saved.id) },
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // ---------- MAPA CONCEPTUAL DE 3 NIVELES (facetado, cero chips vacíos, sin parpadeo) ----------
            item(key = "dj_facets_panel") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // NIVEL 1a: Estado de ánimo (puerta de entrada)
                    if (facets.moods.isNotEmpty()) {
                        Text(
                            "Estado de ánimo",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        FacetChipRow(
                            items = facets.moods,
                            isSelected = { it in chips.moods },
                            onToggle = vm::toggleMoodChip,
                        )
                    }

                    // NIVEL 1b: Géneros principales (puerta de entrada)
                    if (facets.genres.isNotEmpty()) {
                        Text(
                            "Género",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        FacetChipRow(
                            items = facets.genres,
                            isSelected = { it in chips.genres },
                            onToggle = vm::toggleGenreChip,
                        )
                    }

                    // NIVEL 2: Subgéneros contextuales (solo visible si hay 1 o más géneros seleccionados)
                    if (facets.subgenres.isNotEmpty()) {
                        Text(
                            "Subgénero",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        FacetChipRow(
                            items = facets.subgenres,
                            isSelected = { it in chips.subgenres },
                            onToggle = vm::toggleSubgenreChip,
                        )
                    }

                    // NIVEL 3: Refinamiento fino plegable (País, Idioma, Década, Origen)
                    val hasAnyLevel3 = facets.countries.isNotEmpty() || facets.languages.isNotEmpty() ||
                        facets.decades.isNotEmpty() || facets.origins.isNotEmpty()
                    if (hasAnyLevel3) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { showLevel3 = !showLevel3 }
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val badgeSuffix = if (level3ActiveCount > 0) " · $level3ActiveCount activos" else ""
                            Text(
                                if (showLevel3) "Ocultar más filtros$badgeSuffix"
                                else "Más filtros (País, Idioma, Década, Origen)$badgeSuffix",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                if (showLevel3) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                null,
                                tint = MaterialTheme.colorScheme.secondary,
                            )
                        }

                        if (showLevel3) {
                            if (facets.countries.isNotEmpty()) {
                                Text(
                                    "País",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                FacetChipRow(
                                    items = facets.countries,
                                    isSelected = { it in chips.countries },
                                    onToggle = vm::toggleCountryChip,
                                )
                            }
                            if (facets.languages.isNotEmpty()) {
                                Text(
                                    "Idioma",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                FacetChipRow(
                                    items = facets.languages,
                                    isSelected = { it in chips.languages },
                                    onToggle = vm::toggleLanguageChip,
                                )
                            }
                            if (facets.decades.isNotEmpty()) {
                                Text(
                                    "Década",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                FacetChipRow(
                                    items = facets.decades,
                                    isSelected = { it in chips.decades },
                                    onToggle = vm::toggleDecadeChip,
                                )
                            }
                            if (facets.origins.isNotEmpty()) {
                                Text(
                                    "Origen",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp),
                                )
                                FacetChipRow(
                                    items = facets.origins,
                                    isSelected = { it in chips.origins },
                                    onToggle = vm::toggleOriginChip,
                                )
                            }
                        }
                    }
                }
            }

            // Resumen de cómo se interpretó la orden (si hay texto o exclusiones inline)
            if (query.isNotBlank() || effective.excludeArtists.isNotEmpty() || effective.excludeGenres.isNotEmpty()) {
                item {
                    val summaryParts = buildList {
                        effective.moods.forEach { add("Ánimo: ${Mood.fromId(it)?.label ?: it}") }
                        effective.genres.forEach { add("Género: ${Taxonomy.genre(it)?.name ?: it}") }
                        effective.subgenres.forEach { add("Subgénero: ${Taxonomy.subgenreName(it) ?: it}") }
                        effective.countries.forEach { add("País: ${Countries.name(it) ?: it}") }
                        effective.languages.forEach { add("Idioma: ${Languages.name(it) ?: it}") }
                        effective.decades.forEach { add("Década: ${it}s") }
                        effective.origins.forEach { add(it.label) }
                        effective.excludeArtists.forEach { add("Sin artista: $it") }
                        effective.excludeGenres.forEach { add("Sin género: ${Taxonomy.genre(it)?.name ?: it}") }
                        effective.excludeSubgenres.forEach { add("Sin subgénero: ${Taxonomy.subgenreName(it) ?: it}") }
                        effective.freeText?.let { add("Texto: «$it»") }
                    }
                    if (summaryParts.isNotEmpty()) {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            summaryParts.forEach { p ->
                                AssistChip(onClick = {}, label = { Text(p) })
                            }
                        }
                    }
                }
            }

            // Botones Reproducir / Aleatorio o aviso de 0 resultados (NUNCA rellena)
            if (filtered.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    ) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val label = query.trim().ifEmpty { "los filtros seleccionados" }
                            Text("No hay canciones para «$label»", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Mi DJ nunca rellena con canciones que no cumplen tus filtros exactos. Ajusta los chips, revisa tus exclusiones o clasifica más canciones.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                item {
                    val entities = remember(filtered) { filtered.map { it.track } }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BigButton("Reproducir (${entities.size})", Icons.Filled.PlayArrow,
                            onClick = { vm.player.play(entities, 0) }, modifier = Modifier.weight(1f))
                        BigButton("Aleatorio", Icons.Filled.Shuffle,
                            onClick = { vm.player.play(entities, 0, shuffle = true) },
                            modifier = Modifier.weight(0.8f), tonal = true)
                    }
                }

                itemsIndexed(filtered, key = { _, twc -> twc.track.id }) { idx, twc ->
                    val meta = remember(twc.genresJson, twc.subgenresJson, twc.moodsJson, twc.clsCountry, twc.clsDecade) {
                        val gs = SourcedJson.decode(twc.genresJson).map { Taxonomy.genre(it.value)?.name ?: it.value }
                        val ss = SourcedJson.decode(twc.subgenresJson).map { Taxonomy.subgenreName(it.value) ?: it.value }
                        val ms = SourcedJson.decode(twc.moodsJson).mapNotNull { Mood.fromId(it.value)?.label }
                        buildList {
                            if (ss.isNotEmpty()) add(ss.joinToString(", "))
                            else if (gs.isNotEmpty()) add(gs.joinToString(", "))
                            if (ms.isNotEmpty()) add(ms.first())
                            twc.clsCountry?.let { add(Countries.name(it) ?: it) }
                            twc.clsDecade?.let { add("${it}s") }
                        }.joinToString(" · ").ifEmpty { null }
                    }
                    TrackRow(
                        track = twc.track,
                        highlighted = currentId == twc.track.id.toString(),
                        extraSubtitle = meta,
                        onClick = { vm.player.play(filtered.map { it.track }, idx) },
                        onPlayNext = { vm.player.playNext(twc.track) },
                        onAddToQueue = { vm.player.addToQueue(twc.track) },
                        onEditClassification = { onOpenTrackClassify(twc.track.id) },
                        onClassifyNow = { vm.classifySingleTrack(twc.track.id) },
                        onExclude = { onRequestExclude(twc.track) },
                    )
                }
            }
        }
    }

    if (showSaveDialog) {
        var name by remember { mutableStateOf(query.trim().ifEmpty { "Mi lista" }) }
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Guardar lista dinámica") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Se guardan tus filtros (${filtered.size} canciones actuales) y se actualizarán automáticamente.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Nombre de la lista") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.saveCurrentDjList(name)
                        showSaveDialog = false
                    },
                    enabled = name.isNotBlank(),
                ) { Text("Guardar") }
            },
            dismissButton = { TextButton(onClick = { showSaveDialog = false }) { Text("Cancelar") } },
        )
    }
}

/** Diálogo para excluir canción, artista, álbum o género (por hoy o para siempre). */
@Composable
fun ExcludeTrackDialog(
    track: TrackEntity,
    trackWithClass: TrackWithClass?,
    onDismiss: () -> Unit,
    onExclude: (ExclusionType, String, String, ExclusionScope) -> Unit,
) {
    var scope by remember { mutableStateOf(ExclusionScope.TODAY) }
    val firstGenre = remember(trackWithClass?.genresJson) {
        SourcedJson.decode(trackWithClass?.genresJson).firstOrNull()?.value
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Excluir de las listas") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = scope == ExclusionScope.TODAY,
                        onClick = { scope = ExclusionScope.TODAY },
                        label = { Text("Por hoy") },
                    )
                    FilterChip(
                        selected = scope == ExclusionScope.FOREVER,
                        onClick = { scope = ExclusionScope.FOREVER },
                        label = { Text("Para siempre") },
                    )
                }
                Text(
                    if (scope == ExclusionScope.TODAY) "Se reactivará automáticamente mañana."
                    else "Permanecerá excluido hasta que lo quites en Exclusiones.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BigButton("Canción: ${track.title}", Icons.Filled.Block, onClick = {
                    onExclude(ExclusionType.TRACK, track.id.toString(), track.title, scope)
                    onDismiss()
                }, modifier = Modifier.fillMaxWidth(), tonal = true)

                BigButton("Artista: ${track.artistDisplay}", Icons.Filled.Block, onClick = {
                    onExclude(ExclusionType.ARTIST, track.artistDisplay, track.artistDisplay, scope)
                    onDismiss()
                }, modifier = Modifier.fillMaxWidth(), tonal = true)

                if (!track.album.isNullOrBlank()) {
                    BigButton("Álbum: ${track.album}", Icons.Filled.Block, onClick = {
                        onExclude(ExclusionType.ALBUM, track.album, track.album, scope)
                        onDismiss()
                    }, modifier = Modifier.fillMaxWidth(), tonal = true)
                }

                if (firstGenre != null) {
                    val gName = Taxonomy.genre(firstGenre)?.name ?: firstGenre
                    BigButton("Género: $gName", Icons.Filled.Block, onClick = {
                        onExclude(ExclusionType.GENRE, firstGenre, gName, scope)
                        onDismiss()
                    }, modifier = Modifier.fillMaxWidth(), tonal = true)
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Pantalla de gestión de exclusiones activas (por hoy y para siempre). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExclusionsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val list by vm.exclusions.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Exclusiones (${list.size})") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
                actions = {
                    if (list.isNotEmpty()) {
                        IconButton(onClick = vm::clearAllExclusions, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.DeleteSweep, "Quitar todas")
                        }
                    }
                },
            )
        },
    ) { pad ->
        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad).padding(24.dp), contentAlignment = Alignment.Center) {
                Text("No tienes exclusiones activas.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(list, key = { it.id }) { ex ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(ex.displayName, style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${ex.type.label} · ${ex.scope.label}" +
                                if (ex.scope == ExclusionScope.TODAY) " (caduca a medianoche)" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { vm.removeExclusion(ex.id) }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.Delete, "Quitar exclusión")
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            }
        }
    }
}

/** Visor de diagnóstico completo de la última corrida con botón «Copiar log». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunLogScreen(vm: MainViewModel, onBack: () -> Unit) {
    val lines by vm.runLogLines.collectAsState()
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Registro de la última corrida") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
                actions = {
                    if (lines.isNotEmpty()) {
                        IconButton(onClick = vm::clearRunLog, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.DeleteSweep, "Limpiar registro")
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(
                    if (copied) "Log copiado (${lines.size} líneas)" else "Copiar log (${lines.size} líneas)",
                    Icons.Filled.ContentCopy,
                    onClick = {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("Registro Mi DJ", vm.runLogFullText()))
                        copied = true
                    },
                    modifier = Modifier.weight(1f),
                )
            }
            if (lines.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Todavía no hay eventos registrados. Lanza una clasificación o clasifica una canción.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        lines.forEach { line ->
                            val isHeader = line.contains("===")
                            Text(
                                line,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                color = if (isHeader) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> FacetChipRow(
    items: List<FacetItem<T>>,
    isSelected: (T) -> Boolean,
    onToggle: (T) -> Unit,
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        labelColor = MaterialTheme.colorScheme.onSurface,
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.value.toString() }) { item ->
            val selected = isSelected(item.value)
            FilterChip(
                selected = selected,
                onClick = { onToggle(item.value) },
                colors = chipColors,
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selected,
                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                    selectedBorderColor = MaterialTheme.colorScheme.primary,
                ),
                label = { Text("${item.label} (${item.count})") },
            )
        }
    }
}

