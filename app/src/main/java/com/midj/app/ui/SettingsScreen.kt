package com.midj.app.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.midj.app.data.AppFontScale
import com.midj.app.data.AppLanguage
import com.midj.app.data.CoverStyle

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onPickFolder: () -> Unit,
    onExportCorrections: () -> Unit,
    onImportCorrections: () -> Unit,
    onOpenBulkExport: () -> Unit,
    onOpenBulkImport: () -> Unit,
    onOpenEq: () -> Unit,
    onOpenRunLog: () -> Unit,
    onOpenExclusions: () -> Unit,
) {
    val s = LocalAppStrings.current
    val context = LocalContext.current
    val folder by vm.folderUri.collectAsState()
    val scan by vm.scan.collectAsState()
    val classify by vm.classify.collectAsState()
    val count by vm.trackCount.collectAsState()
    val classifiedCount by vm.classifiedCount.collectAsState()
    val reviewCount by vm.reviewCount.collectAsState()
    val ai by vm.aiSettings.collectAsState()
    val appearance by vm.appearance.collectAsState()
    val dspState by vm.equalizer.state.collectAsState()
    val backupMsg by vm.backupStatus.collectAsState()
    val reevalBusy by vm.offlineReevalBusy.collectAsState()
    val reevalMsg by vm.offlineReevalMessage.collectAsState()

    var apiKeyDraft by remember { mutableStateOf("") }
    var modelDraft by remember(ai.model) { mutableStateOf(ai.model) }
    var mbContactDraft by remember(ai.mbContact) { mutableStateOf(ai.mbContact) }

    val pm = context.getSystemService(PowerManager::class.java)
    val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(s.settingsTitle) })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ---------- v1.1: Audio y DSP ----------
            SectionCard(s.audioSection) {
                val dspCfg = dspState.config
                val presetName = if (s.isEnglish) dspCfg.preset.labelEn else dspCfg.preset.labelEs
                Text(
                    if (dspCfg.enabled) {
                        if (s.isEnglish) "DSP active · Preset: $presetName · Limiter: ${if (dspCfg.limiterEnabled) "ON" else "OFF"}"
                        else "DSP activo · Perfil: $presetName · Limitador: ${if (dspCfg.limiterEnabled) "ON" else "OFF"}"
                    } else {
                        if (s.isEnglish) "DSP bypassed (original audio). Tap below to tune 15-band EQ, Bass, Treble and Limiter."
                        else "DSP en bypass (audio original). Toca abajo para ajustar 15 bandas, Graves, Agudos y Limitador."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (dspCfg.enabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BigButton(
                    s.openEqDsp,
                    MiDjIcons.DspSliders,
                    onClick = onOpenEq,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // ---------- v1.1: Apariencia, Idioma y Modo avanzado ----------
            SectionCard(s.appearanceSection) {
                // Estilo de carátula
                Text(s.coverStyleTitle, style = MaterialTheme.typography.bodyLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = appearance.coverStyle == CoverStyle.AMOLED_PURE,
                        onClick = { vm.setCoverStyle(CoverStyle.AMOLED_PURE) },
                        label = { Text(s.coverAmoled) },
                    )
                    FilterChip(
                        selected = appearance.coverStyle == CoverStyle.AMBIENT_GLOW,
                        onClick = { vm.setCoverStyle(CoverStyle.AMBIENT_GLOW) },
                        label = { Text(s.coverAmbient) },
                    )
                    FilterChip(
                        selected = appearance.coverStyle == CoverStyle.VINYL_FRAME,
                        onClick = { vm.setCoverStyle(CoverStyle.VINYL_FRAME) },
                        label = { Text(s.coverVinyl) },
                    )
                }

                // Tamaño de letra
                Text(s.fontSizeTitle, style = MaterialTheme.typography.bodyLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = appearance.fontScale == AppFontScale.COMPACT,
                        onClick = { vm.setFontScale(AppFontScale.COMPACT) },
                        label = { Text(s.fontCompact) },
                    )
                    FilterChip(
                        selected = appearance.fontScale == AppFontScale.NORMAL,
                        onClick = { vm.setFontScale(AppFontScale.NORMAL) },
                        label = { Text(s.fontNormal) },
                    )
                    FilterChip(
                        selected = appearance.fontScale == AppFontScale.LARGE,
                        onClick = { vm.setFontScale(AppFontScale.LARGE) },
                        label = { Text(s.fontLarge) },
                    )
                }

                // Idioma de la interfaz (ES / EN)
                Text(s.appLanguageTitle, style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = appearance.language == AppLanguage.ES,
                        onClick = { vm.setLanguage(AppLanguage.ES) },
                        label = { Text("Español") },
                    )
                    FilterChip(
                        selected = appearance.language == AppLanguage.EN,
                        onClick = { vm.setLanguage(AppLanguage.EN) },
                        label = { Text("English") },
                    )
                }

                // Visualizador de barras
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(s.visualizerSettingTitle, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            s.visualizerSettingDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = appearance.visualizerEnabled,
                        onCheckedChange = vm::setVisualizerEnabled,
                    )
                }

                // Modo avanzado de filtros
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(s.advancedFiltersTitle, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            s.advancedFiltersDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = appearance.advancedFiltersDefault,
                        onCheckedChange = vm::setAdvancedFiltersDefault,
                    )
                }
            }

            SectionCard(s.folderSection) {
                Text(
                    if (folder == null) "Ninguna carpeta elegida."
                    else "Carpeta vinculada: " + Uri.decode(folder).substringAfterLast(':'),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    "Canciones en la biblioteca: $count. Tus archivos nunca se borran, mueven ni modifican.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (scan.message != null) {
                    Text(scan.message!!, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
                BigButton("Elegir o cambiar carpeta", Icons.Filled.FolderOpen, onClick = onPickFolder,
                    modifier = Modifier.fillMaxWidth())
                if (folder != null) {
                    BigButton(
                        if (scan.running) "Escaneando (${scan.done}/${scan.total})…" else "Volver a escanear",
                        Icons.Filled.Refresh,
                        onClick = { if (!scan.running) vm.rescan() },
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                }
            }

            SectionCard(s.bulkSection) {
                Text(
                    "Exporta una lista compacta de artistas (todos o solo incompletos) para clasificar de golpe y pégala aquí con vista previa antes de guardar.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BigButton(
                    s.exportForAi,
                    Icons.AutoMirrored.Filled.ListAlt,
                    onClick = onOpenBulkExport,
                    modifier = Modifier.fillMaxWidth(),
                )
                BigButton(
                    s.pasteAndImport,
                    Icons.Filled.ContentPaste,
                    onClick = onOpenBulkImport,
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
            }

            SectionCard(s.autoClassifySection) {
                Text(
                    "Clasificadas: $classifiedCount de $count · Por revisar: $reviewCount",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    "Cascada gratuita sin clave API: MusicBrainz → Deezer → iTunes → Wikidata (1 vez por artista) + reglas locales. Gemini es opcional y está desactivado por defecto.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (classify.running) {
                    ClassifyProgressCard(classify, onCancel = vm::cancelClassification)
                } else {
                    if (classify.message != null) {
                        Text(classify.message!!, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary)
                    }
                    BigButton(
                        s.classifyNowFree,
                        Icons.Filled.AutoAwesome,
                        onClick = { vm.startClassification(useNetwork = true) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    BigButton(
                        if (reevalBusy) s.reevalOfflineRunning else s.reevalOffline,
                        Icons.AutoMirrored.Filled.Rule,
                        onClick = { if (!reevalBusy) vm.reevaluateOfflineNow() },
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                    if (reevalMsg != null) {
                        Text(
                            reevalMsg!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                OutlinedTextField(
                    value = mbContactDraft,
                    onValueChange = { mbContactDraft = it },
                    label = { Text("Contacto User-Agent de MusicBrainz") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (mbContactDraft.trim() != ai.mbContact) {
                    BigButton(
                        "Guardar contacto MusicBrainz",
                        Icons.Filled.Save,
                        onClick = { vm.saveMbContact(mbContactDraft) },
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                }
                BigButton(
                    s.runLogButton,
                    Icons.Filled.Description,
                    onClick = onOpenRunLog,
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
                BigButton(
                    s.exclusionsButton,
                    Icons.Filled.Block,
                    onClick = onOpenExclusions,
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
            }

            SectionCard(s.aiSection) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Usar IA en canciones difíciles", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Requiere clave guardada e internet. Sin ella, la app funciona completa por reglas.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = ai.enabled, onCheckedChange = vm::setAiEnabled)
                }

                Text(
                    if (ai.hasApiKey) "Clave API guardada y cifrada (Android Keystore)."
                    else "No hay clave API guardada.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (ai.hasApiKey) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OutlinedTextField(
                    value = apiKeyDraft,
                    onValueChange = { apiKeyDraft = it },
                    label = { Text(if (ai.hasApiKey) "Reemplazar clave API de Gemini" else "Clave API de Gemini") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(
                        "Guardar clave",
                        Icons.Filled.Key,
                        onClick = {
                            if (apiKeyDraft.isNotBlank()) {
                                vm.saveGeminiApiKey(apiKeyDraft)
                                apiKeyDraft = ""
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    if (ai.hasApiKey) {
                        BigButton(
                            "Borrar",
                            Icons.Filled.Delete,
                            onClick = vm::clearGeminiApiKey,
                            modifier = Modifier.weight(0.65f),
                            tonal = true,
                        )
                    }
                }

                OutlinedTextField(
                    value = modelDraft,
                    onValueChange = { modelDraft = it },
                    label = { Text("Modelo de Gemini") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (modelDraft.trim() != ai.model) {
                    BigButton(
                        "Guardar modelo",
                        Icons.Filled.Save,
                        onClick = { vm.saveGeminiModel(modelDraft) },
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                }
            }

            SectionCard(s.backupSection) {
                Text(
                    "Exporta o importa tus correcciones de géneros, subgéneros, país, idioma, década y estado de ánimo en JSON (nunca incluye tu clave API).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (backupMsg != null) {
                    Text(backupMsg!!, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(s.exportBtn, Icons.Filled.Upload, onClick = onExportCorrections,
                        modifier = Modifier.weight(1f), tonal = true)
                    BigButton(s.importBtn, Icons.Filled.Download, onClick = onImportCorrections,
                        modifier = Modifier.weight(1f), tonal = true)
                }
            }

            SectionCard(s.batterySection) {
                Text(
                    if (ignoringBattery) "Batería sin restricciones activada."
                    else "Para que la música no se corte con la pantalla apagada, pon la batería de Mi DJ en «Sin restricciones».",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!ignoringBattery) {
                    BigButton("Abrir ajuste de batería", Icons.Filled.BatteryChargingFull, onClick = {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(Uri.parse("package:${context.packageName}"))
                        runCatching { context.startActivity(intent) }.onFailure {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }, modifier = Modifier.fillMaxWidth(), tonal = true)
                }
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}
