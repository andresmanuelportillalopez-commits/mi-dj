package com.midj.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.midj.core.filter.FacetItem
import com.midj.core.filter.SortDirection
import com.midj.core.filter.TrackSortConfig
import com.midj.core.filter.TrackSortField
import com.midj.core.filter.YearRangeParser
import kotlin.math.roundToInt

/**
 * Apartado completo de «Época / Año» (v1.1), compartido entre Más filtros y la Rueda Radial:
 *  1. Cuadro de texto tipo impresora (`1994`, `1990-1998`, `1985; 1990-1995; 2002`) con validación en vivo.
 *  2. Barra deslizante de rango (`RangeSlider`) entre el año mínimo y máximo de las canciones filtradas.
 *  3. Chips rápidos de décadas (> 0 canciones).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EraYearControlCard(
    yearExpression: String,
    onYearExpressionChange: (String) -> Unit,
    minYear: Int?,
    maxYear: Int?,
    decades: List<FacetItem<Int>>,
    selectedDecades: Set<Int>,
    onToggleDecade: (Int) -> Unit,
    matchedTrackCount: Int,
    modifier: Modifier = Modifier,
) {
    val s = LocalAppStrings.current
    val parsed = remember(yearExpression) { YearRangeParser.parse(yearExpression) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(s.eraYearLabel, style = MaterialTheme.typography.titleMedium)
                if (yearExpression.isNotBlank()) {
                    Text(
                        if (parsed.isValid) "$matchedTrackCount ${s.exactTracksSuffix}"
                        else if (s.isEnglish) "Invalid format" else "Formato inválido",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (parsed.isValid) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                    )
                }
            }

            // 1. Cuadro de texto tipo impresora
            OutlinedTextField(
                value = yearExpression,
                onValueChange = onYearExpressionChange,
                placeholder = { Text(s.yearInputPlaceholder) },
                supportingText = {
                    val msg = parsed.error ?: s.yearRangeHint
                    Text(
                        msg,
                        color = if (parsed.error != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                isError = parsed.error != null,
                trailingIcon = {
                    if (yearExpression.isNotEmpty()) {
                        IconButton(onClick = { onYearExpressionChange("") }) {
                            Icon(Icons.Filled.Close, s.clear)
                        }
                    }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )

            // 2. RangeSlider entre el año mínimo y máximo real
            if (minYear != null && maxYear != null && maxYear > minYear) {
                val activeMin = parsed.ranges.firstOrNull()?.first?.coerceIn(minYear, maxYear) ?: minYear
                val activeMax = parsed.ranges.lastOrNull()?.last?.coerceIn(activeMin, maxYear) ?: maxYear
                var sliderRange by remember(minYear, maxYear, activeMin, activeMax) {
                    mutableStateOf(activeMin.toFloat()..activeMax.toFloat())
                }
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            "${sliderRange.start.roundToInt()}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            "${sliderRange.endInclusive.roundToInt()}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    RangeSlider(
                        value = sliderRange,
                        onValueChange = { r -> sliderRange = r },
                        onValueChangeFinished = {
                            val lo = sliderRange.start.roundToInt().coerceIn(minYear, maxYear)
                            val hi = sliderRange.endInclusive.roundToInt().coerceIn(lo, maxYear)
                            if (lo == minYear && hi == maxYear) {
                                onYearExpressionChange("")
                            } else {
                                onYearExpressionChange(YearRangeParser.formatRange(lo, hi))
                            }
                        },
                        valueRange = minYear.toFloat()..maxYear.toFloat(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // 3. Chips rápidos de décadas (> 0 canciones)
            if (decades.isNotEmpty()) {
                Text(
                    s.decadeLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    decades.forEach { dec ->
                        val selected = dec.value in selectedDecades
                        FilterChip(
                            selected = selected,
                            onClick = { onToggleDecade(dec.value) },
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ),
                            label = { Text("${dec.label} (${dec.count})") },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Panel independiente de «Ordenar y Agrupar» resultados filtrados (v1.1).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SortGroupBottomSheet(
    config: TrackSortConfig,
    onSelectField: (TrackSortField) -> Unit,
    onToggleDirection: () -> Unit,
    onSetShowArtistHeaders: (Boolean) -> Unit,
    onReshuffle: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = LocalAppStrings.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(s.sortSheetTitle, style = MaterialTheme.typography.titleMedium)

            // Selector rápido de dirección (Ascendente ↑ / Descendente ↓)
            if (config.field != TrackSortField.SHUFFLE) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DirectionSegmentButton(
                        label = s.sortAsc,
                        selected = config.direction == SortDirection.ASC,
                        onClick = { if (config.direction != SortDirection.ASC) onToggleDirection() },
                        modifier = Modifier.weight(1f),
                    )
                    DirectionSegmentButton(
                        label = s.sortDesc,
                        selected = config.direction == SortDirection.DESC,
                        onClick = { if (config.direction != SortDirection.DESC) onToggleDirection() },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Opciones de ordenamiento y agrupación
            Column(Modifier.fillMaxWidth()) {
                TrackSortField.entries.forEach { field ->
                    val selected = config.field == field
                    val subtitle = sortFieldHint(field, config.direction, s.isEnglish)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectField(field)
                                if (field != TrackSortField.ARTIST && field != TrackSortField.SHUFFLE) {
                                    onDismiss()
                                }
                            }
                            .padding(vertical = 11.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (s.isEnglish) field.labelEn else field.labelEs,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (selected) {
                            Icon(
                                Icons.Filled.Check,
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }

            // Opción de separadores visuales por artista cuando se agrupa por Artista
            if (config.field == TrackSortField.ARTIST) {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(s.sortArtistHeaders, style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = config.showArtistHeaders, onCheckedChange = onSetShowArtistHeaders)
                }
            }

            if (config.field == TrackSortField.SHUFFLE) {
                BigButton(
                    s.reshuffleList,
                    Icons.Filled.Shuffle,
                    onClick = {
                        onReshuffle()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun DirectionSegmentButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = modifier,
    ) {
        Row(
            Modifier.padding(vertical = 10.dp, horizontal = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun sortFieldHint(field: TrackSortField, dir: SortDirection, en: Boolean): String = when (field) {
    TrackSortField.TITLE -> if (dir == SortDirection.ASC) "A → Z" else "Z → A"
    TrackSortField.ARTIST -> if (en) {
        if (dir == SortDirection.ASC) "A → Z · groups all songs by each artist"
        else "Z → A · groups all songs by each artist"
    } else {
        if (dir == SortDirection.ASC) "A → Z · junta todas las canciones de cada artista"
        else "Z → A · junta todas las canciones de cada artista"
    }
    TrackSortField.YEAR -> if (en) {
        if (dir == SortDirection.DESC) "Newest first" else "Oldest first"
    } else {
        if (dir == SortDirection.DESC) "Más recientes primero" else "Más antiguas primero"
    }
    TrackSortField.ALBUM -> if (dir == SortDirection.ASC) "A → Z" else "Z → A"
    TrackSortField.DURATION -> if (en) {
        if (dir == SortDirection.ASC) "Shortest first" else "Longest first"
    } else {
        if (dir == SortDirection.ASC) "Más cortas primero" else "Más largas primero"
    }
    TrackSortField.DATE_ADDED -> if (en) {
        if (dir == SortDirection.DESC) "Recently added first" else "Oldest added first"
    } else {
        if (dir == SortDirection.DESC) "Agregadas recientemente primero" else "Más antiguas primero"
    }
    TrackSortField.SHUFFLE -> if (en) "Shuffled order for list and playback"
    else "Orden mezclado para lista y reproducción"
}
