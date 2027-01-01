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
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import com.midj.core.TextNorm
import com.midj.core.classify.Countries
import com.midj.core.classify.Languages
import com.midj.core.classify.Mood
import com.midj.core.filter.ExclusionScope
import com.midj.core.filter.ExclusionType
import com.midj.core.filter.FacetItem

/**
 * Pantalla principal «Mi DJ» (v1.1 — 100 % sin conexión):
 *  - Modo inteligente limpio (por defecto) o Modo avanzado (todas las filas abiertas desde el inicio).
 *  - Fila dinámica de «Artistas» (top 20 chips + «+ Ver todos (N)» con ModalBottomSheet buscable).
 *  - Cero chips vacíos, lógica OR dentro de cada fila / AND entre filas y LazyRow sin parpadeo.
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
    val s = LocalAppStrings.current
    val query by vm.djQuery.collectAsState()
    val chips by vm.djChips.collectAsState()
    val effective by vm.djEffectiveFilter.collectAsState()
    val facets by vm.djFacets.collectAsState()
    val filtered by vm.djFilteredTracks.collectAsState()
    val exclusions by vm.exclusions.collectAsState()
    val savedLists by vm.savedLists.collectAsState()
    val appearance by vm.appearance.collectAsState()
    val sortConfig by vm.sortConfig.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val currentId = playerState.queue.getOrNull(playerState.currentIndex)?.mediaId

    var manualExpandLevel3 by rememberSaveable { mutableStateOf(false) }
    val showLevel3 = appearance.advancedFiltersDefault || manualExpandLevel3
    var showSaveDialog by remember { mutableStateOf(false) }
    var showArtistsSheet by remember { mutableStateOf(false) }
    var showRadialWheel by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }

    val level3ActiveCount = chips.countries.size + chips.languages.size + chips.decades.size +
        (if (chips.yearExpression.isNotBlank()) 1 else 0) + chips.origins.size

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(s.navDj)
                    Text(
                        "${filtered.size} ${s.exactTracksSuffix}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            },
            actions = {
                if (!effective.isEmpty) {
                    IconButton(onClick = { showSaveDialog = true }, modifier = Modifier.size(48.dp)) {
                        Icon(MiDjIcons.SavePlaylist, "Guardar lista", tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = vm::clearDjFilters, modifier = Modifier.size(48.dp)) {
                        Icon(MiDjIcons.ClearFilters, s.clear, tint = MaterialTheme.colorScheme.onSurface)
                    }
                }
                IconButton(onClick = onOpenExclusions, modifier = Modifier.size(48.dp)) {
                    BadgedBox(badge = {
                        if (exclusions.isNotEmpty()) Badge { Text("${exclusions.size}") }
                    }) {
                        Icon(Icons.Filled.Block, "Exclusiones")
                    }
                }
            },
        )

        val listState = rememberLazyListState()
        val hasQuerySummary = query.isNotBlank() || effective.yearExpression.isNotBlank() ||
            effective.excludeArtists.isNotEmpty() || effective.excludeGenres.isNotEmpty()
        val djHeaderCount = 2 + (if (savedLists.isNotEmpty()) 1 else 0) +
            (if (hasQuerySummary) 1 else 0) + (if (filtered.isNotEmpty()) 1 else 0)

        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
            // Barra de orden por texto, voz y botón destacado «Rueda DJ» (100% sin conexión)
            item(key = "dj_query_bar") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { vm.djQuery.value = it },
                            placeholder = { Text(s.queryPlaceholder) },
                            trailingIcon = {
                                if (query.isNotEmpty()) {
                                    IconButton(onClick = { vm.djQuery.value = "" }) {
                                        Icon(Icons.Filled.Close, s.clear)
                                    }
                                }
                            },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onVoiceInput, modifier = Modifier.size(50.dp)) {
                            Icon(Icons.Filled.Mic, "Orden por voz", tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp))
                        }
                    }

                    // Botón destacado «Rueda DJ» (tocar o mantener presionado abre la rueda radial en cascada)
                    ActionPillButton(
                        text = s.radialWheelBtn,
                        icon = MiDjIcons.RadialWheel,
                        active = showRadialWheel,
                        onClick = { showRadialWheel = true },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Listas guardadas (1 toque para aplicar)
            if (savedLists.isNotEmpty()) {
                item(key = "dj_saved_lists") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text(
                            s.savedLists,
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

            // ---------- MAPA DE FILTROS FACETADOS (Modo inteligente / Modo avanzado + Artistas) ----------
            item(key = "dj_facets_panel") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // NIVEL 1a: Estado de ánimo
                    if (facets.moods.isNotEmpty()) {
                        Text(
                            s.moodLabel,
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

                    // NIVEL 1b: Géneros principales
                    if (facets.genres.isNotEmpty()) {
                        Text(
                            s.genreLabel,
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

                    // NIVEL 2: Subgéneros contextuales (si hay 1+ géneros marcados O Modo avanzado)
                    if (facets.subgenres.isNotEmpty()) {
                        Text(
                            s.subgenreLabel,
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

                    // FILA DINÁMICA DE ARTISTAS (top 20 + «+ Ver todos (N)» → ModalBottomSheet)
                    if (facets.artists.isNotEmpty()) {
                        val selectedCount = chips.artists.size
                        val artistHeader = if (selectedCount > 0) "${s.artistsLabel}${s.activeSuffix(selectedCount)}"
                        else s.artistsLabel
                        Text(
                            artistHeader,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selectedCount > 0) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                        // Prioriza artistas ya seleccionados al frente, seguido de los top 20 por cantidad de canciones
                        val topArtists = remember(facets.artists, chips.artists) {
                            val selectedFirst = facets.artists.filter { it.value in chips.artists }
                            val remaining = facets.artists.filter { it.value !in chips.artists }
                            (selectedFirst + remaining).take(20)
                        }
                        ArtistFacetChipRow(
                            visibleItems = topArtists,
                            totalCount = facets.artists.size,
                            isSelected = { it in chips.artists },
                            onToggle = vm::toggleArtistChip,
                            seeAllLabel = s.seeAllArtists(facets.artists.size),
                            onSeeAll = { showArtistsSheet = true },
                        )
                    }

                    // NIVEL 3: País, Idioma, Década, Origen (desplegado automáticamente en Modo avanzado)
                    val hasAnyLevel3 = facets.countries.isNotEmpty() || facets.languages.isNotEmpty() ||
                        facets.decades.isNotEmpty() || facets.origins.isNotEmpty()
                    if (hasAnyLevel3) {
                        if (!appearance.advancedFiltersDefault) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { manualExpandLevel3 = !manualExpandLevel3 }
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val badgeSuffix = if (level3ActiveCount > 0) s.activeSuffix(level3ActiveCount) else ""
                                Text(
                                    if (showLevel3) "${s.hideMoreFilters}$badgeSuffix"
                                    else "${s.moreFilters}$badgeSuffix",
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
                        }

                        if (showLevel3) {
                            if (facets.countries.isNotEmpty()) {
                                Text(
                                    s.countryLabel,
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
                                    s.languageLabel,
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
                            if (facets.decades.isNotEmpty() || facets.minYear != null) {
                                EraYearControlCard(
                                    yearExpression = chips.yearExpression,
                                    onYearExpressionChange = vm::setYearExpression,
                                    minYear = facets.minYear,
                                    maxYear = facets.maxYear,
                                    decades = facets.decades,
                                    selectedDecades = chips.decades,
                                    onToggleDecade = vm::toggleDecadeChip,
                                    matchedTrackCount = filtered.size,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            }
                            if (facets.origins.isNotEmpty()) {
                                Text(
                                    s.originLabel,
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

            // Resumen de cómo se interpretó la orden (si hay texto, años o exclusiones inline)
            if (query.isNotBlank() || effective.yearExpression.isNotBlank() ||
                effective.excludeArtists.isNotEmpty() || effective.excludeGenres.isNotEmpty()
            ) {
                item(key = "dj_query_summary") {
                    val artistLabelByNorm = remember(facets.artists) {
                        facets.artists.associate { it.value to it.label }
                    }
                    val summaryParts = buildList {
                        effective.moods.forEach { add("${s.moodLabel}: ${Mood.fromId(it)?.label ?: it}") }
                        effective.genres.forEach { add("${s.genreLabel}: ${Taxonomy.genre(it)?.name ?: it}") }
                        effective.subgenres.forEach { add("${s.subgenreLabel}: ${Taxonomy.subgenreName(it) ?: it}") }
                        effective.artists.forEach { add("${s.artistsLabel}: ${artistLabelByNorm[it] ?: it}") }
                        effective.countries.forEach { add("${s.countryLabel}: ${Countries.name(it) ?: it}") }
                        effective.languages.forEach { add("${s.languageLabel}: ${Languages.name(it) ?: it}") }
                        effective.decades.forEach { add("${s.decadeLabel}: ${it}s") }
                        if (effective.yearExpression.isNotBlank()) {
                            add("${s.eraYearLabel}: ${effective.yearExpression}")
                        }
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

            // Botones Reproducir / Aleatorio + Botón independiente «Ordenar / Agrupar»
            if (filtered.isEmpty()) {
                item(key = "dj_empty_card") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    ) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            val label = query.trim().ifEmpty {
                                if (s.isEnglish) "selected filters" else "los filtros seleccionados"
                            }
                            Text(s.noMatchesTitle(label), style = MaterialTheme.typography.titleMedium)
                            Text(
                                s.noMatchesBody,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                item(key = "dj_play_actions") {
                    val entities = remember(filtered) { filtered.map { it.track } }
                    val sortFieldLabel = if (s.isEnglish) sortConfig.field.labelEn else sortConfig.field.labelEs
                    val dirArrow = if (sortConfig.field == com.midj.core.filter.TrackSortField.SHUFFLE) ""
                    else if (sortConfig.direction == com.midj.core.filter.SortDirection.ASC) " ↑" else " ↓"

                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            BigButton(
                                s.playCount(entities.size),
                                MiDjIcons.PlayMinimal,
                                onClick = { vm.player.play(entities, 0) },
                                modifier = Modifier.weight(1.1f),
                            )
                            BigButton(
                                s.shuffle,
                                Icons.Filled.Shuffle,
                                onClick = { vm.player.play(entities, 0, shuffle = true) },
                                modifier = Modifier.weight(0.85f),
                                tonal = true,
                            )
                        }
                        // Encabezado de resultados + botón independiente de Ordenar y Agrupar
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "${entities.size} ${s.exactTracksSuffix}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            ActionPillButton(
                                text = "${s.sortGroupBtn} · $sortFieldLabel$dirArrow",
                                icon = MiDjIcons.SortGroup,
                                active = sortConfig.field != com.midj.core.filter.TrackSortField.TITLE ||
                                    sortConfig.direction != com.midj.core.filter.SortDirection.ASC,
                                onClick = { showSortSheet = true },
                            )
                        }
                    }
                }

                val showArtistDividers = sortConfig.field == com.midj.core.filter.TrackSortField.ARTIST &&
                    sortConfig.showArtistHeaders
                itemsIndexed(filtered, key = { _, twc -> twc.track.id }) { idx, twc ->
                    if (showArtistDividers) {
                        val currNorm = TextNorm.normalize(twc.track.artistDisplay)
                        val prevNorm = filtered.getOrNull(idx - 1)?.let { TextNorm.normalize(it.track.artistDisplay) }
                        if (currNorm != prevNorm) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    twc.track.artistDisplay,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }

                    val meta = remember(twc.genresJson, twc.subgenresJson, twc.moodsJson, twc.clsCountry, twc.clsDecade, twc.track.year) {
                        val gs = SourcedJson.decode(twc.genresJson).map { Taxonomy.genre(it.value)?.name ?: it.value }
                        val ss = SourcedJson.decode(twc.subgenresJson).map { Taxonomy.subgenreName(it.value) ?: it.value }
                        val ms = SourcedJson.decode(twc.moodsJson).mapNotNull { Mood.fromId(it.value)?.label }
                        buildList {
                            if (ss.isNotEmpty()) add(ss.joinToString(", "))
                            else if (gs.isNotEmpty()) add(gs.joinToString(", "))
                            if (ms.isNotEmpty()) add(ms.first())
                            twc.clsCountry?.let { add(Countries.name(it) ?: it) }
                            val yr = twc.track.year?.toString() ?: twc.clsDecade?.let { "${it}s" }
                            if (yr != null) add(yr)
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
        SmartFastScroller(
            listState = listState,
            itemCount = filtered.size,
            headerItemCount = djHeaderCount,
            labelForIndex = { idx ->
                val twc = filtered[idx]
                com.midj.core.filter.FastScrollLabelFormatter.labelForTrack(
                    meta = com.midj.core.filter.SortableTrackMeta(
                        id = twc.track.id,
                        title = twc.track.title,
                        artist = twc.track.artistDisplay,
                        album = twc.track.album,
                        year = twc.track.year ?: twc.clsDecade,
                        durationMs = twc.track.durationMs,
                        addedAt = twc.track.scannedAt,
                        modifiedAt = twc.track.lastModified,
                        trackNumber = twc.track.trackNumber,
                    ),
                    field = sortConfig.field,
                    index = idx,
                    english = s.isEnglish,
                )
            },
        )
        }
    }

    if (showRadialWheel) {
        RadialFilterOverlay(
            chips = chips,
            facets = facets,
            filteredCount = filtered.size,
            onToggleMood = vm::toggleMoodChip,
            onToggleGenre = vm::toggleGenreChip,
            onToggleCountry = vm::toggleCountryChip,
            onToggleLanguage = vm::toggleLanguageChip,
            onToggleDecade = vm::toggleDecadeChip,
            onYearExpressionChange = vm::setYearExpression,
            onClearAll = vm::clearDjFilters,
            onPlayNow = {
                val entities = filtered.map { it.track }
                if (entities.isNotEmpty()) vm.player.play(entities, 0)
                showRadialWheel = false
            },
            onDismiss = { showRadialWheel = false },
        )
    }

    if (showSortSheet) {
        SortGroupBottomSheet(
            config = sortConfig,
            onSelectField = vm::setSortField,
            onToggleDirection = vm::toggleSortDirection,
            onSetShowArtistHeaders = vm::setShowArtistHeaders,
            onReshuffle = vm::reshuffleSortOrder,
            onDismiss = { showSortSheet = false },
        )
    }

    if (showArtistsSheet) {
        ArtistsPickerBottomSheet(
            artists = facets.artists,
            selected = chips.artists,
            onToggle = vm::toggleArtistChip,
            onClearAll = { vm.setSelectedArtists(emptySet()) },
            onDismiss = { showArtistsSheet = false },
        )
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
                        cm.setPrimaryClip(ClipData.newPlainText("Registro Pulsar", vm.runLogFullText()))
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

@Composable
private fun ArtistFacetChipRow(
    visibleItems: List<FacetItem<String>>,
    totalCount: Int,
    isSelected: (String) -> Boolean,
    onToggle: (String) -> Unit,
    seeAllLabel: String,
    onSeeAll: () -> Unit,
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
        items(visibleItems, key = { "art_${it.value}" }) { item ->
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
        if (totalCount > visibleItems.size) {
            item(key = "art_see_all") {
                AssistChip(
                    onClick = onSeeAll,
                    label = { Text(seeAllLabel) },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistsPickerBottomSheet(
    artists: List<FacetItem<String>>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    var search by remember { mutableStateOf("") }
    val filteredArtists = remember(artists, search) {
        val normQ = TextNorm.normalize(search)
        if (normQ.isEmpty()) artists
        else artists.filter {
            TextNorm.normalize(it.label).contains(normQ) || it.value.contains(normQ)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${s.artistsLabel} (${artists.size})",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (selected.isNotEmpty()) {
                        Text(
                            s.selectedCount(selected.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (selected.isNotEmpty()) {
                        TextButton(onClick = onClearAll) { Text(s.clear) }
                    }
                    TextButton(onClick = onDismiss) { Text(s.apply) }
                }
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(s.searchArtistHint) },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Filled.Close, s.clear)
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            LazyColumn(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
            ) {
                items(filteredArtists, key = { it.value }) { item ->
                    val checked = item.value in selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(item.value) }
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = { onToggle(item.value) })
                        Spacer(Modifier.width(8.dp))
                        Text(
                            item.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (checked) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "(${item.count})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
}


