package com.midj.app.ui

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.core.content.ContextCompat
import com.midj.app.data.KaraokeDefaultMode
import com.midj.app.lyrics.LyricsResolution
import com.midj.app.lyrics.VocalPitchMonitor
import com.midj.app.ui.theme.LocalAccentColor
import com.midj.core.audio.AutoSyncEstimator
import com.midj.core.audio.ElasticSweepCalculator
import com.midj.core.lyrics.KaraokeTimeline
import com.midj.core.lyrics.KaraokeTimelineState
import com.midj.core.lyrics.LrcLine
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LyricsCandidate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pantalla nativa de Letras en tiempo real de Pulsar (v1.3 Parte 2):
 *  - Modo Lectura pulido (degradados superior/inferior, `• • •` en silencios > 4s, barrido horizontal
 *    y control compacto de sincronía `-0.5s / +0.5s` persistido en Room por canción).
 *  - Modo Estudio Pro (layout exacto de 9 bloques sobre `#050507`, afinador vocal YIN protegido
 *    para Bluetooth A2DP, onda interactiva con marcadores de pausa y mezclador rápido).
 *  - Bucle ligero de posición cada 33 ms (~30 fps) únicamente mientras está abierta y reproduciendo.
 *  - `FLAG_KEEP_SCREEN_ON` vía `DisposableEffect` respetando la preferencia de Ajustes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    val player = vm.player
    val playerState by player.state.collectAsState()
    val appearance by vm.appearance.collectAsState()
    val ui by vm.lyricsUi.collectAsState()
    val aiModels by vm.aiModels.collectAsState()
    val stemCache by vm.stemCache.collectAsState()
    val separationState by vm.vocalSeparation.collectAsState()
    val alignmentState by vm.forcedAlignment.collectAsState()
    val aiDiagnosticsReport by vm.aiDiagnosticsReport.collectAsState()
    val stemVocalGain by vm.stemVocalGain.collectAsState()
    val stemInstrumentalGain by vm.stemInstrumentalGain.collectAsState()
    val activeStemTrackId by vm.activeStemTrackId.collectAsState()
    val accentColor = LocalAccentColor.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAiLogsDialog by remember { mutableStateOf(false) }

    val vocalModelReady = aiModels.any {
        it.slot == com.midj.app.ai.OnnxModelSlot.VOCAL_SEPARATOR &&
            it.status == com.midj.app.ai.ModelInstallStatus.READY
    }
    val ctcModelReady = aiModels.any {
        it.slot == com.midj.app.ai.OnnxModelSlot.WORD_ALIGNER_CTC &&
            it.status == com.midj.app.ai.ModelInstallStatus.READY
    }

    // Modo inicial según Ajustes (Lectura o Estudio), conmutables al instante
    var isStudioMode by rememberSaveable(appearance.karaokeDefaultMode) {
        mutableStateOf(appearance.karaokeDefaultMode == KaraokeDefaultMode.STUDIO)
    }

    // Mantener pantalla encendida vía Window FLAG_KEEP_SCREEN_ON solo mientras LyricsScreen está visible
    DisposableEffect(context, appearance.karaokeKeepScreenOn) {
        val window = context.findActivity()?.window
        if (appearance.karaokeKeepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Activa el tap DSP de ExoPlayer SOLO mientras LyricsScreen está abierto (0 % CPU en segundo plano)
    DisposableEffect(vm.audioTap) {
        vm.audioTap.setTapEnabled(true)
        onDispose { vm.audioTap.setTapEnabled(false) }
    }
    val songAudio by vm.audioTap.snapshot.collectAsState()

    // Monitor vocal YIN + Comparador Armónico (protegido para Bluetooth A2DP) — liberado al salir o cambiar a Lectura
    val pitchMonitor = remember(context, vm.audioTap) {
        VocalPitchMonitor(context.applicationContext, vm.audioTap)
    }
    val tunerState by pitchMonitor.state.collectAsState()

    LaunchedEffect(appearance.karaokeMicSensitivity) {
        pitchMonitor.updateSensitivity(appearance.karaokeMicSensitivity)
    }
    LaunchedEffect(appearance.karaokeBluetoothLatencyMs) {
        pitchMonitor.updateBluetoothLatencyMs(appearance.karaokeBluetoothLatencyMs)
    }
    LaunchedEffect(isStudioMode) {
        if (!isStudioMode && tunerState.isActive) {
            pitchMonitor.stop()
        }
    }
    DisposableEffect(pitchMonitor) {
        onDispose { pitchMonitor.stop() }
    }

    // Permiso RECORD_AUDIO solicitado SOLO cuando el usuario toca el botón de micrófono del panel
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pitchMonitor.start(scope, appearance.karaokeMicSensitivity, appearance.karaokeBluetoothLatencyMs)
        }
    }

    fun toggleStudioMic() {
        if (tunerState.isActive) {
            pitchMonitor.stop()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            pitchMonitor.start(scope, appearance.karaokeMicSensitivity, appearance.karaokeBluetoothLatencyMs)
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val currentMediaId = playerState.queue.getOrNull(playerState.currentIndex)?.mediaId
    val currentTrackId = currentMediaId?.toLongOrNull() ?: -1L

    // Cargar letra SOLO bajo demanda cuando esta pantalla está abierta o cambia la canción activa
    LaunchedEffect(currentTrackId) {
        if (currentTrackId > 0L) {
            vm.loadLyricsForTrack(currentTrackId)
        }
    }

    // Bucle ligero cada 33 ms (~30 fps) mientras isPlaying == true (estado local sin recomponer otras pantallas)
    var positionMs by remember { mutableLongStateOf(player.positionMs) }
    var draggingSeek by remember { mutableStateOf(false) }
    LaunchedEffect(playerState.isPlaying, playerState.currentIndex) {
        while (true) {
            if (!draggingSeek) positionMs = player.positionMs
            delay(if (playerState.isPlaying) 33L else 250L)
        }
    }

    var showManualEditor by remember { mutableStateOf(false) }
    val readyResolution = ui.resolution as? LyricsResolution.Ready
    val currentOffsetMs = readyResolution?.offsetMs ?: 0L

    // Calculadores DSP de barrido elástico y sugerencia opcional de auto-sincronía por correlación cruzada
    val elasticSweep = remember(currentTrackId) { ElasticSweepCalculator() }
    val autoSyncEstimator = remember(currentTrackId) { AutoSyncEstimator() }
    var autoSyncDeltaMs by remember(currentTrackId, currentOffsetMs) { mutableStateOf<Long?>(null) }

    val syncedLines = if (readyResolution != null && readyResolution.parsed.isSynced) {
        readyResolution.parsed.lines
    } else {
        emptyList()
    }

    val timeline = remember(syncedLines, positionMs, playerState.durationMs, currentOffsetMs) {
        KaraokeTimeline.compute(
            lines = syncedLines,
            positionMs = positionMs,
            trackDurationMs = playerState.durationMs,
            offsetMs = currentOffsetMs,
        )
    }

    var showSyncSheet by remember { mutableStateOf(false) }

    val effectiveSweepFraction = remember(
        timeline.activeIndex,
        timeline.sweepFraction,
        timeline.singingDurationMs,
        positionMs,
        songAudio.vocalActivity,
        songAudio.isActive,
        appearance.karaokeElasticSweep,
        playerState.isPlaying,
    ) {
        val singingDurMs = timeline.singingDurationMs.coerceAtLeast(300L)
        val useElastic = appearance.karaokeElasticSweep && songAudio.isActive && playerState.isPlaying
        elasticSweep.update(
            lineIndex = timeline.activeIndex,
            baseFraction = timeline.sweepFraction,
            positionMs = positionMs,
            lineDurationMs = singingDurMs,
            vocalActivity = songAudio.vocalActivity,
            enabled = useElastic,
        )
    }

    // Observa VAD vs calendario LRC para sugerir auto-sincronía tras >= 10 s si |delta| >= 300 ms
    LaunchedEffect(positionMs, songAudio.timestampMs, playerState.isPlaying, currentTrackId, currentOffsetMs) {
        if (playerState.isPlaying && songAudio.isActive && syncedLines.isNotEmpty() && currentTrackId > 0L) {
            val suggestion = autoSyncEstimator.observe(
                trackId = currentTrackId,
                positionMs = positionMs,
                vocalActivity = songAudio.vocalActivity,
                lines = syncedLines,
                currentOffsetMs = currentOffsetMs,
                trackDurationMs = playerState.durationMs,
            )
            autoSyncDeltaMs = suggestion?.suggestedDeltaMs
        }
    }

    fun applyAutoSync(deltaMs: Long) {
        if (currentTrackId <= 0L) return
        vm.setLyricsOffset(currentTrackId, currentOffsetMs + deltaMs)
        autoSyncDeltaMs = null
        autoSyncEstimator.reset()
    }

    // Si estamos en Modo Estudio Pro y no está abierto el selector de búsqueda ni cargando
    val studioReady = if (
        isStudioMode &&
        currentTrackId > 0L &&
        !ui.loading &&
        !ui.showSearchPicker &&
        readyResolution != null &&
        !readyResolution.parsed.instrumental
    ) readyResolution else null

    if (studioReady != null) {
        val stemsReadyForTrack = currentTrackId in stemCache.readySongIds
        val isStemModeActive = activeStemTrackId == currentTrackId && currentTrackId > 0L
        KaraokeStudioProView(
            trackId = currentTrackId,
            title = playerState.title,
            artist = playerState.artist,
            artworkUri = playerState.artworkUri,
            parsed = studioReady.parsed,
            timeline = timeline,
            sweepFraction = effectiveSweepFraction,
            offsetMs = currentOffsetMs,
            autoSyncDeltaMs = autoSyncDeltaMs,
            positionMs = positionMs,
            durationMs = playerState.durationMs,
            isPlaying = playerState.isPlaying,
            shuffle = playerState.shuffle,
            repeatMode = playerState.repeatMode,
            musicVolume = playerState.musicVolume,
            micSensitivity = appearance.karaokeMicSensitivity,
            tuner = tunerState,
            vocalModelReady = vocalModelReady,
            ctcModelReady = ctcModelReady,
            stemsReadyForTrack = stemsReadyForTrack,
            isStemModeActive = isStemModeActive,
            stemVocalGain = stemVocalGain,
            stemInstrumentalGain = stemInstrumentalGain,
            separationState = separationState,
            alignmentState = alignmentState,
            onBack = onBack,
            onSwitchToReading = { isStudioMode = false },
            onOpenSearch = vm::openLyricsSearchPicker,
            onOpenManualEdit = { showManualEditor = true },
            onSeekTo = { ms ->
                positionMs = ms
                player.seekTo(ms)
            },
            onTogglePlay = player::togglePlay,
            onPrev = player::previous,
            onNext = player::next,
            onToggleShuffle = player::toggleShuffle,
            onCycleRepeat = player::cycleRepeat,
            onMusicVolumeChange = player::setVolume,
            onMicSensitivityChange = { pct ->
                pitchMonitor.updateSensitivity(pct)
                vm.setKaraokeMicSensitivity(pct)
            },
            onToggleMic = ::toggleStudioMic,
            onOpenSyncSheet = { showSyncSheet = true },
            onApplyAutoSync = ::applyAutoSync,
            onKaraokeAiAction = {
                if (!vocalModelReady && !stemsReadyForTrack) {
                    onOpenSettings()
                } else {
                    vm.toggleOrPrepareKaraokeStems(currentTrackId)
                }
            },
            onCancelSeparation = vm::cancelVocalSeparation,
            onAlignWithAi = {
                if (!ctcModelReady) {
                    onOpenSettings()
                } else {
                    vm.alignLyricsWithAi(currentTrackId, songTitle = playerState.title)
                }
            },
            onCancelAlignment = vm::cancelForcedAlignment,
            onOpenAiLogs = { showAiLogsDialog = true },
            onStemVocalGainChange = { gain -> vm.setStemVocalGain(currentTrackId, gain) },
            onStemInstrumentalGainChange = { gain -> vm.setStemInstrumentalGain(currentTrackId, gain) },
            onApplyStemMixPreset = { preset -> vm.applyStemMixPreset(currentTrackId, preset) },
        )
    } else {
        // ==================== MODO LECTURA PULIDO / ESTADOS AUXILIARES ====================
        val bgColor = MaterialTheme.colorScheme.background
        Box(Modifier.fillMaxSize().background(bgColor)) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.18f),
                            accentColor.copy(alpha = 0.05f),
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
                        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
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
                            IconButton(onClick = vm::openLyricsSearchPicker, modifier = Modifier.size(44.dp)) {
                                Icon(Icons.Filled.Search, "Buscar versiones en LRCLIB")
                            }
                            IconButton(onClick = { showManualEditor = true }, modifier = Modifier.size(44.dp)) {
                                Icon(Icons.Filled.Edit, "Pegar o editar letra")
                            }
                        }
                    },
                )

                // Selector tipo pill limpio para alternar entre "Lectura" y "Estudio"
                if (currentTrackId > 0L && readyResolution != null && !ui.showSearchPicker && !ui.loading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ReadingStudioModePill(
                            isStudio = isStudioMode,
                            accentColor = accentColor,
                            onSelectStudio = { isStudioMode = it },
                        )
                        if (readyResolution.parsed.isSynced) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (autoSyncDeltaMs != null) {
                                    val compactAuto = formatOffsetSeconds(autoSyncDeltaMs!!).replace(" ", "")
                                    Surface(
                                        onClick = { applyAutoSync(autoSyncDeltaMs!!) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = accentColor.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.70f)),
                                    ) {
                                        Text(
                                            text = "Auto: $compactAuto",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = accentColor,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                                CompactSyncOffsetBar(
                                    offsetMs = currentOffsetMs,
                                    accentColor = accentColor,
                                    onMinus = { vm.adjustLyricsOffset(currentTrackId, -500L) },
                                    onOpenSheet = { showSyncSheet = true },
                                    onPlus = { vm.adjustLyricsOffset(currentTrackId, 500L) },
                                )
                            }
                        }
                    }
                }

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
                                Text("Buscando letra…", style = MaterialTheme.typography.titleMedium)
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
                        readyResolution != null -> {
                            val parsed = readyResolution.parsed
                            when {
                                parsed.instrumental -> {
                                    InstrumentalLyricsView(
                                        sourceLabel = readyResolution.source.labelEs,
                                        onSearchOther = vm::openLyricsSearchPicker,
                                        onEditManual = { showManualEditor = true },
                                    )
                                }
                                parsed.isSynced -> {
                                    PolishedReadingSyncedView(
                                        lines = parsed.lines,
                                        timeline = timeline,
                                        sweepFraction = effectiveSweepFraction,
                                        offsetMs = currentOffsetMs,
                                        isPlaying = playerState.isPlaying,
                                        accentColor = accentColor,
                                        backgroundColor = bgColor,
                                        sourceLabel = readyResolution.source.labelEs,
                                        onSeekTo = { ms ->
                                            positionMs = ms
                                            player.seekTo(ms)
                                        },
                                    )
                                }
                                else -> {
                                    PlainTextLyricsView(
                                        text = parsed.plainText,
                                        sourceLabel = readyResolution.source.labelEs,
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
    }

    if (showAiLogsDialog) {
        AiDiagnosticsConsoleDialog(
            report = aiDiagnosticsReport,
            isRunning = separationState.running || alignmentState.running,
            onClear = vm::clearAiDiagnostics,
            onDismiss = { showAiLogsDialog = false },
        )
    }

    if (showSyncSheet && currentTrackId > 0L && syncedLines.isNotEmpty()) {
        val firstSung = remember(syncedLines) { KaraokeTimeline.firstSungLine(syncedLines) }
        val visibleSung = remember(syncedLines, timeline.activeIndex) {
            val idx = timeline.activeIndex
            val cur = if (idx >= 0) syncedLines.getOrNull(idx)?.takeIf { it.text.isNotBlank() } else null
            cur ?: syncedLines.drop((idx + 1).coerceAtLeast(0)).firstOrNull { it.text.isNotBlank() }
        }
        SyncOffsetQuickSheet(
            offsetMs = currentOffsetMs,
            positionMs = positionMs,
            firstSungLine = firstSung,
            visibleSungLine = visibleSung?.takeIf { firstSung == null || it.timeMs != firstSung.timeMs },
            autoSyncDeltaMs = autoSyncDeltaMs,
            accentColor = accentColor,
            onAdjust = { delta -> vm.adjustLyricsOffset(currentTrackId, delta) },
            onReset = { vm.setLyricsOffset(currentTrackId, 0L) },
            onTapToSync = { targetLineTimeMs ->
                vm.applyTapToSync(currentTrackId, targetLineTimeMs, player.positionMs)
                autoSyncDeltaMs = null
                autoSyncEstimator.reset()
            },
            onApplyAutoSync = ::applyAutoSync,
            onDismiss = { showSyncSheet = false },
        )
    }

    if (showManualEditor && currentTrackId > 0L) {
        val currentRaw = readyResolution?.let { r -> r.rawSynced ?: r.rawPlain }.orEmpty()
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

/**
 * Panel rápido de Sincronía + Tap-to-Sync (Pulsar v1.5):
 *  - Se abre sin pausar la música sobre fondo AMOLED `#0F1215` con borde `1.dp` `#1F2429`.
 *  - Controles rápidos `-1.0 s`, `-0.5 s`, `0.0 s`, `+0.5 s`, `+1.0 s` guardados al instante en Room.
 *  - Botón destacado en `accentColor`: «Sincronizar ahora (1.ª frase)» + opción rápida para el verso visible.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SyncOffsetQuickSheet(
    offsetMs: Long,
    positionMs: Long,
    firstSungLine: LrcLine?,
    visibleSungLine: LrcLine?,
    autoSyncDeltaMs: Long?,
    accentColor: Color,
    onAdjust: (Long) -> Unit,
    onReset: () -> Unit,
    onTapToSync: (Long) -> Unit,
    onApplyAutoSync: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0F1215),
        contentColor = Color.White,
        dragHandle = {
            Box(
                Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF2B3138))
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 4.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Encabezado con desfase actual y tiempo en vivo
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "Sincronía en vivo",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = "La música sigue sonando · Reproduciendo ${LrcParser.formatTimestamp(positionMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF9CA3AF),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = accentColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                ) {
                    Text(
                        text = formatOffsetSeconds(offsetMs),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Fila de 5 controles rápidos: -1.0s, -0.5s, 0.0s, +0.5s, +1.0s
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF0A0D10),
                border = BorderStroke(1.dp, Color(0xFF1F2429)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SyncStepChip("−1.0s", accentColor, Modifier.weight(1f)) { onAdjust(-1_000L) }
                    SyncStepChip("−0.5s", accentColor, Modifier.weight(1f)) { onAdjust(-500L) }
                    SyncStepChip(
                        label = "0.0s",
                        accentColor = accentColor,
                        modifier = Modifier.weight(1f),
                        highlighted = offsetMs == 0L,
                        onClick = onReset,
                    )
                    SyncStepChip("+0.5s", accentColor, Modifier.weight(1f)) { onAdjust(500L) }
                    SyncStepChip("+1.0s", accentColor, Modifier.weight(1f)) { onAdjust(1_000L) }
                }
            }

            // Botón destacado Tap-to-Sync (1.ª frase)
            if (firstSungLine != null) {
                Button(
                    onClick = { onTapToSync(firstSungLine.timeMs) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = Color(0xFF050507),
                    ),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Sincronizar ahora (1.ª frase)",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "${LrcParser.formatTimestamp(firstSungLine.timeMs)} · «${firstSungLine.text}»",
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = Color(0xFF050507).copy(alpha = 0.78f),
                        )
                    }
                }
            }

            // Opción rápida para sincronizar el verso visible (si es distinto de la 1.ª frase)
            if (visibleSungLine != null) {
                OutlinedButton(
                    onClick = { onTapToSync(visibleSungLine.timeMs) },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Color(0xFF1F2429)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color(0xFF14181D),
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Sincronizar verso visible ahora",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accentColor,
                        )
                        Text(
                            text = "${LrcParser.formatTimestamp(visibleSungLine.timeMs)} · «${visibleSungLine.text}»",
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = Color(0xFF9CA3AF),
                        )
                    }
                }
            }

            // Sugerencia opcional de Auto-Sincronía DSP si está disponible
            if (autoSyncDeltaMs != null) {
                val compactAuto = formatOffsetSeconds(autoSyncDeltaMs)
                OutlinedButton(
                    onClick = { onApplyAutoSync(autoSyncDeltaMs) },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Aplicar sugerencia Auto DSP ($compactAuto)",
                        color = accentColor,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncStepChip(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (highlighted) accentColor.copy(alpha = 0.18f) else Color(0xFF14181D),
        border = BorderStroke(
            1.dp,
            if (highlighted) accentColor.copy(alpha = 0.65f) else Color(0xFF1F2429),
        ),
        modifier = modifier.height(38.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (highlighted) accentColor else Color.White,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ReadingStudioModePill(
    isStudio: Boolean,
    accentColor: Color,
    onSelectStudio: (Boolean) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModePillSegment("Lectura", selected = !isStudio, accentColor = accentColor) { onSelectStudio(false) }
            ModePillSegment("Estudio", selected = isStudio, accentColor = accentColor) { onSelectStudio(true) }
        }
    }
}

@Composable
private fun ModePillSegment(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) accentColor.copy(alpha = 0.20f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CompactSyncOffsetBar(
    offsetMs: Long,
    accentColor: Color,
    onMinus: () -> Unit,
    onOpenSheet: () -> Unit,
    onPlus: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Text(
                text = "−0.5s",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onMinus)
                    .padding(horizontal = 7.dp, vertical = 4.dp),
            )
            Text(
                text = formatOffsetSeconds(offsetMs),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (offsetMs != 0L) accentColor else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenSheet)
                    .padding(horizontal = 5.dp, vertical = 4.dp),
            )
            Text(
                text = "+0.5s",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onPlus)
                    .padding(horizontal = 7.dp, vertical = 4.dp),
            )
        }
    }
}

/**
 * MODO LECTURA PULIDO (v1.3 Parte 2):
 *  - Degradados superior (32.dp) e inferior (40.dp) hacia el color de fondo.
 *  - Indicador `• • •` animado antes del primer verso y en pausas instrumentales `> 4000 ms`.
 *  - Verso activo en `21.sp` Bold con brillo y barrido horizontal progresivo en `accentColor`.
 *  - Versos inactivos en blanco al `38%` de opacidad; tocar cualquier verso hace seek exacto.
 */
@Composable
private fun PolishedReadingSyncedView(
    lines: List<LrcLine>,
    timeline: KaraokeTimelineState,
    sweepFraction: Float,
    offsetMs: Long,
    isPlaying: Boolean,
    accentColor: Color,
    backgroundColor: Color,
    sourceLabel: String,
    onSeekTo: (Long) -> Unit,
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var userPausedAutoScroll by remember { mutableStateOf(false) }

    val activeIndex = timeline.activeIndex

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            userPausedAutoScroll = true
        } else if (userPausedAutoScroll) {
            delay(3500L)
            userPausedAutoScroll = false
        }
    }

    LaunchedEffect(activeIndex, userPausedAutoScroll, viewportHeightPx) {
        if (activeIndex >= 0 && !userPausedAutoScroll && viewportHeightPx > 0) {
            val centerOffset = -(viewportHeightPx * 0.34f).toInt()
            // +1 si mostramos el encabezado de puntos de entrada al inicio
            val targetIdx = activeIndex + 1
            listState.animateScrollToItem(index = targetIdx, scrollOffset = centerOffset)
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Lectura · $sourceLabel",
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor.copy(alpha = 0.85f),
                )
                Text(
                    "Toca un verso para saltar",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { viewportHeightPx = it.height },
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 42.dp, bottom = 120.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Indicador inicial `• • •` antes del primer verso
                    item(key = "lead_in_intro") {
                        if (activeIndex < 0 && timeline.showLeadInDots) {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                LeadInDotsIndicator(
                                    progress = timeline.leadInProgress,
                                    accentColor = accentColor,
                                )
                            }
                        } else {
                            Spacer(Modifier.height(2.dp))
                        }
                    }

                    itemsIndexed(lines, key = { idx, line -> "${idx}_${line.timeMs}" }) { index, line ->
                        val isActive = index == activeIndex
                        val isBlankLine = line.text.isBlank()

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isActive && !isBlankLine) accentColor.copy(alpha = 0.11f)
                                    else Color.Transparent
                                )
                                .clickable {
                                    userPausedAutoScroll = false
                                    onSeekTo((line.timeMs - offsetMs).coerceAtLeast(0L))
                                }
                                .padding(horizontal = 12.dp, vertical = if (isActive) 10.dp else 6.dp),
                        ) {
                            val nextLineMs = lines.getOrNull(index + 1)?.timeMs
                                ?: (line.timeMs + 4_000L)
                            val lineEndMs = nextLineMs.coerceAtLeast(line.timeMs + 200L)
                            val timedWords = remember(line, lineEndMs) {
                                line.resolveTimedWords(lineEndMs)
                            }
                            when {
                                isActive && (isBlankLine || timeline.showLeadInDots) -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (!isBlankLine) {
                                            LivingKaraokeSweepText(
                                                text = line.text,
                                                timedWords = timedWords,
                                                effectivePositionMs = timeline.effectivePositionMs,
                                                fallbackSweepFraction = sweepFraction,
                                                accentColor = accentColor,
                                                fontSize = 21.sp,
                                                lineHeight = 29.sp,
                                                textAlign = TextAlign.Start,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                        LeadInDotsIndicator(
                                            progress = timeline.leadInProgress,
                                            accentColor = accentColor,
                                        )
                                    }
                                }
                                isActive -> {
                                    LivingKaraokeSweepText(
                                        text = line.text,
                                        timedWords = timedWords,
                                        effectivePositionMs = timeline.effectivePositionMs,
                                        fallbackSweepFraction = sweepFraction,
                                        accentColor = accentColor,
                                        fontSize = 21.sp,
                                        lineHeight = 29.sp,
                                        textAlign = TextAlign.Start,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                else -> {
                                    Text(
                                        text = line.text.ifBlank { "♪  ♪  ♪" },
                                        fontSize = 16.sp,
                                        lineHeight = 24.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White.copy(alpha = 0.38f),
                                    )
                                }
                            }
                        }
                    }
                }

                // Degradado suave en borde superior (32.dp)
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(32.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(backgroundColor, Color.Transparent)
                            )
                        ),
                )

                // Degradado suave en borde inferior (40.dp)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(40.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, backgroundColor)
                            )
                        ),
                )
            }
        }

        if (userPausedAutoScroll && activeIndex >= 0 && isPlaying) {
            AssistChip(
                onClick = {
                    userPausedAutoScroll = false
                    scope.launch {
                        val centerOffset = -(viewportHeightPx * 0.34f).toInt()
                        listState.animateScrollToItem(index = activeIndex + 1, scrollOffset = centerOffset)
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
            Icon(Icons.Filled.MusicNote, null, tint = LocalAccentColor.current, modifier = Modifier.size(56.dp))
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
                Icon(MiDjIcons.Lyrics, null, tint = LocalAccentColor.current, modifier = Modifier.size(44.dp))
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
    val accent = LocalAccentColor.current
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
                CircularProgressIndicator(color = accent)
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
                            if (cand.hasSynced) accent.copy(alpha = 0.45f)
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
                                    color = if (cand.hasSynced) accent else MaterialTheme.colorScheme.onSurfaceVariant,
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
    val accent = LocalAccentColor.current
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
                        color = if (preview.isSynced) accent else MaterialTheme.colorScheme.onSurfaceVariant,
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
                            contentColor = MaterialTheme.colorScheme.onPrimary,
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
