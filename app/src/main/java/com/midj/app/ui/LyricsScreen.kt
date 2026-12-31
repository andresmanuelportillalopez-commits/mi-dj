package com.midj.app.ui

import android.content.ClipboardManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.midj.app.lyrics.LyricsResolution
import com.midj.app.ui.theme.Accent
import com.midj.app.ui.theme.AccentCyan
import com.midj.core.lyrics.LrcLine
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LyricsCandidate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pantalla nativa de Letras en tiempo real (Karaoke) — AMOLED oscuro, cero WebView y cero claves API:
 *  - Carga bajo demanda: Caché local Room -> archivo `.lrc` hermano -> LRCLIB `/api/get` -> `/api/search` -> Pegar/Editar.
 *  - Sincronización en vivo con auto-scroll suave centrado y salto (seek) al tocar cualquier verso.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
) {
    val player = vm.player
    val playerState by player.state.collectAsState()
    val ui by vm.lyricsUi.collectAsState()
    val context = LocalContext.current

    val currentMediaId = playerState.queue.getOrNull(playerState.currentIndex)?.mediaId
    val currentTrackId = currentMediaId?.toLongOrNull() ?: -1L

    // Cargar letra SOLO bajo demanda cuando esta pantalla está abierta o cambia la canción activa
    LaunchedEffect(currentTrackId) {
        if (currentTrackId > 0L) {
            vm.loadLyricsForTrack(currentTrackId)
        }
    }

    // Posición en alta frecuencia (120 ms) para sincronización Karaoke fluida
    var positionMs by remember { mutableLongStateOf(player.positionMs) }
    var draggingSeek by remember { mutableStateOf(false) }
    LaunchedEffect(playerState.isPlaying, playerState.currentIndex) {
        while (true) {
            if (!draggingSeek) positionMs = player.positionMs
            delay(if (playerState.isPlaying) 120L else 400L)
        }
    }

    // Color llamativo de acento (extraído de la carátula con contraste garantizado sobre negro AMOLED, o esmeralda)
    var accentColor by remember { mutableStateOf(Accent) }
    LaunchedEffect(playerState.artworkUri) {
        val artUri = playerState.artworkUri
        accentColor = if (artUri != null) {
            extractAmbientColor(context, artUri)?.let { ensureReadableOnAmoled(it) } ?: Accent
        } else {
            Accent
        }
    }

    var showManualEditor by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Resplandor ambiental discreto arriba
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = 0.22f),
                        accentColor.copy(alpha = 0.06f),
                        Color.Transparent,
                    ),
                    center = Offset(size.width / 2f, size.height * 0.14f),
                    radius = size.width * 0.9f,
                )
            )
        }

        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
                title = {
                    Column {
                        Text(
                            playerState.title.ifEmpty { "Letras" },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (playerState.artist.isNotEmpty()) {
                            Text(
                                playerState.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    if (currentTrackId > 0L) {
                        IconButton(onClick = vm::openLyricsSearchPicker, modifier = Modifier.size(46.dp)) {
                            Icon(Icons.Filled.Search, "Buscar versiones en LRCLIB")
                        }
                        IconButton(onClick = { showManualEditor = true }, modifier = Modifier.size(46.dp)) {
                            Icon(Icons.Filled.Edit, "Pegar o editar letra")
                        }
                    }
                },
            )

            // Cuerpo principal
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    currentTrackId <= 0L -> {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            Text(
                                "Reproduce una canción para ver su letra.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    ui.loading -> {
                        Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            CircularProgressIndicator(color = accentColor)
                            Spacer(Modifier.height(16.dp))
                            Text(
                                "Buscando letra…",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Revisando caché local, .lrc y LRCLIB",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ui.showSearchPicker -> {
                        CandidatePickerView(
                            initialQuery = ui.cleanedQuery,
                            candidates = ui.searchCandidates,
                            busy = ui.searchBusy,
                            error = ui.searchError,
                            canCancelToLyrics = ui.resolution is LyricsResolution.Ready,
                            onSearch = { q -> vm.searchLyricsAlternatives(currentTrackId, q) },
                            onPick = { cand -> vm.pickLyricsCandidate(currentTrackId, cand) },
                            onOpenManualEditor = { showManualEditor = true },
                            onCancel = vm::closeLyricsSearchPicker,
                        )
                    }
                    ui.resolution is LyricsResolution.Ready -> {
                        val ready = ui.resolution as LyricsResolution.Ready
                        val parsed = ready.parsed
                        when {
                            parsed.instrumental -> {
                                InstrumentalLyricsView(
                                    sourceLabel = ready.source.labelEs,
                                    onSearchOther = vm::openLyricsSearchPicker,
                                    onEditManual = { showManualEditor = true },
                                )
                            }
                            parsed.isSynced -> {
                                KaraokeSyncedLyricsView(
                                    lines = parsed.lines,
                                    positionMs = positionMs,
                                    isPlaying = playerState.isPlaying,
                                    accentColor = accentColor,
                                    sourceLabel = ready.source.labelEs,
                                    onSeekTo = { ms ->
                                        positionMs = ms
                                        player.seekTo(ms)
                                    },
                                )
                            }
                            else -> {
                                PlainTextLyricsView(
                                    text = parsed.plainText,
                                    sourceLabel = ready.source.labelEs,
                                    onSearchSynced = vm::openLyricsSearchPicker,
                                    onEditManual = { showManualEditor = true },
                                )
                            }
                        }
                    }
                    ui.resolution is LyricsResolution.NotFound -> {
                        val nf = ui.resolution as LyricsResolution.NotFound
                        NotFoundLyricsView(
                            message = nf.message,
                            offline = nf.offline,
                            onRetry = { vm.loadLyricsForTrack(currentTrackId, bypassCache = true) },
                            onSearchManual = vm::openLyricsSearchPicker,
                            onPasteEdit = { showManualEditor = true },
                        )
                    }
                }
            }

            // Controles compactos de reproducción en la parte inferior
            if (playerState.hasMedia) {
                LyricsMiniTransport(
                    positionMs = positionMs,
                    durationMs = playerState.durationMs,
                    isPlaying = playerState.isPlaying,
                    accentColor = accentColor,
                    onSeekChange = { draggingSeek = true; positionMs = it },
                    onSeekFinished = { draggingSeek = false; player.seekTo(positionMs) },
                    onPrev = player::previous,
                    onToggle = player::togglePlay,
                    onNext = player::next,
                )
            }
        }
    }

    if (showManualEditor && currentTrackId > 0L) {
        val currentRaw = (ui.resolution as? LyricsResolution.Ready)?.let { r ->
            r.rawSynced ?: r.rawPlain
        }.orEmpty()
        ManualLyricsDialog(
            initialText = currentRaw,
            trackTitle = playerState.title,
            onSave = { text ->
                vm.saveManualLyrics(currentTrackId, text)
                showManualEditor = false
            },
            onDismiss = { showManualEditor = false },
        )
    }
}

@Composable
private fun KaraokeSyncedLyricsView(
    lines: List<LrcLine>,
    positionMs: Long,
    isPlaying: Boolean,
    accentColor: Color,
    sourceLabel: String,
    onSeekTo: (Long) -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var userPausedAutoScroll by remember { mutableStateOf(false) }

    val activeIndex = remember(lines, positionMs) {
        LrcParser.findActiveLineIndex(lines, positionMs)
    }

    // Detecta scroll manual para no pelear con el dedo del usuario y reanuda tras 3.5 s
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            userPausedAutoScroll = true
        } else if (userPausedAutoScroll) {
            delay(3500L)
            userPausedAutoScroll = false
        }
    }

    // Auto-scroll suave manteniendo el verso activo centrado en pantalla
    LaunchedEffect(activeIndex, userPausedAutoScroll, viewportHeightPx) {
        if (activeIndex >= 0 && !userPausedAutoScroll && viewportHeightPx > 0) {
            val centerOffset = -(viewportHeightPx * 0.34f).toInt()
            listState.animateScrollToItem(index = activeIndex, scrollOffset = centerOffset)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Insignia discreta del origen y ayuda táctil
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Karaoke · $sourceLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor.copy(alpha = 0.85f),
                )
                Text(
                    "Toca un verso para saltar",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { viewportHeightPx = it.height },
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 48.dp, bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(lines, key = { idx, line -> "${idx}_${line.timeMs}" }) { index, line ->
                    val isActive = index == activeIndex
                    val isPast = activeIndex >= 0 && index < activeIndex

                    val targetColor = when {
                        isActive -> accentColor
                        isPast -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.32f)
                        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f)
                    }
                    val animatedColor by animateColorAsState(
                        targetValue = targetColor,
                        animationSpec = tween(durationMillis = 220),
                        label = "lyricLineColor",
                    )

                    val displayText = line.text.ifBlank { "♪  ♪  ♪" }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (isActive) accentColor.copy(alpha = 0.13f) else Color.Transparent
                            )
                            .clickable {
                                userPausedAutoScroll = false
                                onSeekTo(line.timeMs)
                            }
                            .padding(horizontal = 12.dp, vertical = if (isActive) 10.dp else 7.dp),
                    ) {
                        Text(
                            text = displayText,
                            style = if (isActive) {
                                MaterialTheme.typography.headlineSmall.copy(
                                    fontWeight = FontWeight.Bold,
                                    lineHeight = 32.sp,
                                )
                            } else {
                                MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    lineHeight = 26.sp,
                                )
                            },
                            color = animatedColor,
                        )
                    }
                }
            }
        }

        // Botón flotante para volver al verso activo si el usuario desplazó manualmente
        if (userPausedAutoScroll && activeIndex >= 0 && isPlaying) {
            AssistChip(
                onClick = {
                    userPausedAutoScroll = false
                    scope.launch {
                        val centerOffset = -(viewportHeightPx * 0.34f).toInt()
                        listState.animateScrollToItem(index = activeIndex, scrollOffset = centerOffset)
                    }
                },
                label = { Text("Seguir letra") },
                leadingIcon = { Icon(Icons.Filled.MyLocation, null, modifier = Modifier.size(16.dp)) },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    labelColor = accentColor,
                    leadingIconContentColor = accentColor,
                ),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.65f)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
            )
        }
    }
}

@Composable
private fun PlainTextLyricsView(
    text: String,
    sourceLabel: String,
    onSearchSynced: () -> Unit,
    onEditManual: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Texto plano · $sourceLabel",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onSearchSynced) {
                Text("Buscar sincronizada")
            }
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f),
            )
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = onEditManual) {
                Icon(Icons.Filled.Edit, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Pegar o editar letra (.lrc / texto)")
            }
        }
    }
}

@Composable
private fun InstrumentalLyricsView(
    sourceLabel: String,
    onSearchOther: () -> Unit,
    onEditManual: () -> Unit,
) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Filled.MusicNote, null, tint = Accent, modifier = Modifier.size(56.dp))
            Text("Pista instrumental", style = MaterialTheme.typography.titleLarge)
            Text(
                "Origen: $sourceLabel",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            BigButton("Buscar otra versión", Icons.Filled.Search, onClick = onSearchOther, modifier = Modifier.fillMaxWidth(), tonal = true)
            BigButton("Pegar / Editar letra", Icons.Filled.Edit, onClick = onEditManual, modifier = Modifier.fillMaxWidth(), tonal = true)
        }
    }
}

@Composable
private fun NotFoundLyricsView(
    message: String,
    offline: Boolean,
    onRetry: () -> Unit,
    onSearchManual: () -> Unit,
    onPasteEdit: () -> Unit,
) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(MiDjIcons.Lyrics, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(44.dp))
                Text(
                    if (offline) "Sin letra en caché local" else "No encontramos una coincidencia exacta",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (!offline) {
                    BigButton(
                        "Buscar versiones en LRCLIB",
                        Icons.Filled.Search,
                        onClick = onSearchManual,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BigButton(
                    "Pegar / Editar letra",
                    Icons.Filled.Edit,
                    onClick = onPasteEdit,
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
                TextButton(onClick = onRetry) {
                    Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Reintentar consulta automática")
                }
            }
        }
    }
}

@Composable
private fun CandidatePickerView(
    initialQuery: String,
    candidates: List<LyricsCandidate>,
    busy: Boolean,
    error: String?,
    canCancelToLyrics: Boolean,
    onSearch: (String) -> Unit,
    onPick: (LyricsCandidate) -> Unit,
    onOpenManualEditor: () -> Unit,
    onCancel: () -> Unit,
) {
    var queryDraft by remember(initialQuery) { mutableStateOf(initialQuery) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "Elige la versión correcta (LRCLIB)",
                style = MaterialTheme.typography.titleMedium,
            )
            if (canCancelToLyrics) {
                TextButton(onClick = onCancel) { Text("Volver") }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = queryDraft,
                onValueChange = { queryDraft = it },
                placeholder = { Text("Artista y título…") },
                trailingIcon = {
                    if (queryDraft.isNotEmpty()) {
                        IconButton(onClick = { queryDraft = "" }) {
                            Icon(Icons.Filled.Close, "Limpiar")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            FilledIconButton(
                onClick = { onSearch(queryDraft) },
                enabled = !busy && queryDraft.isNotBlank(),
                modifier = Modifier.size(52.dp),
            ) {
                Icon(Icons.Filled.Search, "Buscar")
            }
        }

        if (busy) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (error != null) {
                    item(key = "cand_err") {
                        Text(
                            error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }
                items(candidates, key = { it.id }) { cand ->
                    Surface(
                        onClick = { onPick(cand) },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            1.dp,
                            if (cand.hasSynced) Accent.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    cand.trackName,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                val badge = when {
                                    cand.hasSynced -> "Sincronizada (.lrc)"
                                    cand.instrumental -> "Instrumental"
                                    else -> "Texto plano"
                                }
                                Text(
                                    badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (cand.hasSynced) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val sub = listOfNotNull(
                                cand.artistName.takeIf { it.isNotBlank() },
                                cand.albumName,
                                cand.durationSec?.let { formatMs(it * 1000L) },
                            ).joinToString(" · ")
                            Text(
                                sub,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                item(key = "cand_manual_fallback") {
                    Spacer(Modifier.height(6.dp))
                    BigButton(
                        "Pegar / Editar letra manualmente",
                        Icons.Filled.Edit,
                        onClick = onOpenManualEditor,
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualLyricsDialog(
    initialText: String,
    trackTitle: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var draft by remember(initialText) { mutableStateOf(initialText) }
    val preview = remember(draft) { LrcParser.parse(draft) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pegar / Editar letra") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    trackTitle.ifEmpty { "Canción actual" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val status = when {
                        draft.isBlank() -> "Vacío (borra la caché si guardas)"
                        preview.isSynced -> "Formato .lrc (${preview.lines.size} versos sincronizados)"
                        else -> "Texto plano (${draft.lines().count { it.isNotBlank() }} líneas)"
                    }
                    Text(
                        status,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (preview.isSynced) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (!clip.isNullOrBlank()) draft = clip
                        },
                    ) {
                        Icon(Icons.Filled.ContentPaste, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pegar")
                    }
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Pega texto plano o formato .lrc:\n[00:12.50]Primer verso…") },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 320.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft) }) {
                Text(if (draft.isBlank()) "Borrar caché" else "Guardar en caché")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        },
    )
}

@Composable
private fun LyricsMiniTransport(
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    accentColor: Color,
    onSeekChange: (Long) -> Unit,
    onSeekFinished: () -> Unit,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.92f),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        ) {
            val dur = durationMs.coerceAtLeast(1L)
            Slider(
                value = positionMs.coerceIn(0L, dur).toFloat(),
                onValueChange = { onSeekChange(it.toLong()) },
                onValueChangeFinished = onSeekFinished,
                valueRange = 0f..dur.toFloat(),
                modifier = Modifier.fillMaxWidth().height(28.dp),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    formatMs(positionMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onPrev, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.SkipPrevious, "Anterior", modifier = Modifier.size(30.dp))
                    }
                    FilledIconButton(
                        onClick = onToggle,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = accentColor,
                            contentColor = Color.Black,
                        ),
                        modifier = Modifier.size(52.dp),
                    ) {
                        Icon(
                            if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            if (isPlaying) "Pausa" else "Reproducir",
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.SkipNext, "Siguiente", modifier = Modifier.size(30.dp))
                    }
                }
                Text(
                    formatMs(durationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Asegura que el color extraído de la carátula sea suficientemente luminoso y legible sobre AMOLED #000000. */
private fun ensureReadableOnAmoled(c: Color): Color {
    val luma = 0.299f * c.red + 0.587f * c.green + 0.114f * c.blue
    if (luma >= 0.48f) return c
    val boost = (0.58f - luma).coerceIn(0f, 0.55f)
    return Color(
        red = (c.red + boost).coerceIn(0f, 1f),
        green = (c.green + boost).coerceIn(0f, 1f),
        blue = (c.blue + boost).coerceIn(0f, 1f),
        alpha = 1f,
    )
}
