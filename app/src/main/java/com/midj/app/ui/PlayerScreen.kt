package com.midj.app.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.midj.app.data.CoverStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Reproductor grande (v1.1):
 *  - 3 estilos de carátula configurables: AMOLED Puro, Resplandor ambiental y Vinilo / Borde elevado.
 *  - Visualizador clásico de 24 barras en tiempo real (AudioProcessor de Media3, sin micrófono, Bluetooth OK)
 *    con interruptor directo de 1 toque.
 *  - Acceso rápido a «Ecualizador y DSP» y «Cola».
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    vm: MainViewModel,
    onBack: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenEq: () -> Unit,
    onOpenLyrics: () -> Unit,
) {
    val s = LocalAppStrings.current
    val player = vm.player
    val state by player.state.collectAsState()
    val appearance by vm.appearance.collectAsState()
    val bars by vm.visualizerBars.collectAsState()
    val context = LocalContext.current

    var position by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }

    LaunchedEffect(state.isPlaying, state.currentIndex) {
        while (true) {
            if (!dragging) position = player.positionMs
            delay(500)
        }
    }

    // Extraer color ambiental suave solo si el usuario eligió «Resplandor ambiental».
    val defaultGlow = MaterialTheme.colorScheme.primary
    var ambientColor by remember { mutableStateOf(defaultGlow) }
    LaunchedEffect(state.artworkUri, appearance.coverStyle) {
        val artUri = state.artworkUri
        if (appearance.coverStyle == CoverStyle.AMBIENT_GLOW && artUri != null) {
            ambientColor = extractAmbientColor(context, artUri) ?: defaultGlow
        } else {
            ambientColor = defaultGlow
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Fondo de resplandor ambiental sutil detrás del álbum si está seleccionado
        if (appearance.coverStyle == CoverStyle.AMBIENT_GLOW) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            ambientColor.copy(alpha = 0.42f),
                            ambientColor.copy(alpha = 0.14f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width / 2f, size.height * 0.30f),
                        radius = size.width * 0.85f,
                    )
                )
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            TopAppBar(
                title = { Text(s.nowPlaying) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Filled.KeyboardArrowDown, s.back)
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenLyrics,
                        enabled = state.hasMedia,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            MiDjIcons.Lyrics,
                            "Letras",
                            tint = if (state.hasMedia) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { vm.setVisualizerEnabled(!appearance.visualizerEnabled) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            Icons.Filled.GraphicEq,
                            if (appearance.visualizerEnabled) s.visualizerOn else s.visualizerOff,
                            tint = if (appearance.visualizerEnabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                // Carátula con estilo configurable
                StyledPlayerArtwork(
                    artworkUri = state.artworkUri,
                    style = appearance.coverStyle,
                    ambientColor = ambientColor,
                )

                // Visualizador clásico de barras en tiempo real debajo de la carátula
                if (appearance.visualizerEnabled) {
                    ClassicBarVisualizer(
                        bars = if (state.isPlaying) bars else FloatArray(bars.size),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .padding(horizontal = 4.dp),
                    )
                }

                // Metadatos
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        state.title.ifEmpty { s.nothingPlaying },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        state.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (state.album.isNotEmpty()) {
                        Text(
                            state.album,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Barra de progreso
                Column(Modifier.fillMaxWidth()) {
                    val dur = state.durationMs.coerceAtLeast(1L)
                    Slider(
                        value = position.coerceIn(0L, dur).toFloat(),
                        onValueChange = { dragging = true; position = it.toLong() },
                        onValueChangeFinished = { dragging = false; player.seekTo(position) },
                        valueRange = 0f..dur.toFloat(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            formatMs(position),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            formatMs(state.durationMs),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // Controles de transporte grandes
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = player::toggleShuffle, modifier = Modifier.size(52.dp)) {
                        Icon(
                            Icons.Filled.Shuffle, s.shuffle,
                            tint = if (state.shuffle) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    IconButton(onClick = player::previous, modifier = Modifier.size(60.dp)) {
                        Icon(Icons.Filled.SkipPrevious, null, modifier = Modifier.size(42.dp))
                    }
                    FilledIconButton(
                        onClick = player::togglePlay,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                        modifier = Modifier.size(74.dp),
                    ) {
                        Icon(
                            if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            null,
                            modifier = Modifier.size(42.dp),
                        )
                    }
                    IconButton(onClick = player::next, modifier = Modifier.size(60.dp)) {
                        Icon(Icons.Filled.SkipNext, null, modifier = Modifier.size(42.dp))
                    }
                    IconButton(onClick = player::cycleRepeat, modifier = Modifier.size(52.dp)) {
                        val icon = if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat
                        val tint = if (state.repeatMode == Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.primary
                        Icon(icon, null, tint = tint, modifier = Modifier.size(26.dp))
                    }
                }

                // Cola + Letras + Ecualizador y DSP
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ActionPillButton(
                        text = "Cola (${state.queue.size})",
                        icon = Icons.AutoMirrored.Filled.QueueMusic,
                        onClick = onOpenQueue,
                        modifier = Modifier.weight(1f),
                    )
                    ActionPillButton(
                        text = "Letras",
                        icon = MiDjIcons.Lyrics,
                        active = state.hasMedia,
                        onClick = { if (state.hasMedia) onOpenLyrics() },
                        modifier = Modifier.weight(0.95f),
                    )
                    ActionPillButton(
                        text = "DSP",
                        icon = MiDjIcons.DspSliders,
                        onClick = onOpenEq,
                        modifier = Modifier.weight(0.85f),
                    )
                }
            }
        }
    }
}

@Composable
private fun StyledPlayerArtwork(
    artworkUri: android.net.Uri?,
    style: CoverStyle,
    ambientColor: Color,
) {
    when (style) {
        CoverStyle.AMOLED_PURE -> {
            Artwork(artworkUri, 248.dp, corner = 16.dp)
        }
        CoverStyle.AMBIENT_GLOW -> {
            Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(278.dp)) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                ambientColor.copy(alpha = 0.55f),
                                ambientColor.copy(alpha = 0.16f),
                                Color.Transparent,
                            ),
                        ),
                        radius = size.minDimension / 2f,
                    )
                }
                Artwork(artworkUri, 244.dp, corner = 18.dp)
            }
        }
        CoverStyle.VINYL_FRAME -> {
            // Estilo vinilo / borde elevado limpio y elegante
            Box(
                modifier = Modifier
                    .size(262.dp)
                    .shadow(16.dp, RoundedCornerShape(22.dp))
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF282C38), Color(0xFF12141B), Color(0xFF2A2F3D)),
                        )
                    )
                    .border(
                        width = 1.5.dp,
                        brush = Brush.linearGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                                MaterialTheme.colorScheme.outline,
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f),
                            ),
                        ),
                        shape = RoundedCornerShape(22.dp),
                    )
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Artwork(artworkUri, 240.dp, corner = 14.dp)
            }
        }
    }
}

/** Visualizador clásico de barras segmentadas en tiempo real (sin permiso de micrófono). */
@Composable
private fun ClassicBarVisualizer(
    bars: FloatArray,
    modifier: Modifier = Modifier,
) {
    val lowColor = MaterialTheme.colorScheme.primary
    val midColor = MaterialTheme.colorScheme.secondary
    val peakColor = MaterialTheme.colorScheme.tertiary
    val dimBg = MaterialTheme.colorScheme.surfaceContainer

    Canvas(modifier = modifier) {
        val count = bars.size.coerceAtLeast(1)
        val gap = 4.dp.toPx()
        val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val segments = 10
        val segGap = 2.dp.toPx()
        val segH = ((size.height - segGap * (segments - 1)) / segments).coerceAtLeast(1.5f)
        val radius = CornerRadius(2.dp.toPx(), 2.dp.toPx())

        for (i in 0 until count) {
            val level = bars[i].coerceIn(0f, 1f)
            val litSegments = (level * segments).toInt().coerceIn(0, segments)
            val x = i * (barWidth + gap)

            for (seg in 0 until segments) {
                val y = size.height - (seg + 1) * segH - seg * segGap
                val isLit = seg < litSegments || (seg == 0 && level > 0.02f)
                val color = if (!isLit) {
                    dimBg.copy(alpha = 0.55f)
                } else when {
                    seg >= segments - 2 -> peakColor
                    seg >= segments / 2 -> midColor
                    else -> lowColor
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, segH),
                    cornerRadius = radius,
                )
            }
        }
    }
}

/** Extrae un color vibrante dominante de la carátula sin dependencias externas (escalado a 24x24px en IO). */
internal suspend fun extractAmbientColor(
    context: android.content.Context,
    uri: android.net.Uri,
): Color? = withContext(Dispatchers.IO) {
    runCatching {
        val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
        val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        } ?: return@runCatching null
        try {
            val w = bmp.width.coerceAtLeast(1)
            val h = bmp.height.coerceAtLeast(1)
            val stepX = (w / 12).coerceAtLeast(1)
            val stepY = (h / 12).coerceAtLeast(1)
            var rSum = 0L
            var gSum = 0L
            var bSum = 0L
            var weightSum = 0L
            var y = 0
            while (y < h) {
                var x = 0
                while (x < w) {
                    val px = bmp.getPixel(x, y)
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    val maxC = maxOf(r, g, b)
                    val minC = minOf(r, g, b)
                    val sat = maxC - minC
                    // Favorece colores vivos (evita negro o blanco plano)
                    val wgt = if (maxC in 35..235) (1 + sat / 16).toLong() else 1L
                    rSum += r * wgt
                    gSum += g * wgt
                    bSum += b * wgt
                    weightSum += wgt
                    x += stepX
                }
                y += stepY
            }
            if (weightSum <= 0L) return@runCatching null
            val r = (rSum / weightSum).toInt().coerceIn(40, 235)
            val g = (gSum / weightSum).toInt().coerceIn(40, 235)
            val b = (bSum / weightSum).toInt().coerceIn(40, 235)
            Color(r, g, b)
        } finally {
            bmp.recycle()
        }
    }.getOrNull()
}
