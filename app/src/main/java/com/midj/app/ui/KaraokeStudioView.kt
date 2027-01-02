package com.midj.app.ui

import android.graphics.Paint
import android.net.Uri
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.midj.app.R
import com.midj.app.ai.ForcedAlignmentState
import com.midj.app.ai.VocalSeparationState
import com.midj.app.lyrics.VocalTunerState
import com.midj.app.ui.theme.LocalAccentColor
import com.midj.core.audio.HarmonicMatchState
import com.midj.core.audio.StemMixPreset
import com.midj.core.lyrics.KaraokeTimeline
import com.midj.core.lyrics.KaraokeTimelineState
import com.midj.core.lyrics.LrcLine
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.ParsedLyrics
import com.midj.core.lyrics.TimedWord
import java.util.Locale
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

private val StudioBg = Color(0xFF050507)
private val StudioCardBg = Color(0xFF0F1215)
private val StudioCardBorder = Color(0xFF1F2429)
private val StudioMuted = Color(0xFF9CA3AF)
private val StudioSubMuted = Color(0xFF8E959B)
private val StudioBreakColor = Color(0xFFFF5A5F)
private val StudioNearColor = Color(0xFFFFB300)

/**
 * Texto karaoke con barrido secuencial renglón por renglón usando `TextLayoutResult` (`onTextLayout`).
 * Cuando un verso se envuelve en 2 o más líneas visuales, la línea `i` solo comienza a pintarse
 * en `accentColor` cuando todas las líneas anteriores (`0..i-1`) ya llegaron al 100 %.
 */
@Composable
fun KaraokeSweepText(
    text: String,
    sweepFraction: Float,
    accentColor: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    textAlign: TextAlign = TextAlign.Center,
    modifier: Modifier = Modifier,
) {
    val progress = sweepFraction.coerceIn(0f, 1f)
    var layoutResult by remember(text, fontSize, lineHeight, textAlign) {
        mutableStateOf<TextLayoutResult?>(null)
    }

    val baseStyle = TextStyle(
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = FontWeight.Bold,
        textAlign = textAlign,
        shadow = Shadow(
            color = accentColor.copy(alpha = 0.55f),
            offset = Offset.Zero,
            blurRadius = 14f,
        ),
    )

    Box(
        modifier = modifier,
        contentAlignment = if (textAlign == TextAlign.Center) Alignment.Center else Alignment.CenterStart,
    ) {
        // Capa base: texto blanco con brillo sutil (también captura TextLayoutResult)
        Text(
            text = text,
            style = baseStyle,
            color = Color.White,
            onTextLayout = { layoutResult = it },
            modifier = Modifier.fillMaxWidth(),
        )

        // Capa iluminada en accentColor recortada independientemente renglón por renglón
        val layout = layoutResult
        if (progress > 0.002f && layout != null && layout.lineCount > 0) {
            Text(
                text = text,
                style = baseStyle,
                color = accentColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .drawWithContent {
                        val lineCount = layout.lineCount
                        val widths = FloatArray(lineCount) { i ->
                            (layout.getLineRight(i) - layout.getLineLeft(i)).coerceAtLeast(0f)
                        }
                        val fills = KaraokeTimeline.computeLineFillPx(widths, progress)
                        for (i in 0 until lineCount) {
                            val filledPx = fills[i]
                            if (filledPx <= 0.5f) continue
                            val lineLeft = layout.getLineLeft(i)
                            val lineWidth = widths[i]
                            val clipLeft = 0f
                            val clipRight = if (filledPx >= lineWidth - 0.5f) size.width else (lineLeft + filledPx)
                            val clipTop = if (i == 0) 0f else layout.getLineTop(i)
                            val clipBottom = if (i == lineCount - 1) size.height else layout.getLineBottom(i)
                            clipRect(
                                left = clipLeft,
                                top = clipTop,
                                right = clipRight,
                                bottom = clipBottom,
                            ) {
                                this@drawWithContent.drawContent()
                            }
                        }
                    },
            )
        }
    }
}

/**
 * Tinción karaoke «con vida» palabra por palabra (Pulsar v1.6, estilo Apple Music Sing):
 *  - Cuando la línea tiene [timedWords] (`<mm:ss.xx>` de CTC Forced Aligner o Enhanced LRC):
 *      • Cada palabra se tiñe exactamente entre `startMs` y `endMs`, congelándose limpiamente
 *        en pausas intermedias y deslizándose despacio en notas largas sostenidas.
 *      • La palabra cantada actualmente recibe micro-elevación fluida (`0.dp` -> `-1.5.dp`) y
 *        un halo de brillo (`Shadow` en `accentColor`) ligeramente más intenso que las palabras
 *        ya cantadas, regresando suavemente a `0.dp` al terminar.
 *  - Cuando no hay marcas por palabra, mantiene intacto el barrido secuencial renglón por renglón
 *    de [KaraokeSweepText].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LivingKaraokeSweepText(
    text: String,
    timedWords: List<TimedWord>,
    effectivePositionMs: Long,
    fallbackSweepFraction: Float,
    accentColor: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    textAlign: TextAlign = TextAlign.Center,
    modifier: Modifier = Modifier,
) {
    if (timedWords.isEmpty()) {
        KaraokeSweepText(
            text = text,
            sweepFraction = fallbackSweepFraction,
            accentColor = accentColor,
            fontSize = fontSize,
            lineHeight = lineHeight,
            textAlign = textAlign,
            modifier = modifier,
        )
        return
    }

    val horizontalArrangement = if (textAlign == TextAlign.Center) {
        Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
    } else {
        Arrangement.spacedBy(6.dp, Alignment.Start)
    }

    FlowRow(
        modifier = modifier,
        horizontalArrangement = horizontalArrangement,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        timedWords.forEachIndexed { idx, word ->
            val wordFill = KaraokeTimeline.computeWordFill(word, effectivePositionMs)
            val isActiveWord = effectivePositionMs >= word.startMs && effectivePositionMs < word.endMs
            LivingKaraokeWord(
                word = word.text,
                fillFraction = wordFill,
                isActiveWord = isActiveWord,
                accentColor = accentColor,
                fontSize = fontSize,
                lineHeight = lineHeight,
            )
        }
    }
}

@Composable
private fun LivingKaraokeWord(
    word: String,
    fillFraction: Float,
    isActiveWord: Boolean,
    accentColor: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
) {
    val liftY by animateDpAsState(
        targetValue = if (isActiveWord) (-1.5).dp else 0.dp,
        animationSpec = tween(durationMillis = 140),
        label = "word_lift",
    )
    val glowAlpha by animateFloatAsState(
        targetValue = when {
            isActiveWord -> 0.85f
            fillFraction >= 0.99f -> 0.42f
            else -> 0.18f
        },
        animationSpec = tween(durationMillis = 140),
        label = "word_glow_alpha",
    )
    val glowBlur by animateFloatAsState(
        targetValue = if (isActiveWord) 20f else 11f,
        animationSpec = tween(durationMillis = 140),
        label = "word_glow_blur",
    )

    val wordStyle = TextStyle(
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = FontWeight.Bold,
        shadow = Shadow(
            color = accentColor.copy(alpha = glowAlpha),
            offset = Offset.Zero,
            blurRadius = glowBlur,
        ),
    )

    Box(modifier = Modifier.offset(y = liftY)) {
        // Capa base blanca
        Text(
            text = word,
            style = wordStyle,
            color = Color.White,
            maxLines = 1,
        )
        // Capa iluminada en accentColor recortada exactamente al progreso de la palabra
        if (fillFraction > 0.002f) {
            Text(
                text = word,
                style = wordStyle,
                color = accentColor,
                maxLines = 1,
                modifier = Modifier.drawWithContent {
                    val clipRight = if (fillFraction >= 0.995f) size.width else size.width * fillFraction
                    clipRect(left = 0f, top = 0f, right = clipRight, bottom = size.height) {
                        this@drawWithContent.drawContent()
                    }
                },
            )
        }
    }
}

/**
 * Indicador de entrada (`• • •`) con 3 puntos de `8.dp` que se iluminan y escalan progresivamente
 * en `accentColor` antes del primer verso o en pausas instrumentales `> 4000 ms`.
 */
@Composable
fun LeadInDotsIndicator(
    progress: Float,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val p = progress.coerceIn(0f, 1f)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until 3) {
            val segStart = i / 3f
            val segEnd = (i + 1) / 3f
            val local = ((p - segStart) / (segEnd - segStart)).coerceIn(0f, 1f)
            val lit = local > 0.05f
            val scale by animateFloatAsState(
                targetValue = if (lit) 0.90f + 0.35f * local else 0.80f,
                animationSpec = tween(120),
                label = "leadDotScale$i",
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(
                        if (lit) accentColor.copy(alpha = 0.35f + 0.65f * local)
                        else Color.White.copy(alpha = 0.24f)
                    ),
            )
        }
    }
}

/** Formatea el desfase en segundos con signo, p. ej. `"+0.0 s"`, `"+0.5 s"`, `"-1.0 s"`. */
fun formatOffsetSeconds(offsetMs: Long): String {
    val sec = offsetMs / 1000.0
    val sign = if (offsetMs >= 0L) "+" else ""
    return String.format(Locale.US, "%s%.1f s", sign, sec)
}

/**
 * MODO ESTUDIO PRO (v1.3 Parte 2) — Layout de precisión en 9 bloques sobre `#050507`, sin scroll torpe.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KaraokeStudioProView(
    trackId: Long,
    title: String,
    artist: String,
    artworkUri: Uri?,
    parsed: ParsedLyrics,
    timeline: KaraokeTimelineState,
    sweepFraction: Float,
    offsetMs: Long,
    autoSyncDeltaMs: Long?,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    shuffle: Boolean,
    repeatMode: Int,
    musicVolume: Float,
    micSensitivity: Int,
    tuner: VocalTunerState,
    vocalModelReady: Boolean,
    ctcModelReady: Boolean,
    stemsReadyForTrack: Boolean,
    isStemModeActive: Boolean,
    stemVocalGain: Float,
    stemInstrumentalGain: Float,
    separationState: VocalSeparationState,
    alignmentState: ForcedAlignmentState,
    onBack: () -> Unit,
    onSwitchToReading: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenManualEdit: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onMusicVolumeChange: (Float) -> Unit,
    onMicSensitivityChange: (Int) -> Unit,
    onToggleMic: () -> Unit,
    onOpenSyncSheet: () -> Unit,
    onApplyAutoSync: (Long) -> Unit,
    onKaraokeAiAction: () -> Unit,
    onCancelSeparation: () -> Unit,
    onAlignWithAi: () -> Unit,
    onCancelAlignment: () -> Unit,
    onOpenAiLogs: () -> Unit,
    onStemVocalGainChange: (Float) -> Unit,
    onStemInstrumentalGainChange: (Float) -> Unit,
    onApplyStemMixPreset: (StemMixPreset) -> Unit,
) {
    val accent = LocalAccentColor.current
    val waveformBars = remember(trackId, durationMs) {
        KaraokeTimeline.generateWaveformBars(trackId, durationMs, barCount = 64)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // ====================================================================
        // BLOQUE 1: Barra Superior (50.dp)
        // ====================================================================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        "Volver",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Icon(
                    painter = painterResource(id = R.drawable.ic_pulsar_notification),
                    contentDescription = "Pulsar",
                    tint = accent,
                    modifier = Modifier.size(22.dp),
                )
                Column {
                    Text(
                        text = "PULSAR",
                        fontSize = 14.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                    )
                    Text(
                        text = "LIVE KARAOKE",
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        letterSpacing = 1.5.sp,
                        color = StudioSubMuted,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Pill "● EN VIVO" (resaltada con borde 1.dp accentColor cuando el micrófono está activo)
                Surface(
                    onClick = onToggleMic,
                    shape = RoundedCornerShape(12.dp),
                    color = if (tuner.isActive) accent.copy(alpha = 0.16f) else StudioCardBg,
                    border = BorderStroke(
                        1.dp,
                        if (tuner.isActive) accent else StudioCardBorder,
                    ),
                ) {
                    Text(
                        text = "● EN VIVO",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (tuner.isActive) accent else StudioSubMuted,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                // Alternar a Modo Lectura
                IconButton(onClick = onSwitchToReading, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.FormatListBulleted,
                        "Modo Lectura",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(20.dp),
                    )
                }
                // Buscar versiones en LRCLIB
                IconButton(onClick = onOpenSearch, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Filled.Search,
                        "Buscar letra",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(19.dp),
                    )
                }
                // Editar / pegar letra
                IconButton(onClick = onOpenManualEdit, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Filled.Edit,
                        "Editar letra",
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // ====================================================================
        // BLOQUE 2: Tarjeta de Canción (62.dp, #0F1215, 14.dp, borde 1.dp #1F2429)
        // ====================================================================
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = StudioCardBg,
            border = BorderStroke(1.dp, StudioCardBorder),
            modifier = Modifier
                .fillMaxWidth()
                .height(62.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Artwork(artworkUri, size = 46.dp, corner = 10.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title.ifEmpty { "Sin título" },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = artist.ifEmpty { "Artista desconocido" },
                        fontSize = 12.sp,
                        color = StudioMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                MiniFiveBarEqualizer(
                    isPlaying = isPlaying,
                    accentColor = accent,
                    modifier = Modifier.size(width = 24.dp, height = 20.dp),
                )
            }
        }

        // ====================================================================
        // BLOQUE 3: Escenario de 3 Líneas (weight(1f), centrado verticalmente)
        // ====================================================================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            if (parsed.isSynced && parsed.lines.isNotEmpty()) {
                val lines = parsed.lines
                val activeIdx = timeline.activeIndex
                val prevLine: LrcLine? = if (activeIdx > 0) lines.getOrNull(activeIdx - 1) else null
                val currLine: LrcLine? = if (activeIdx >= 0) lines.getOrNull(activeIdx) else null
                val nextLine: LrcLine? = if (activeIdx >= 0) lines.getOrNull(activeIdx + 1) else lines.firstOrNull()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
                ) {
                    // Línea anterior (14.sp, blanco 38%, clickable seek)
                    Text(
                        text = prevLine?.text?.ifBlank { "♪" } ?: "",
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        color = Color.White.copy(alpha = 0.38f),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = prevLine != null) {
                                prevLine?.let { onSeekTo((it.timeMs - offsetMs).coerceAtLeast(0L)) }
                            }
                            .padding(vertical = 2.dp),
                    )

                    // Línea activa (22.sp Bold, brillo + barrido horizontal o • • • en silencios > 4000 ms)
                    if (timeline.showLeadInDots || currLine == null || currLine.text.isBlank()) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LeadInDotsIndicator(
                                progress = timeline.leadInProgress,
                                accentColor = accent,
                            )
                            if (activeIdx < 0) {
                                Text(
                                    text = "Prepárate…",
                                    fontSize = 13.sp,
                                    color = StudioMuted,
                                )
                            }
                        }
                    } else {
                        val lineEndMs = (nextLine?.timeMs ?: maxOf(durationMs, currLine.timeMs + 4_000L))
                            .coerceAtLeast(currLine.timeMs + 200L)
                        val timedWords = remember(currLine, lineEndMs) {
                            currLine.resolveTimedWords(lineEndMs)
                        }
                        LivingKaraokeSweepText(
                            text = currLine.text,
                            timedWords = timedWords,
                            effectivePositionMs = timeline.effectivePositionMs,
                            fallbackSweepFraction = sweepFraction,
                            accentColor = accent,
                            fontSize = 23.sp,
                            lineHeight = 30.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // Línea siguiente (14.sp, blanco 38%, clickable seek)
                    Text(
                        text = nextLine?.text?.ifBlank { "♪" } ?: "",
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        color = Color.White.copy(alpha = 0.38f),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = nextLine != null) {
                                nextLine?.let { onSeekTo((it.timeMs - offsetMs).coerceAtLeast(0L)) }
                            }
                            .padding(vertical = 2.dp),
                    )
                }
            } else {
                // Respaldo limpio para letras en texto plano (sin marcas de tiempo)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = parsed.plainText.ifBlank { "Sin letra sincronizada para esta pista." },
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        color = Color.White.copy(alpha = 0.85f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // ====================================================================
        // BLOQUE 4: Barra "FRASE ACTUAL" (~42.dp)
        // ====================================================================
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "FRASE ACTUAL",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = accent,
            )
            PhraseProgressBar(
                fraction = timeline.phraseFraction,
                accentColor = accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(7.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val elapsedSec = timeline.phraseElapsedMs / 1000.0
                val remainSec = timeline.phraseRemainingMs / 1000.0
                Text(
                    text = String.format(Locale.US, "%.1f s transcurridos", elapsedSec),
                    style = TextStyle(
                        fontSize = 11.sp,
                        color = StudioMuted,
                        fontFeatureSettings = "tnum",
                    ),
                )
                Text(
                    text = String.format(Locale.US, "%.1f s restantes", remainSec),
                    style = TextStyle(
                        fontSize = 11.sp,
                        color = StudioMuted,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }

        // ====================================================================
        // BLOQUE 5: Contadores y Botón Central (66.dp, 3 columnas con divisores #1F2429)
        // ====================================================================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(66.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Izquierda: SIGUIENTE ENTRADA
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "SIGUIENTE ENTRADA:",
                    fontSize = 9.sp,
                    color = StudioMuted,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = LrcParser.formatTimestamp(timeline.nextEntryInMs),
                    style = TextStyle(
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }

            Box(Modifier.width(1.dp).height(42.dp).background(StudioCardBorder))

            // Centro (76.dp): Botón 50.dp con anillo circular de progreso de frase (3.dp)
            Box(
                modifier = Modifier
                    .width(76.dp)
                    .fillMaxHeight(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onTogglePlay),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                        val pad = 2.dp.toPx()
                        val sz = Size(size.width - pad * 2, size.height - pad * 2)
                        drawArc(
                            color = Color(0xFF1B2025),
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(pad, pad),
                            size = sz,
                            style = stroke,
                        )
                        drawArc(
                            color = accent,
                            startAngle = -90f,
                            sweepAngle = 360f * timeline.phraseFraction.coerceIn(0f, 1f),
                            useCenter = false,
                            topLeft = Offset(pad, pad),
                            size = sz,
                            style = stroke,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(StudioCardBg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Pausa" else "Reproducir",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }

            Box(Modifier.width(1.dp).height(42.dp).background(StudioCardBorder))

            // Derecha: PAUSA VOCAL
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "PAUSA VOCAL",
                    fontSize = 9.sp,
                    color = StudioMuted,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = LrcParser.formatTimestamp(timeline.vocalPauseMs),
                    style = TextStyle(
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = accent,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }

        // ====================================================================
        // BLOQUE 6: Línea de Tiempo con Onda de Audio (58.dp)
        // ====================================================================
        WaveformSeekTimeline(
            bars = waveformBars,
            positionMs = positionMs,
            durationMs = durationMs,
            pauseMarkersMs = timeline.pauseMarkersMs,
            accentColor = accent,
            onSeekTo = onSeekTo,
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
        )

        // ====================================================================
        // BLOQUE 7: Mezclador Rápido + Modo Karaoke (IA) y deslizador VOZ ORIGINAL
        // ====================================================================
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val separatingThisTrack = separationState.running && separationState.songId == trackId
            val separatingOther = separationState.running && separationState.songId != trackId
            val aligningThisTrack = alignmentState.running && alignmentState.songId == trackId
            val aligningOther = alignmentState.running && alignmentState.songId != trackId

            // Fila compacta de Modo Karaoke (IA) / Preparar pista / Sincronizar con IA / Progreso
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (separatingThisTrack || aligningThisTrack) {
                    val activeProgress = if (separatingThisTrack) separationState.progress else alignmentState.progress
                    val activeLabel = if (separatingThisTrack) {
                        separationState.stageLabel.ifBlank {
                            "Preparando pista ${(activeProgress * 100f).roundToInt()} %"
                        }
                    } else {
                        alignmentState.stageLabel.ifBlank {
                            "Sincronizando palabra por palabra ${(activeProgress * 100f).roundToInt()} %"
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = StudioCardBg,
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Filled.AutoAwesome, null, tint = accent, modifier = Modifier.size(14.dp))
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = activeLabel,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                LinearProgressIndicator(
                                    progress = { activeProgress.coerceIn(0f, 1f) },
                                    color = accent,
                                    trackColor = Color(0xFF1F2429),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                )
                            }
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Cancelar proceso IA",
                                tint = StudioMuted,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        if (separatingThisTrack) onCancelSeparation() else onCancelAlignment()
                                    },
                            )
                        }
                    }
                } else {
                    val pillText = when {
                        isStemModeActive -> "Karaoke IA · Activo"
                        stemsReadyForTrack -> "Karaoke IA · Listo"
                        !vocalModelReady -> "Modo Karaoke (IA)"
                        separatingOther -> "Separando otra…"
                        else -> "Preparar pista (IA)"
                    }
                    Surface(
                        onClick = { if (!separatingOther) onKaraokeAiAction() },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isStemModeActive) accent.copy(alpha = 0.18f) else StudioCardBg,
                        border = BorderStroke(
                            1.dp,
                            if (isStemModeActive) accent else if (stemsReadyForTrack) accent.copy(alpha = 0.55f) else StudioCardBorder,
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = if (isStemModeActive || stemsReadyForTrack) accent else StudioMuted,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = pillText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isStemModeActive) accent else Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = when {
                                    isStemModeActive -> "Original"
                                    stemsReadyForTrack -> "Activar"
                                    !vocalModelReady -> "Ajustes"
                                    else -> "Offline"
                                },
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isStemModeActive || !vocalModelReady || stemsReadyForTrack) accent else StudioMuted,
                            )
                        }
                    }

                    // Botón «Sincronizar con IA» (CTC palabra por palabra sobre vocals.wav)
                    if (stemsReadyForTrack) {
                        Surface(
                            onClick = { if (!aligningOther) onAlignWithAi() },
                            shape = RoundedCornerShape(10.dp),
                            color = StudioCardBg,
                            border = BorderStroke(
                                1.dp,
                                if (ctcModelReady) accent.copy(alpha = 0.55f) else StudioCardBorder,
                            ),
                        ) {
                            Text(
                                text = if (ctcModelReady) "Sincronizar con IA" else "CTC · Ajustes",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (ctcModelReady) accent else StudioMuted,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            )
                        }
                    }
                }

                // Botón discreto «>_ Logs IA» (visible en reposo y durante ejecución en vivo)
                Surface(
                    onClick = onOpenAiLogs,
                    shape = RoundedCornerShape(10.dp),
                    color = StudioCardBg,
                    border = BorderStroke(
                        1.dp,
                        if (separatingThisTrack || aligningThisTrack) accent.copy(alpha = 0.65f) else StudioCardBorder,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = ">_",
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = accent,
                        )
                        if (!stemsReadyForTrack && !separatingThisTrack && !aligningThisTrack) {
                            Text(
                                text = "Logs IA",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = StudioMuted,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            val aiError = when {
                separationState.errorMessage != null && separationState.songId == trackId && !separationState.running ->
                    separationState.errorMessage
                alignmentState.errorMessage != null && alignmentState.songId == trackId && !alignmentState.running ->
                    alignmentState.errorMessage
                else -> null
            }
            if (aiError != null) {
                Text(
                    text = aiError,
                    fontSize = 10.sp,
                    color = StudioBreakColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Cuando los stems estén listos: 4 presets rápidos + deslizadores independientes VOZ ORIGINAL y MÚSICA / INSTRUMENTAL
            if (stemsReadyForTrack) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    StemMixPreset.entries.forEach { preset ->
                        val active = isStemModeActive && preset.matches(stemVocalGain, stemInstrumentalGain)
                        Surface(
                            onClick = { onApplyStemMixPreset(preset) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) accent.copy(alpha = 0.18f) else StudioCardBg,
                            border = BorderStroke(
                                1.dp,
                                if (active) accent else StudioCardBorder,
                            ),
                        ) {
                            Text(
                                text = preset.labelEs,
                                fontSize = 10.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (active) accent else Color.White.copy(alpha = 0.86f),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                CompactMixerRow(
                    icon = Icons.Filled.RecordVoiceOver,
                    label = "VOZ ORIGINAL",
                    value = stemVocalGain,
                    accentColor = accent,
                    onValueChange = onStemVocalGainChange,
                )
                CompactMixerRow(
                    icon = Icons.Filled.MusicNote,
                    label = "MÚSICA / INSTRUMENTAL",
                    value = stemInstrumentalGain,
                    accentColor = accent,
                    onValueChange = onStemInstrumentalGainChange,
                )
            } else {
                CompactMixerRow(
                    icon = Icons.Filled.MusicNote,
                    label = "MÚSICA",
                    value = musicVolume,
                    accentColor = accent,
                    onValueChange = onMusicVolumeChange,
                )
            }

            CompactMixerRow(
                icon = Icons.Filled.Mic,
                label = "SENSIBILIDAD",
                value = micSensitivity / 100f,
                accentColor = accent,
                onValueChange = { frac -> onMicSensitivityChange((frac * 100f).roundToInt()) },
            )
        }

        // ====================================================================
        // BLOQUE 8: Panel de Afinador Vocal en Vivo (78.dp, #0F1215, 14.dp, borde #1F2429)
        // ====================================================================
        VocalTunerPanel(
            tuner = tuner,
            offsetMs = offsetMs,
            autoSyncDeltaMs = autoSyncDeltaMs,
            accentColor = accent,
            onToggleMic = onToggleMic,
            onOpenSyncSheet = onOpenSyncSheet,
            onApplyAutoSync = onApplyAutoSync,
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp),
        )

        // ====================================================================
        // BLOQUE 9: Barra de Transporte Inferior (58.dp, 5 controles)
        // ====================================================================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val repeatIcon = if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat
            val repeatActive = repeatMode != Player.REPEAT_MODE_OFF
            IconButton(onClick = onCycleRepeat, modifier = Modifier.size(44.dp)) {
                Icon(
                    repeatIcon,
                    "Repetir",
                    tint = if (repeatActive) accent else StudioMuted,
                    modifier = Modifier.size(22.dp),
                )
            }
            IconButton(onClick = onPrev, modifier = Modifier.size(46.dp)) {
                Icon(Icons.Filled.SkipPrevious, "Anterior", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            // Botón principal 50.dp con borde 2.dp accentColor y halo suave
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(accent.copy(alpha = 0.30f), Color.Transparent)
                        )
                    )
                    .clickable(onClick = onTogglePlay),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .background(StudioCardBg)
                        .border(2.dp, accent, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (isPlaying) "Pausa" else "Reproducir",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            IconButton(onClick = onNext, modifier = Modifier.size(46.dp)) {
                Icon(Icons.Filled.SkipNext, "Siguiente", tint = Color.White, modifier = Modifier.size(30.dp))
            }
            IconButton(onClick = onToggleShuffle, modifier = Modifier.size(44.dp)) {
                Icon(
                    Icons.Filled.Shuffle,
                    "Aleatorio",
                    tint = if (shuffle) accent else StudioMuted,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun MiniFiveBarEqualizer(
    isPlaying: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "miniEq")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "miniEqPhase",
    )
    Canvas(modifier = modifier) {
        val count = 5
        val gap = 2.dp.toPx()
        val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1.5f)
        val freqs = floatArrayOf(1f, 1.5f, 2f, 1.3f, 1.8f)
        val offsets = floatArrayOf(0f, 1.1f, 2.3f, 0.7f, 3.1f)
        for (i in 0 until count) {
            val hFrac = if (isPlaying) {
                (0.28f + 0.68f * ((sin(phase * freqs[i] + offsets[i]) + 1f) / 2f)).coerceIn(0.2f, 1f)
            } else {
                0.22f
            }
            val barH = size.height * hFrac
            drawRoundRect(
                color = accentColor,
                topLeft = Offset(i * (barW + gap), size.height - barH),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f),
            )
        }
    }
}

@Composable
private fun PhraseProgressBar(
    fraction: Float,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val f = fraction.coerceIn(0f, 1f)
    Canvas(modifier = modifier) {
        val r = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        drawRoundRect(
            color = Color(0xFF1B2025),
            size = size,
            cornerRadius = r,
        )
        val fillW = (size.width * f).coerceAtLeast(if (f > 0.01f) 4.dp.toPx() else 0f)
        if (fillW > 0f) {
            // Halo sutil detrás de la barra activa
            drawRoundRect(
                color = accentColor.copy(alpha = 0.28f),
                topLeft = Offset(0f, -1.5.dp.toPx()),
                size = Size(fillW, size.height + 3.dp.toPx()),
                cornerRadius = CornerRadius(5.dp.toPx(), 5.dp.toPx()),
            )
            drawRoundRect(
                color = accentColor,
                size = Size(fillW, size.height),
                cornerRadius = r,
            )
        }
    }
}

@Composable
private fun WaveformSeekTimeline(
    bars: FloatArray,
    positionMs: Long,
    durationMs: Long,
    pauseMarkersMs: List<Long>,
    accentColor: Color,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dur = durationMs.coerceAtLeast(1L)
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var widthPx by remember { mutableFloatStateOf(1f) }

    val progress = if (dragging) dragFraction else (positionMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    val displayPosMs = if (dragging) (dragFraction * dur).toLong() else positionMs

    val pauseLabelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#9CA3AF")
            textAlign = Paint.Align.CENTER
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(dur) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / widthPx).coerceIn(0f, 1f)
                        onSeekTo((frac * dur).toLong())
                    }
                }
                .pointerInput(dur) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            dragFraction = (offset.x / widthPx).coerceIn(0f, 1f)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            dragFraction = (change.position.x / widthPx).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            dragging = false
                            onSeekTo((dragFraction * dur).toLong())
                        },
                        onDragCancel = { dragging = false },
                    )
                },
        ) {
            val topLabelSpace = 10.dp.toPx()
            val waveTop = topLabelSpace + 2.dp.toPx()
            val waveH = (size.height - waveTop - 4.dp.toPx()).coerceAtLeast(8f)
            val centerY = waveTop + waveH / 2f

            // Marcadores verticales finos con mini-etiqueta "Pausa" (> 6000 ms)
            pauseLabelPaint.textSize = 8.sp.toPx()
            var lastLabelX = -100f
            for (pm in pauseMarkersMs) {
                val frac = (pm.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
                val x = frac * size.width
                drawLine(
                    color = Color.White.copy(alpha = 0.25f),
                    start = Offset(x, waveTop - 2.dp.toPx()),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
                if (x - lastLabelX > 36.dp.toPx() && x > 18.dp.toPx() && x < size.width - 18.dp.toPx()) {
                    drawContext.canvas.nativeCanvas.drawText("Pausa", x, topLabelSpace - 1.dp.toPx(), pauseLabelPaint)
                    lastLabelX = x
                }
            }

            // 64 barras verticales de onda
            val count = bars.size.coerceAtLeast(1)
            val gap = 2.dp.toPx()
            val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(1.5f)
            val playX = progress * size.width

            for (i in 0 until count) {
                val x = i * (barW + gap)
                val h = waveH * bars[i]
                val played = (x + barW * 0.5f) <= playX
                drawRoundRect(
                    color = if (played) accentColor else Color(0xFF2A3138),
                    topLeft = Offset(x, centerY - h / 2f),
                    size = Size(barW, h),
                    cornerRadius = CornerRadius(barW / 2f, barW / 2f),
                )
            }

            // Thumb circular arrastrable (13.dp blanco con borde 2.dp accentColor)
            val thumbRadius = 6.5.dp.toPx()
            val clampedX = playX.coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius))
            drawCircle(
                color = accentColor.copy(alpha = 0.30f),
                radius = thumbRadius + 3.dp.toPx(),
                center = Offset(clampedX, centerY),
            )
            drawCircle(
                color = Color.White,
                radius = thumbRadius,
                center = Offset(clampedX, centerY),
            )
            drawCircle(
                color = accentColor,
                radius = thumbRadius,
                center = Offset(clampedX, centerY),
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        // Tiempo debajo a la izquierda: mm:ss / mm:ss
        Text(
            text = "${LrcParser.formatTimestamp(displayPosMs)} / ${LrcParser.formatTimestamp(durationMs)}",
            style = TextStyle(
                fontSize = 11.sp,
                color = StudioMuted,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

@Composable
private fun CompactMixerRow(
    icon: ImageVector,
    label: String,
    value: Float,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
) {
    val clamped = value.coerceIn(0f, 1f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = StudioMuted, modifier = Modifier.size(15.dp))
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White.copy(alpha = 0.88f),
            letterSpacing = 0.3.sp,
            modifier = Modifier.width(118.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        SlimAccentSlider(
            value = clamped,
            accentColor = accentColor,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "${(clamped * 100f).roundToInt()}%",
            style = TextStyle(
                fontSize = 11.sp,
                color = StudioMuted,
                fontFeatureSettings = "tnum",
                textAlign = TextAlign.End,
            ),
            modifier = Modifier.width(34.dp),
        )
    }
}

/** Slider minimalista (pista 4.dp, thumb 14.dp en accentColor) sin padding vertical desperdiciado. */
@Composable
private fun SlimAccentSlider(
    value: Float,
    accentColor: Color,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val clamped = value.coerceIn(0f, 1f)
    Canvas(
        modifier = modifier
            .height(24.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    onValueChange((offset.x / widthPx).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    onValueChange((change.position.x / widthPx).coerceIn(0f, 1f))
                }
            },
    ) {
        val trackH = 4.dp.toPx()
        val thumbR = 7.dp.toPx()
        val cy = size.height / 2f
        val left = thumbR
        val right = (size.width - thumbR).coerceAtLeast(left + 1f)
        val fillX = left + (right - left) * clamped

        drawRoundRect(
            color = Color(0xFF1F252C),
            topLeft = Offset(left, cy - trackH / 2f),
            size = Size(right - left, trackH),
            cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
        )
        drawRoundRect(
            color = accentColor,
            topLeft = Offset(left, cy - trackH / 2f),
            size = Size((fillX - left).coerceAtLeast(0f), trackH),
            cornerRadius = CornerRadius(trackH / 2f, trackH / 2f),
        )
        drawCircle(
            color = accentColor,
            radius = thumbR,
            center = Offset(fillX, cy),
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.85f),
            radius = thumbR * 0.42f,
            center = Offset(fillX, cy),
        )
    }
}

@Composable
private fun VocalTunerPanel(
    tuner: VocalTunerState,
    offsetMs: Long,
    autoSyncDeltaMs: Long?,
    accentColor: Color,
    onToggleMic: () -> Unit,
    onOpenSyncSheet: () -> Unit,
    onApplyAutoSync: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = StudioCardBg,
        border = BorderStroke(1.dp, StudioCardBorder),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Izquierda (weight 1.25f): Mini gráfica de línea (~3s) con marcadores de quiebre + "TONO: G3" + insignia "Quiebre"
            Column(
                modifier = Modifier
                    .weight(1.25f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                PitchHistoryMiniGraph(
                    history = tuner.pitchHistory,
                    breakHistory = tuner.breakHistory,
                    accentColor = accentColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "TONO: ${tuner.noteName ?: "--"}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (tuner.noteName != null) Color.White else StudioMuted,
                        maxLines = 1,
                    )
                    if (tuner.vocalBreakBadgeActive) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(StudioBreakColor.copy(alpha = 0.22f))
                                .border(0.75.dp, StudioBreakColor, RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = "Quiebre",
                                fontSize = 8.sp,
                                lineHeight = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = StudioBreakColor,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Centro-izquierda (weight 0.85f): AFINACIÓN armónica real + estado discreto ("En tono" / "Ajustar")
            Column(
                modifier = Modifier.weight(0.85f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text("AFINACIÓN", fontSize = 9.sp, color = StudioMuted, maxLines = 1)
                val accColor = when (tuner.matchState) {
                    HarmonicMatchState.EN_TONO -> accentColor
                    HarmonicMatchState.CERCA -> StudioNearColor
                    HarmonicMatchState.DESAFINADO -> StudioBreakColor
                    HarmonicMatchState.SILENCIO -> accentColor
                }
                Text(
                    text = tuner.tuningAccuracyPercent?.let { "$it%" } ?: "--",
                    style = TextStyle(
                        fontSize = 17.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = accColor,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                )
                val statusLabel = when (tuner.matchState) {
                    HarmonicMatchState.EN_TONO -> "En tono"
                    HarmonicMatchState.CERCA, HarmonicMatchState.DESAFINADO -> "Ajustar"
                    HarmonicMatchState.SILENCIO -> ""
                }
                if (statusLabel.isNotEmpty()) {
                    Text(
                        text = statusLabel,
                        fontSize = 8.sp,
                        lineHeight = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accColor.copy(alpha = 0.90f),
                        maxLines = 1,
                    )
                }
            }

            // Centro-derecha (weight 0.85f): SINCRONÍA (tocar abre panel rápido + Tap-to-Sync sin pausar música)
            Box(
                modifier = Modifier
                    .weight(0.85f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenSyncSheet)
                    .padding(vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                ) {
                    Text("SINCRONÍA", fontSize = 9.sp, color = StudioMuted, maxLines = 1)
                    Text(
                        text = formatOffsetSeconds(offsetMs),
                        style = TextStyle(
                            fontSize = 15.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (offsetMs != 0L) accentColor else Color.White,
                            fontFeatureSettings = "tnum",
                        ),
                        maxLines = 1,
                    )
                    if (autoSyncDeltaMs != null) {
                        val compactAuto = formatOffsetSeconds(autoSyncDeltaMs).replace(" ", "")
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(accentColor.copy(alpha = 0.18f))
                                .border(0.75.dp, accentColor.copy(alpha = 0.75f), RoundedCornerShape(6.dp))
                                .clickable { onApplyAutoSync(autoSyncDeltaMs) }
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = "Auto: $compactAuto",
                                fontSize = 8.sp,
                                lineHeight = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = accentColor,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Derecha: VU meter vertical 8 segmentos (10.dp) + botón Mic circular (38.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VerticalEightSegmentVuMeter(
                    rms = if (tuner.isActive) tuner.rms else 0f,
                    accentColor = accentColor,
                    modifier = Modifier.size(width = 10.dp, height = 52.dp),
                )
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(if (tuner.isActive) accentColor.copy(alpha = 0.18f) else Color(0xFF171B20))
                        .border(
                            width = 1.5.dp,
                            color = if (tuner.isActive) accentColor else StudioCardBorder,
                            shape = CircleShape,
                        )
                        .clickable(onClick = onToggleMic),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (tuner.isActive) Icons.Filled.Mic else Icons.Filled.MicOff,
                        contentDescription = if (tuner.isActive) "Apagar micrófono" else "Activar afinador vocal",
                        tint = if (tuner.isActive) accentColor else StudioMuted,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun PitchHistoryMiniGraph(
    history: List<Float?>,
    breakHistory: List<Boolean>,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        // Cuadrícula tenue (#1D2328)
        val gridColor = Color(0xFF1D2328)
        val rows = 3
        for (r in 1..rows) {
            val y = size.height * r / (rows + 1)
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        }
        val cols = 4
        for (c in 1..cols) {
            val x = size.width * c / (cols + 1)
            drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        }

        if (history.size < 2) return@Canvas
        val valid = history.filterNotNull()
        if (valid.isEmpty()) return@Canvas

        // Rango vertical dinámico centrado en la voz del usuario (mínimo 12 semitonos de ventana)
        val avg = valid.average().toFloat()
        val minMidi = minOf(valid.min(), avg - 6f)
        val maxMidi = maxOf(valid.max(), avg + 6f)
        val span = (maxMidi - minMidi).coerceAtLeast(8f)

        val stepX = size.width / (history.size - 1).coerceAtLeast(1)
        val path = Path()
        var started = false
        for (i in history.indices) {
            val m = history[i]
            if (m == null) {
                started = false
                continue
            }
            val x = i * stepX
            val normY = ((m - minMidi) / span).coerceIn(0f, 1f)
            val y = size.height - normY * (size.height - 4f) - 2f
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
        drawPath(
            path = path,
            color = accentColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )

        // Marcadores de quiebre vocal ("Gallo") en color coral/rojo (#FF5A5F)
        val dotRadius = 3.2.dp.toPx()
        val haloRadius = 5.5.dp.toPx()
        for (i in history.indices) {
            if (breakHistory.getOrNull(i) != true) continue
            val m = history[i] ?: continue
            val x = i * stepX
            val normY = ((m - minMidi) / span).coerceIn(0f, 1f)
            val y = size.height - normY * (size.height - 4f) - 2f
            drawLine(
                color = StudioBreakColor.copy(alpha = 0.65f),
                start = Offset(x, (y - 6.dp.toPx()).coerceAtLeast(1f)),
                end = Offset(x, (y + 6.dp.toPx()).coerceAtMost(size.height - 1f)),
                strokeWidth = 1.5.dp.toPx(),
            )
            drawCircle(
                color = StudioBreakColor.copy(alpha = 0.30f),
                radius = haloRadius,
                center = Offset(x, y),
            )
            drawCircle(
                color = StudioBreakColor,
                radius = dotRadius,
                center = Offset(x, y),
            )
        }
    }
}

@Composable
private fun VerticalEightSegmentVuMeter(
    rms: Float,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val level = rms.coerceIn(0f, 1f)
    Canvas(modifier = modifier) {
        val segments = 8
        val gap = 2.dp.toPx()
        val segH = ((size.height - gap * (segments - 1)) / segments).coerceAtLeast(2f)
        val lit = (level * segments).roundToInt().coerceIn(0, segments)
        val cr = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        for (s in 0 until segments) {
            val y = size.height - (s + 1) * segH - s * gap
            val isLit = s < lit
            drawRoundRect(
                color = if (isLit) accentColor else Color(0xFF1D2328),
                topLeft = Offset(0f, y),
                size = Size(size.width, segH),
                cornerRadius = cr,
            )
        }
    }
}
