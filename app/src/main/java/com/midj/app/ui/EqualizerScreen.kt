package com.midj.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.midj.app.playback.DspEngineType
import com.midj.app.playback.EqualizerController
import com.midj.core.audio.DspMath
import com.midj.core.audio.DspPreset
import kotlin.math.roundToInt

/**
 * Pantalla dedicada «Ecualizador y DSP» (v1.1, estilo Poweramp):
 *  - Interruptor maestro (Bypass) en vivo
 *  - Perfiles (Presets) persistentes
 *  - Controles rápidos: Graves (Bass), Agudos (Treble), Preamp y Limitador anti-distorsión
 *  - Ecualizador gráfico horizontal de 15 bandas (25 Hz .. 16 kHz) con faders verticales táctiles
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerScreen(eq: EqualizerController, onBack: () -> Unit) {
    val s = LocalAppStrings.current
    val state by eq.state.collectAsState()
    val cfg = state.config

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(s.dspTitle)
                    val engineText = when (state.engineType) {
                        DspEngineType.DYNAMICS_PROCESSING -> s.dspEngineActive
                        DspEngineType.LEGACY_EQUALIZER -> s.dspEngineFallback
                        DspEngineType.NONE -> s.dspEngineStandby
                    }
                    Text(
                        engineText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (state.attached && cfg.enabled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, s.back)
                }
            },
            actions = {
                IconButton(onClick = eq::reset, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.RestartAlt, s.dspReset)
                }
            },
        )

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // 1. Interruptor maestro (Bypass)
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (cfg.enabled) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surfaceContainer,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(s.dspMasterSwitch, style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (cfg.enabled) s.dspMasterOn else s.dspMasterOff,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (cfg.enabled) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = cfg.enabled, onCheckedChange = eq::setEnabled)
                }
            }

            // 2. Perfiles (Presets)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        s.dspPresets,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(DspPreset.entries, key = { it.id }) { preset ->
                            val selected = cfg.preset == preset
                            FilterChip(
                                selected = selected,
                                onClick = { eq.selectPreset(preset) },
                                label = { Text(if (s.isEnglish) preset.labelEn else preset.labelEs) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ),
                            )
                        }
                    }
                }
            }

            // 3. Controles rápidos de tono (Graves / Agudos), Preamp y Limitador
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(s.dspQuickTone, style = MaterialTheme.typography.titleMedium)

                    ToneSliderRow(
                        label = s.dspBass,
                        valueDb = cfg.bassDb,
                        minDb = DspMath.MIN_TONE_DB,
                        maxDb = DspMath.MAX_TONE_DB,
                        enabled = cfg.enabled,
                        onChange = eq::setBass,
                    )
                    ToneSliderRow(
                        label = s.dspTreble,
                        valueDb = cfg.trebleDb,
                        minDb = DspMath.MIN_TONE_DB,
                        maxDb = DspMath.MAX_TONE_DB,
                        enabled = cfg.enabled,
                        onChange = eq::setTreble,
                    )
                    ToneSliderRow(
                        label = s.dspPreamp,
                        valueDb = cfg.preampDb,
                        minDb = DspMath.MIN_PREAMP_DB,
                        maxDb = DspMath.MAX_PREAMP_DB,
                        enabled = cfg.enabled,
                        onChange = eq::setPreamp,
                    )

                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(s.dspLimiter, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                s.dspLimiterDesc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = cfg.limiterEnabled,
                            onCheckedChange = eq::setLimiterEnabled,
                            enabled = cfg.enabled,
                        )
                    }
                }
            }

            // 4. Ecualizador gráfico de 15 bandas (25 Hz .. 16 kHz)
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Text(s.dspBandsTitle, style = MaterialTheme.typography.titleMedium)
                        Text(
                            s.dspBandsHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DspMath.BAND_FREQUENCIES_HZ.forEachIndexed { idx, hz ->
                            val gain = cfg.bandGainsDb.getOrElse(idx) { 0f }
                            VerticalBandFader(
                                freqLabel = DspMath.formatFreq(hz),
                                gainDb = gain,
                                enabled = cfg.enabled,
                                onChange = { eq.setBand(idx, it) },
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ToneSliderRow(
    label: String,
    valueDb: Float,
    minDb: Float,
    maxDb: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                "%+.1f dB".format(valueDb),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (enabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = valueDb,
            onValueChange = { raw ->
                val snapped = (raw * 2f).roundToInt() / 2f
                onChange(snapped)
            },
            valueRange = minDb..maxDb,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun VerticalBandFader(
    freqLabel: String,
    gainDb: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    val activeColor = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val zeroLineColor = MaterialTheme.colorScheme.outline
    val thumbColor = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant

    var localGain by remember(gainDb) { mutableFloatStateOf(gainDb) }

    Column(
        modifier = Modifier
            .width(50.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            "%+.1f".format(localGain),
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = if (enabled && localGain != 0f) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Box(
            modifier = Modifier
                .width(38.dp)
                .height(172.dp)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectVerticalDragGestures(
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            val frac = (1f - (change.position.y / size.height.toFloat())).coerceIn(0f, 1f)
                            val db = DspMath.MIN_BAND_DB + frac * (DspMath.MAX_BAND_DB - DspMath.MIN_BAND_DB)
                            val snapped = (db * 2f).roundToInt() / 2f
                            localGain = snapped
                            onChange(snapped)
                        },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val trackW = 6.dp.toPx()
                val cx = size.width / 2f
                val padY = 12.dp.toPx()
                val usableH = (size.height - padY * 2f).coerceAtLeast(1f)

                // Pista de fondo
                drawRoundRect(
                    color = trackColor,
                    topLeft = Offset(cx - trackW / 2f, padY),
                    size = Size(trackW, usableH),
                    cornerRadius = CornerRadius(trackW / 2f, trackW / 2f),
                )

                // Línea de 0 dB
                val zeroY = padY + usableH / 2f
                drawLine(
                    color = zeroLineColor,
                    start = Offset(cx - 10.dp.toPx(), zeroY),
                    end = Offset(cx + 10.dp.toPx(), zeroY),
                    strokeWidth = 1.dp.toPx(),
                )

                // Posición actual
                val norm = ((localGain - DspMath.MIN_BAND_DB) / (DspMath.MAX_BAND_DB - DspMath.MIN_BAND_DB)).coerceIn(0f, 1f)
                val thumbY = padY + (1f - norm) * usableH

                // Relleno desde 0 dB hasta el nivel
                val fillTop = minOf(zeroY, thumbY)
                val fillHeight = kotlin.math.abs(thumbY - zeroY)
                if (fillHeight > 0.5f) {
                    drawRoundRect(
                        color = activeColor,
                        topLeft = Offset(cx - trackW / 2f, fillTop),
                        size = Size(trackW, fillHeight),
                        cornerRadius = CornerRadius(trackW / 2f, trackW / 2f),
                    )
                }

                // Perilla táctil
                drawCircle(
                    color = activeColor,
                    radius = 9.dp.toPx(),
                    center = Offset(cx, thumbY),
                )
                drawCircle(
                    color = thumbColor,
                    radius = 4.dp.toPx(),
                    center = Offset(cx, thumbY),
                )
            }
        }

        Text(
            freqLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
