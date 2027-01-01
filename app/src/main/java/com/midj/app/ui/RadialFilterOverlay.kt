package com.midj.app.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.midj.core.Taxonomy
import com.midj.core.classify.Countries
import com.midj.core.classify.Languages
import com.midj.core.classify.Mood
import com.midj.core.filter.DjFilter
import com.midj.core.filter.FacetItem
import com.midj.core.filter.FacetState
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private enum class RadialDimension {
    MOOD,
    GENRE,
    COUNTRY,
    LANGUAGE,
    ERA,
}

private data class RadialSlice(
    val id: String,
    val label: String,
    val count: Int? = null,
    val isMore: Boolean = false,
)

/**
 * Rueda Radial en cascada sobre fondo AMOLED (v1.1):
 *  - 5 dimensiones conjugables (sin Artistas): Ánimo, Género, País, Idioma y Época / Año.
 *  - Soporta tanto tocar un sector como mantener presionado y deslizar el pulgar hacia el sector.
 *  - Cascada sin repetición: al fijar un valor, aparece como chip arriba y la rueda vuelve a mostrar
 *    únicamente las dimensiones restantes.
 *  - En el centro siempre está `▶ Reproducir ya (N)` (seguir afinando es 100 % opcional).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RadialFilterOverlay(
    chips: DjFilter,
    facets: FacetState,
    filteredCount: Int,
    onToggleMood: (String) -> Unit,
    onToggleGenre: (String) -> Unit,
    onToggleCountry: (String) -> Unit,
    onToggleLanguage: (String) -> Unit,
    onToggleDecade: (Int) -> Unit,
    onYearExpressionChange: (String) -> Unit,
    onClearAll: () -> Unit,
    onPlayNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current
    var activeDim by remember { mutableStateOf<RadialDimension?>(null) }
    var showMoreListFor by remember { mutableStateOf<RadialDimension?>(null) }

    // Dimensiones todavía disponibles (sin repetir las que ya tienen valor elegido)
    val remainingDims = remember(chips, facets) {
        buildList {
            if (chips.moods.isEmpty() && facets.moods.isNotEmpty()) add(RadialDimension.MOOD)
            if (chips.genres.isEmpty() && facets.genres.isNotEmpty()) add(RadialDimension.GENRE)
            if (chips.countries.isEmpty() && facets.countries.isNotEmpty()) add(RadialDimension.COUNTRY)
            if (chips.languages.isEmpty() && facets.languages.isNotEmpty()) add(RadialDimension.LANGUAGE)
            val hasEra = chips.decades.isNotEmpty() || chips.yearExpression.isNotBlank()
            if (!hasEra && (facets.decades.isNotEmpty() || facets.minYear != null)) add(RadialDimension.ERA)
        }
    }

    // Construir sectores actuales de la rueda según si estamos en raíz o dentro de una dimensión
    val slices: List<RadialSlice> = remember(activeDim, remainingDims, facets, s) {
        val dim = activeDim
        if (dim == null) {
            remainingDims.map { d ->
                when (d) {
                    RadialDimension.MOOD -> RadialSlice("dim_mood", s.moodLabel, facets.moods.size)
                    RadialDimension.GENRE -> RadialSlice("dim_genre", s.genreLabel, facets.genres.size)
                    RadialDimension.COUNTRY -> RadialSlice("dim_country", s.countryLabel, facets.countries.size)
                    RadialDimension.LANGUAGE -> RadialSlice("dim_lang", s.languageLabel, facets.languages.size)
                    RadialDimension.ERA -> RadialSlice("dim_era", s.eraYearLabel, facets.decades.size.takeIf { it > 0 })
                }
            }
        } else {
            val rawOptions: List<FacetItem<String>> = when (dim) {
                RadialDimension.MOOD -> facets.moods
                RadialDimension.GENRE -> facets.genres
                RadialDimension.COUNTRY -> facets.countries
                RadialDimension.LANGUAGE -> facets.languages
                RadialDimension.ERA -> emptyList()
            }
            val maxDirect = 7
            if (rawOptions.size > maxDirect) {
                rawOptions.take(maxDirect - 1).map { RadialSlice(it.value, it.label, it.count) } +
                    RadialSlice("__more__", s.moreSector, rawOptions.size - (maxDirect - 1), isMore = true)
            } else {
                rawOptions.map { RadialSlice(it.value, it.label, it.count) }
            }
        }
    }

    fun onSliceSelected(slice: RadialSlice) {
        val dim = activeDim
        if (dim == null) {
            activeDim = when (slice.id) {
                "dim_mood" -> RadialDimension.MOOD
                "dim_genre" -> RadialDimension.GENRE
                "dim_country" -> RadialDimension.COUNTRY
                "dim_lang" -> RadialDimension.LANGUAGE
                "dim_era" -> RadialDimension.ERA
                else -> null
            }
            return
        }
        if (slice.isMore) {
            showMoreListFor = dim
            return
        }
        when (dim) {
            RadialDimension.MOOD -> onToggleMood(slice.id)
            RadialDimension.GENRE -> onToggleGenre(slice.id)
            RadialDimension.COUNTRY -> onToggleCountry(slice.id)
            RadialDimension.LANGUAGE -> onToggleLanguage(slice.id)
            RadialDimension.ERA -> Unit
        }
        // Cascada sin repetición: regresamos a las dimensiones restantes
        activeDim = null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xF5000000))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // ---------- Encabezado + chips fijados en cascada ----------
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (activeDim != null || showMoreListFor != null) {
                                IconButton(onClick = {
                                    if (showMoreListFor != null) showMoreListFor = null
                                    else activeDim = null
                                }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, s.back, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Column {
                                Text(
                                    text = when (activeDim) {
                                        null -> s.radialWheelBtn
                                        RadialDimension.MOOD -> s.moodLabel
                                        RadialDimension.GENRE -> s.genreLabel
                                        RadialDimension.COUNTRY -> s.countryLabel
                                        RadialDimension.LANGUAGE -> s.languageLabel
                                        RadialDimension.ERA -> s.eraYearLabel
                                    },
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    "$filteredCount ${s.exactTracksSuffix}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Row {
                            if (!chips.isEmpty) {
                                IconButton(onClick = {
                                    onClearAll()
                                    activeDim = null
                                    showMoreListFor = null
                                }) {
                                    Icon(MiDjIcons.ClearFilters, s.clear, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, s.back, tint = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }

                    // Chips activos arriba (fijados en cascada; 1 toque en X los quita)
                    val pinned = buildList<Pair<String, () -> Unit>> {
                        chips.moods.forEach { id -> add((Mood.fromId(id)?.label ?: id) to { onToggleMood(id) }) }
                        chips.genres.forEach { id -> add((Taxonomy.genre(id)?.name ?: id) to { onToggleGenre(id) }) }
                        chips.countries.forEach { c -> add((Countries.name(c) ?: c) to { onToggleCountry(c) }) }
                        chips.languages.forEach { l -> add((Languages.name(l) ?: l) to { onToggleLanguage(l) }) }
                        chips.decades.forEach { d -> add("${d}s" to { onToggleDecade(d) }) }
                        if (chips.yearExpression.isNotBlank()) {
                            add(chips.yearExpression.trim() to { onYearExpressionChange("") })
                        }
                    }
                    if (pinned.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            pinned.forEach { (label, remove) ->
                                InputChip(
                                    selected = true,
                                    onClick = remove,
                                    label = { Text(label) },
                                    trailingIcon = { Icon(Icons.Filled.Close, null, Modifier.size(16.dp)) },
                                )
                            }
                        }
                    }
                }

                // ---------- Cuerpo central: Época/Año, lista "+ Más" o Rueda Radial interactiva ----------
                when {
                    activeDim == RadialDimension.ERA -> {
                        Column(
                            Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            EraYearControlCard(
                                yearExpression = chips.yearExpression,
                                onYearExpressionChange = onYearExpressionChange,
                                minYear = facets.minYear,
                                maxYear = facets.maxYear,
                                decades = facets.decades,
                                selectedDecades = chips.decades,
                                onToggleDecade = onToggleDecade,
                                matchedTrackCount = filteredCount,
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                BigButton(
                                    s.apply,
                                    null,
                                    onClick = { activeDim = null },
                                    modifier = Modifier.weight(1f),
                                    tonal = true,
                                )
                                BigButton(
                                    s.playCount(filteredCount),
                                    MiDjIcons.PlayMinimal,
                                    onClick = { if (filteredCount > 0) onPlayNow() },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    showMoreListFor != null -> {
                        val dim = showMoreListFor!!
                        val options: List<FacetItem<String>> = when (dim) {
                            RadialDimension.MOOD -> facets.moods
                            RadialDimension.GENRE -> facets.genres
                            RadialDimension.COUNTRY -> facets.countries
                            RadialDimension.LANGUAGE -> facets.languages
                            RadialDimension.ERA -> emptyList()
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                        ) {
                            LazyColumn(Modifier.fillMaxWidth().padding(8.dp)) {
                                items(options, key = { it.value }) { opt ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                when (dim) {
                                                    RadialDimension.MOOD -> onToggleMood(opt.value)
                                                    RadialDimension.GENRE -> onToggleGenre(opt.value)
                                                    RadialDimension.COUNTRY -> onToggleCountry(opt.value)
                                                    RadialDimension.LANGUAGE -> onToggleLanguage(opt.value)
                                                    RadialDimension.ERA -> Unit
                                                }
                                                showMoreListFor = null
                                                activeDim = null
                                            }
                                            .padding(horizontal = 12.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(opt.label, style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            "(${opt.count})",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                        }
                    }
                    slices.isEmpty() -> {
                        // Todas las dimensiones ya fueron elegidas → botón central grande de reproducción
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Text(
                                if (s.isEnglish) "All 5 filter dimensions set!"
                                else "¡Las 5 dimensiones ya están afinadas!",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            CenterPlayHub(
                                count = filteredCount,
                                label = s.playNowCount(filteredCount),
                                onClick = { if (filteredCount > 0) onPlayNow() },
                            )
                        }
                    }
                    else -> {
                        InteractiveRadialWheel(
                            slices = slices,
                            centerCount = filteredCount,
                            centerLabel = s.playNowCount(filteredCount),
                            onSelectSlice = ::onSliceSelected,
                            onCenterPlay = { if (filteredCount > 0) onPlayNow() },
                        )
                    }
                }

                // ---------- Pie de ayuda ----------
                Text(
                    s.radialHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun CenterPlayHub(
    count: Int,
    label: String,
    onClick: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val accent2 = MaterialTheme.colorScheme.secondary
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (count > 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            2.dp,
            Brush.linearGradient(listOf(accent, accent2)),
        ),
        modifier = Modifier.size(124.dp),
    ) {
        Column(
            Modifier.fillMaxSize().padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                MiDjIcons.PlayMinimal,
                null,
                tint = if (count > 0) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Rueda radial dibujada en Canvas AMOLED que soporta AMBOS gestos:
 *  - Tocar directamente cualquier sector (o el centro `▶ Reproducir ya`)
 *  - Mantener presionado y deslizar el pulgar hacia un sector (iluminación en vivo + selección al soltar)
 */
@Composable
private fun InteractiveRadialWheel(
    slices: List<RadialSlice>,
    centerCount: Int,
    centerLabel: String,
    onSelectSlice: (RadialSlice) -> Unit,
    onCenterPlay: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val accent2 = MaterialTheme.colorScheme.secondary
    var highlighted by remember(slices) { mutableIntStateOf(-1) }
    var centerPressed by remember { mutableStateOf(false) }

    val sliceBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val sliceSelectedBg = MaterialTheme.colorScheme.primaryContainer
    val sliceMoreBg = MaterialTheme.colorScheme.secondaryContainer
    val dividerColor = MaterialTheme.colorScheme.background

    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#F3F6FA")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val subPaint = remember(accent) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent.toArgb()
            textAlign = Paint.Align.CENTER
        }
    }

    Box(
        modifier = Modifier
            .size(340.dp)
            .pointerInput(slices) {
                val n = slices.size
                if (n == 0) return@pointerInput
                val sweep = 360f / n
                val cx = size.width / 2f
                val cy = size.height / 2f
                val outerR = minOf(cx, cy) * 0.96f
                val innerR = outerR * 0.37f

                fun hitSector(pos: Offset): Int {
                    val dx = pos.x - cx
                    val dy = pos.y - cy
                    val dist = hypot(dx, dy)
                    if (dist < innerR) return -2 // Centro Play
                    if (dist > outerR * 1.15f) return -1
                    // Ángulo desde las 12 en punto (-90°) en sentido horario
                    var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat() + 90f
                    while (deg < 0f) deg += 360f
                    while (deg >= 360f) deg -= 360f
                    return (deg / sweep).toInt().coerceIn(0, n - 1)
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var currentHit = hitSector(down.position)
                    highlighted = if (currentHit >= 0) currentHit else -1
                    centerPressed = currentHit == -2

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) {
                            change.consume()
                            val finalHit = hitSector(change.position)
                            highlighted = -1
                            centerPressed = false
                            when {
                                finalHit == -2 -> onCenterPlay()
                                finalHit in slices.indices -> onSelectSlice(slices[finalHit])
                            }
                            break
                        } else {
                            currentHit = hitSector(change.position)
                            highlighted = if (currentHit >= 0) currentHit else -1
                            centerPressed = currentHit == -2
                            change.consume()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val n = slices.size
            if (n == 0) return@Canvas
            val cx = size.width / 2f
            val cy = size.height / 2f
            val outerR = minOf(cx, cy) * 0.96f
            val innerR = outerR * 0.37f
            val sweep = 360f / n
            val topLeft = Offset(cx - outerR, cy - outerR)
            val arcSize = Size(outerR * 2f, outerR * 2f)

            // Sectores radiales
            for (i in 0 until n) {
                val startAngle = -90f + i * sweep
                val slice = slices[i]
                val isHl = i == highlighted
                val fillColor = when {
                    isHl -> sliceSelectedBg
                    slice.isMore -> sliceMoreBg
                    else -> sliceBg
                }
                drawArc(
                    color = fillColor,
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = true,
                    topLeft = topLeft,
                    size = arcSize,
                )
                // Borde sutil iluminado en el arco exterior
                drawArc(
                    color = if (isHl) accent else accent.copy(alpha = 0.28f),
                    startAngle = startAngle + 0.8f,
                    sweepAngle = (sweep - 1.6f).coerceAtLeast(1f),
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = if (isHl) 3.5.dp.toPx() else 1.2.dp.toPx()),
                )
            }

            // Separadores limpios negros entre sectores
            for (i in 0 until n) {
                val rad = Math.toRadians((-90f + i * sweep).toDouble())
                drawLine(
                    color = dividerColor,
                    start = Offset(cx + (innerR * cos(rad)).toFloat(), cy + (innerR * sin(rad)).toFloat()),
                    end = Offset(cx + (outerR * cos(rad)).toFloat(), cy + (outerR * sin(rad)).toFloat()),
                    strokeWidth = 3.dp.toPx(),
                )
            }

            // Etiquetas centradas en cada sector
            val textRadius = (innerR + outerR) * 0.52f
            labelPaint.textSize = (if (n >= 7) 12.dp else 13.5.dp).toPx()
            subPaint.textSize = 11.dp.toPx()

            drawIntoCanvas { canvas ->
                for (i in 0 until n) {
                    val slice = slices[i]
                    val midAngleRad = Math.toRadians((-90f + (i + 0.5f) * sweep).toDouble())
                    val tx = cx + (textRadius * cos(midAngleRad)).toFloat()
                    val ty = cy + (textRadius * sin(midAngleRad)).toFloat()
                    val shortLabel = if (slice.label.length > 14) slice.label.take(13) + "…" else slice.label
                    canvas.nativeCanvas.drawText(shortLabel, tx, ty, labelPaint)
                    slice.count?.let { c ->
                        canvas.nativeCanvas.drawText(
                            "($c)",
                            tx,
                            ty + 15.dp.toPx(),
                            subPaint,
                        )
                    }
                }
            }

            // Recorte del núcleo central
            drawCircle(
                color = dividerColor,
                radius = innerR + 3.dp.toPx(),
                center = Offset(cx, cy),
            )
            drawCircle(
                color = if (centerPressed) accent.copy(alpha = 0.25f)
                else Color(0xFF0F1215),
                radius = innerR,
                center = Offset(cx, cy),
            )
            drawCircle(
                brush = Brush.linearGradient(listOf(accent, accent2)),
                radius = innerR,
                center = Offset(cx, cy),
                style = Stroke(width = if (centerPressed) 3.dp.toPx() else 1.8.dp.toPx()),
            )
        }

        // Contenido visual del centro (los gestos los maneja el Box padre)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.size(106.dp),
        ) {
            Icon(
                MiDjIcons.PlayMinimal,
                null,
                tint = if (centerCount > 0) accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(26.dp),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                centerLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }
}
