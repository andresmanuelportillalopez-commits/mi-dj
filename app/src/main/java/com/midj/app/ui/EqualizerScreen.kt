package com.midj.app.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.midj.app.playback.EqualizerController
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EqualizerScreen(eq: EqualizerController, onBack: () -> Unit) {
    val state by eq.state.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ecualizador") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
                actions = {
                    if (state.available) {
                        IconButton(onClick = eq::reset, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.RestartAlt, "Poner a cero")
                        }
                    }
                },
            )
        },
    ) { pad ->
        if (!state.available) {
            Box(Modifier.fillMaxSize().padding(pad).padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Inicia la reproducción de una canción para activar el ecualizador.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }

        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Activar ecualizador", style = MaterialTheme.typography.titleMedium)
                Switch(checked = state.enabled, onCheckedChange = eq::setEnabled)
            }

            if (state.presets.isNotEmpty()) {
                Text("Preajustes", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.presets.forEachIndexed { idx, name ->
                        FilterChip(
                            selected = state.preset == idx,
                            onClick = { eq.usePreset(idx) },
                            label = { Text(name) },
                            enabled = state.enabled,
                        )
                    }
                }
            }

            Text("Bandas", style = MaterialTheme.typography.titleMedium)
            state.bandFreqsHz.forEachIndexed { i, hz ->
                val level = state.levels.getOrElse(i) { 0 }
                val freqLabel = if (hz >= 1000) "${hz / 1000} kHz" else "$hz Hz"
                val db = "%+.1f dB".format(level / 100f)
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(freqLabel, style = MaterialTheme.typography.bodyLarge)
                        Text(db, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Slider(
                        value = level.toFloat(),
                        onValueChange = { eq.setBand(i, it.roundToInt()) },
                        valueRange = state.minLevel.toFloat()..state.maxLevel.toFloat(),
                        enabled = state.enabled,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
