package com.midj.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.midj.core.classify.BulkExportMode

/**
 * Pantalla A de Fase 6: Exportar lista compacta de artistas para clasificar con IA externa.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BulkExportScreen(
    vm: MainViewModel,
    onSaveTxt: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val mode by vm.bulkExportMode.collectAsState()
    val text by vm.bulkExportText.collectAsState()
    val count by vm.bulkExportCount.collectAsState()
    val busy by vm.bulkExportBusy.collectAsState()
    var copiedNotice by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        vm.generateBulkArtistList(mode)
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Exportar lista para IA") },
            navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                }
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                "Elige qué artistas incluir. Se genera una línea por artista único con hasta 2 canciones de ejemplo para dar contexto.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // Selector de modo (2 opciones claras)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BulkExportMode.entries.forEach { option ->
                    FilterChip(
                        selected = mode == option,
                        onClick = {
                            copiedNotice = false
                            vm.generateBulkArtistList(option)
                        },
                        label = { Text(option.label) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text("Generando lista compacta…", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Text(
                    if (count == 0) "No hay artistas pendientes con este filtro."
                    else "$count artistas listos para copiar o guardar.",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            if (copiedNotice) {
                Text(
                    "Lista copiada al portapapeles.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(
                    "Copiar lista",
                    Icons.Filled.ContentCopy,
                    onClick = {
                        if (text.isNotBlank()) {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm.setPrimaryClip(ClipData.newPlainText("Pulsar — Lista de artistas", text))
                            copiedNotice = true
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                BigButton(
                    "Guardar .txt",
                    Icons.Filled.Save,
                    onClick = { if (text.isNotBlank()) onSaveTxt() },
                    modifier = Modifier.weight(0.9f),
                    tonal = true,
                )
            }

            if (text.isNotBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Vista previa de la lista", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Pantalla B de Fase 6: Pegar e importar clasificación en texto plano con vista previa cero errores.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BulkImportScreen(
    vm: MainViewModel,
    onLoadTxt: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val rawText by vm.bulkImportRawText.collectAsState()
    val overwriteManual by vm.bulkImportOverwriteManual.collectAsState()
    val markReviewed by vm.bulkImportMarkReviewed.collectAsState()
    val preview by vm.bulkImportPreview.collectAsState()
    val busy by vm.bulkImportBusy.collectAsState()
    val message by vm.bulkImportMessage.collectAsState()

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Importar clasificación") },
            navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                }
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Formatos aceptados (separados por «|»)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Por artista:\nArtista | Género | Subgénero | País | Idioma | Estado de ánimo",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "Excepción por canción (prioridad sobre artista):\nArtista :: Título | Género | Subgénero | País | Idioma | Estado de ánimo",
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    Text(
                        "Usa «-» o vacío para no cambiar un campo, comas «,» para varios valores y «#» para comentarios. Empareja ignorando tildes, mayúsculas y signos.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Botones rápidos para pegar o abrir .txt
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton(
                    "Pegar",
                    Icons.Filled.ContentPaste,
                    onClick = {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!clip.isNullOrBlank()) vm.updateBulkImportRawText(clip)
                    },
                    modifier = Modifier.weight(1f),
                    tonal = true,
                )
                BigButton(
                    "Cargar .txt",
                    Icons.Filled.FileOpen,
                    onClick = onLoadTxt,
                    modifier = Modifier.weight(1f),
                    tonal = true,
                )
                if (rawText.isNotEmpty()) {
                    IconButton(onClick = vm::clearBulkImportSession, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.DeleteSweep, "Limpiar texto")
                    }
                }
            }

            OutlinedTextField(
                value = rawText,
                onValueChange = vm::updateBulkImportRawText,
                label = { Text("Pega aquí las líneas de clasificación") },
                placeholder = {
                    Text("Antología | Folclore andino | Huayno | PE | es | Romántico, Melancólico / Triste")
                },
                minLines = 6,
                maxLines = 12,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { vm.setBulkImportMarkReviewed(!markReviewed) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = markReviewed,
                    onCheckedChange = vm::setBulkImportMarkReviewed,
                )
                Column(Modifier.padding(start = 6.dp)) {
                    Text(
                        "Marcar canciones importadas como revisadas",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        "Quita la etiqueta «Por revisar» para evitar sobrescrituras futuras",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { vm.setBulkImportOverwriteManual(!overwriteManual) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = overwriteManual,
                    onCheckedChange = vm::setBulkImportOverwriteManual,
                )
                Column(Modifier.padding(start = 6.dp)) {
                    Text(
                        "Sobrescribir correcciones manuales existentes",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        if (overwriteManual) "Reemplazará incluso lo ya marcado como [Manual]."
                        else "Desmarcada: protege tus correcciones [Manual] previas.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            BigButton(
                if (busy) "Procesando…" else "Analizar (vista previa)",
                Icons.Filled.Search,
                onClick = { if (!busy && rawText.isNotBlank()) vm.analyzeBulkImportText() },
                modifier = Modifier.fillMaxWidth(),
                tonal = preview != null,
            )

            if (message != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            message!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                }
            }

            // ---------- VISTA PREVIA OBLIGATORIA ----------
            preview?.let { p ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Vista previa antes de guardar", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Se aplicará a ${p.matchedArtistCount} artistas y ${p.matchedTrackCount} canciones" +
                                " (${p.trackExceptionCount} excepciones por pista).",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (p.skippedManualArtists > 0 || p.skippedManualTracks > 0) {
                            Text(
                                "Protegidas por [Manual] (no se tocan): ${p.skippedManualArtists} artistas y ${p.skippedManualTracks} canciones.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (p.issues.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Warning,
                                    null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    "Avisos detectados (${p.issues.size}):",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.tertiary,
                                )
                            }
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 200.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                p.issues.take(60).forEach { issue ->
                                    Text(
                                        "Línea ${issue.lineNumber}: ${issue.message}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                        color = if (issue.isBlocking) MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (p.issues.size > 60) {
                                    Text(
                                        "… y ${p.issues.size - 60} avisos más.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            Text(
                                "Cero errores detectados: todas las líneas coinciden con tu biblioteca y taxonomía.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        if (p.hasApplicableChanges) {
                            Spacer(Modifier.height(4.dp))
                            BigButton(
                                if (busy) "Aplicando…" else "Aplicar y guardar [Manual]",
                                Icons.Filled.Check,
                                onClick = { if (!busy) vm.applyBulkImportPreview() },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Text(
                                "No hay cambios aplicables todavía. Revisa los avisos de arriba.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}
