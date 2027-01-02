package com.midj.app.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.filled.Rule
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.midj.app.ai.ModelInstallStatus
import com.midj.app.ai.ModelSlotState
import com.midj.app.ai.OnnxModelSlot
import com.midj.app.data.AppFontScale
import com.midj.app.data.AppLanguage
import com.midj.app.data.CoverStyle
import com.midj.app.data.KaraokeDefaultMode
import com.midj.app.data.OnnxAcceleratorMode
import com.midj.app.data.SeparationProfile
import com.midj.core.theme.AccentMode
import kotlin.math.roundToInt

/**
 * Pantalla de Ajustes reorganizada en 4 bloques claros (Pulsar v1.3–v1.6):
 *  1. Apariencia y Tema
 *  2. Reproducción y Notificaciones
 *  3. Karaoke y Letras (incluye Motores IA Offline ONNX y caché LRU de stems)
 *  4. Biblioteca y Clasificación
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onPickFolder: () -> Unit,
    onExportCorrections: () -> Unit,
    onImportCorrections: () -> Unit,
    onImportVocalOnnx: () -> Unit,
    onImportCtcOnnx: () -> Unit = {},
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
    val lyricsCacheCount by vm.lyricsCacheCount.collectAsState()
    val ai by vm.aiSettings.collectAsState()
    val offlineAi by vm.offlineAiSettings.collectAsState()
    val aiModels by vm.aiModels.collectAsState()
    val stemCache by vm.stemCache.collectAsState()
    val aiDiagnosticsReport by vm.aiDiagnosticsReport.collectAsState()
    val vocalSepState by vm.vocalSeparation.collectAsState()
    val forcedAlignState by vm.forcedAlignment.collectAsState()
    val appearance by vm.appearance.collectAsState()
    val dspState by vm.equalizer.state.collectAsState()
    val backupMsg by vm.backupStatus.collectAsState()
    val reevalBusy by vm.offlineReevalBusy.collectAsState()
    val reevalMsg by vm.offlineReevalMessage.collectAsState()

    var apiKeyDraft by remember { mutableStateOf("") }
    var modelDraft by remember(ai.model) { mutableStateOf(ai.model) }
    var mbContactDraft by remember(ai.mbContact) { mutableStateOf(ai.mbContact) }
    var showAdvancedClassification by rememberSaveable { mutableStateOf(false) }
    var showClearLyricsDialog by remember { mutableStateOf(false) }
    var showClearStemsDialog by remember { mutableStateOf(false) }
    var showAiLogsDialog by remember { mutableStateOf(false) }

    val pm = context.getSystemService(PowerManager::class.java)
    val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(s.settingsTitle) })
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ================================================================
            // 1. APARIENCIA Y TEMA
            // ================================================================
            PulsarSettingsBlock(
                title = "Apariencia y Tema",
                subtitle = "Color de acento unificado, negro puro AMOLED y tipografía",
                icon = Icons.Filled.Palette,
            ) {
                Text("Color de acento", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "En modo Dinámico se adapta suavemente a cada carátula con contraste garantizado.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AccentMode.entries.forEach { mode ->
                        AccentOptionChip(
                            mode = mode,
                            selected = appearance.accentMode == mode,
                            onClick = { vm.setAccentMode(mode) },
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsSwitchRow(
                    title = "Negro Puro AMOLED",
                    subtitle = "Fondo #000000 real para pantallas OLED con máximo ahorro y contraste.",
                    checked = appearance.amoledPureBlack,
                    onCheckedChange = vm::setAmoledPureBlack,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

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

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsSwitchRow(
                    title = s.visualizerSettingTitle,
                    subtitle = s.visualizerSettingDesc,
                    checked = appearance.visualizerEnabled,
                    onCheckedChange = vm::setVisualizerEnabled,
                )

                SettingsSwitchRow(
                    title = s.advancedFiltersTitle,
                    subtitle = s.advancedFiltersDesc,
                    checked = appearance.advancedFiltersDefault,
                    onCheckedChange = vm::setAdvancedFiltersDefault,
                )
            }

            // ================================================================
            // 2. REPRODUCCIÓN Y NOTIFICACIONES
            // ================================================================
            PulsarSettingsBlock(
                title = "Reproducción y Notificaciones",
                subtitle = "Controles multimedia Media3, motor DSP de 15 bandas y segundo plano",
                icon = Icons.Filled.NotificationsActive,
            ) {
                SettingsSwitchRow(
                    title = "Controles extra en notificación",
                    subtitle = "Muestra los botones Aleatorio y Repetir junto a Anterior, Pausa y Siguiente.",
                    checked = appearance.notificationExtraControls,
                    onCheckedChange = vm::setNotificationExtraControls,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                val dspCfg = dspState.config
                val presetName = if (s.isEnglish) dspCfg.preset.labelEn else dspCfg.preset.labelEs
                Text(
                    if (dspCfg.enabled) {
                        "DSP 32-bit Float activo · Perfil: $presetName · Limitador: ${if (dspCfg.limiterEnabled) "ON" else "OFF"}"
                    } else {
                        "DSP en bypass (audio original). Ajusta 15 bandas, Graves, Agudos y Limitador."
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

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    if (ignoringBattery) "Segundo plano óptimo: batería sin restricciones activada."
                    else "Para evitar cortes con la pantalla apagada en HyperOS, pon la batería de Pulsar en «Sin restricciones».",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ignoringBattery) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!ignoringBattery) {
                    BigButton(
                        "Configurar batería sin restricciones",
                        Icons.Filled.BatteryChargingFull,
                        onClick = {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                .setData(Uri.parse("package:${context.packageName}"))
                            runCatching { context.startActivity(intent) }.onFailure {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                }
            }

            // ================================================================
            // 3. KARAOKE Y LETRAS
            // ================================================================
            PulsarSettingsBlock(
                title = "Karaoke y Letras",
                subtitle = "Comportamiento al abrir letras, pantalla activa y caché local",
                icon = MiDjIcons.Lyrics,
            ) {
                Text("Modo predeterminado", style = MaterialTheme.typography.bodyLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KaraokeDefaultMode.entries.forEach { kMode ->
                        FilterChip(
                            selected = appearance.karaokeDefaultMode == kMode,
                            onClick = { vm.setKaraokeDefaultMode(kMode) },
                            label = { Text(kMode.labelEs) },
                        )
                    }
                }

                SettingsSwitchRow(
                    title = "Mantener pantalla encendida al cantar",
                    subtitle = "Evita que el teléfono se bloquee mientras sigues la letra en Karaoke.",
                    checked = appearance.karaokeKeepScreenOn,
                    onCheckedChange = vm::setKaraokeKeepScreenOn,
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Sensibilidad inicial del micrófono", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${appearance.karaokeMicSensitivity} %",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        "Nivel base de ganancia del micrófono al activar el modo Estudio.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = appearance.karaokeMicSensitivity.toFloat(),
                        onValueChange = { vm.setKaraokeMicSensitivity(it.roundToInt()) },
                        valueRange = 0f..100f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SettingsSwitchRow(
                    title = "Barrido guiado por voz (DSP)",
                    subtitle = "Modula el barrido del verso en tiempo real según la actividad vocal de la canción (100 % sin conexión).",
                    checked = appearance.karaokeElasticSweep,
                    onCheckedChange = vm::setKaraokeElasticSweep,
                )

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Compensación Bluetooth (ms)", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "${appearance.karaokeBluetoothLatencyMs} ms",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Text(
                        "Retraso compensado automáticamente al comparar tu afinación usando audífonos Bluetooth A2DP.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = appearance.karaokeBluetoothLatencyMs.toFloat(),
                        onValueChange = { raw ->
                            val snapped = ((raw / 5f).roundToInt() * 5).coerceIn(0, 350)
                            vm.setKaraokeBluetoothLatencyMs(snapped)
                        },
                        valueRange = 0f..350f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Tarjeta «Motores IA Offline (ONNX)» — descarga única bajo demanda, nunca en el APK
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF0A0D10),
                    border = BorderStroke(1.dp, Color(0xFF1F2429)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Column {
                                    Text(
                                        "Motores IA Offline (ONNX)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        "Se descargan una sola vez a tu teléfono. Jamás modifican tus archivos .flac.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Surface(
                                onClick = { showAiLogsDialog = true },
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF0F1215),
                                border = BorderStroke(1.dp, Color(0xFF1F2429)),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = ">_",
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = "Logs IA",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }

                        aiModels.forEach { slotState ->
                            OnnxModelSlotCard(
                                state = slotState,
                                onDownload = { vm.downloadAiModel(slotState.slot) },
                                onCancel = { vm.cancelAiModelDownload(slotState.slot) },
                                onDelete = { vm.deleteAiModel(slotState.slot) },
                                onImportLocal = when (slotState.slot) {
                                    OnnxModelSlot.VOCAL_SEPARATOR -> onImportVocalOnnx
                                    OnnxModelSlot.WORD_ALIGNER_CTC -> onImportCtcOnnx
                                },
                            )
                        }

                        HorizontalDivider(color = Color(0xFF1F2429))

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Perfil de separación",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "Controla el solapamiento (overlap) entre bloques de UVR-MDX-NET: menor overlap procesa más rápido; mayor overlap reduce artefactos en bordes.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                SeparationProfile.entries.forEach { profile ->
                                    FilterChip(
                                        selected = offlineAi.separationProfile == profile,
                                        onClick = { vm.setSeparationProfile(profile) },
                                        label = { Text("${profile.labelEs} (${profile.overlapLabel})") },
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = Color(0xFF1F2429))

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Acelerador ONNX",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                offlineAi.onnxAccelerator.descriptionEs,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                OnnxAcceleratorMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = offlineAi.onnxAccelerator == mode,
                                        onClick = { vm.setOnnxAccelerator(mode) },
                                        label = {
                                            Text(
                                                if (mode == OnnxAcceleratorMode.XNNPACK_PURE) {
                                                    "${mode.labelEs} · Rec."
                                                } else {
                                                    "${mode.labelEs} · Exp."
                                                }
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = Color(0xFF1F2429))

                        SettingsSwitchRow(
                            title = "Auto-sincronizar letra al preparar pista",
                            subtitle = "Al terminar la separación vocal, ejecuta automáticamente el alineador CTC palabra por palabra si está descargado.",
                            checked = offlineAi.autoSyncLyricsOnPrepare,
                            onCheckedChange = vm::setAutoSyncLyricsOnPrepare,
                        )

                        HorizontalDivider(color = Color(0xFF1F2429))

                        Text(
                            if (stemCache.songCount == 0) {
                                "Pistas separadas en caché: 0/${stemCache.maxSongs} (LRU automático)."
                            } else {
                                "Pistas separadas en caché: ${stemCache.songCount}/${stemCache.maxSongs} canciones · ${stemCache.sizeMbLabel} (LRU automático)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        BigButton(
                            "Limpiar pistas separadas (${stemCache.songCount})",
                            Icons.Filled.DeleteSweep,
                            onClick = { if (stemCache.songCount > 0) showClearStemsDialog = true },
                            modifier = Modifier.fillMaxWidth(),
                            tonal = true,
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text(
                    if (lyricsCacheCount == 0) "No hay letras guardadas en caché local."
                    else "Letras guardadas en caché local: $lyricsCacheCount (disponibles sin internet).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                BigButton(
                    "Limpiar caché de letras ($lyricsCacheCount)",
                    Icons.Filled.DeleteSweep,
                    onClick = { if (lyricsCacheCount > 0) showClearLyricsDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    tonal = true,
                )
            }

            // ================================================================
            // 4. BIBLIOTECA Y CLASIFICACIÓN
            // ================================================================
            PulsarSettingsBlock(
                title = "Biblioteca y Clasificación",
                subtitle = "Carpetas de solo lectura, importación .txt y clasificación inteligente",
                icon = Icons.Filled.LibraryMusic,
            ) {
                Text(
                    if (folder == null) "Ninguna carpeta elegida."
                    else "Carpeta vinculada: " + Uri.decode(folder).substringAfterLast(':'),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    "Canciones: $count · Clasificadas: $classifiedCount · Por revisar: $reviewCount. Pulsar nunca modifica ni borra tus archivos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (scan.message != null) {
                    Text(
                        scan.message!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(
                        "Carpeta",
                        Icons.Filled.FolderOpen,
                        onClick = onPickFolder,
                        modifier = Modifier.weight(1f),
                    )
                    if (folder != null) {
                        BigButton(
                            if (scan.running) "${scan.done}/${scan.total}…" else "Reescanear",
                            Icons.Filled.Refresh,
                            onClick = { if (!scan.running) vm.rescan() },
                            modifier = Modifier.weight(1f),
                            tonal = true,
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text("Clasificación en texto plano (.txt)", style = MaterialTheme.typography.bodyLarge)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(
                        "Exportar .txt",
                        Icons.AutoMirrored.Filled.ListAlt,
                        onClick = onOpenBulkExport,
                        modifier = Modifier.weight(1f),
                        tonal = true,
                    )
                    BigButton(
                        "Importar .txt",
                        Icons.Filled.ContentPaste,
                        onClick = onOpenBulkImport,
                        modifier = Modifier.weight(1f),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (classify.running) {
                    ClassifyProgressCard(classify, onCancel = vm::cancelClassification)
                } else {
                    if (classify.message != null) {
                        Text(
                            classify.message!!,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    BigButton(
                        s.classifyNowFree,
                        Icons.Filled.AutoAwesome,
                        onClick = { vm.startClassification(useNetwork = true) },
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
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
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(
                        "Exclusiones",
                        Icons.Filled.Block,
                        onClick = onOpenExclusions,
                        modifier = Modifier.weight(1f),
                        tonal = true,
                    )
                    BigButton(
                        "Registro",
                        Icons.Filled.Description,
                        onClick = onOpenRunLog,
                        modifier = Modifier.weight(1f),
                        tonal = true,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Text("Respaldo completo de correcciones (.json)", style = MaterialTheme.typography.bodyLarge)
                if (backupMsg != null) {
                    Text(
                        backupMsg!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton(
                        s.exportBtn,
                        Icons.Filled.Upload,
                        onClick = onExportCorrections,
                        modifier = Modifier.weight(1f),
                        tonal = true,
                    )
                    BigButton(
                        s.importBtn,
                        Icons.Filled.Download,
                        onClick = onImportCorrections,
                        modifier = Modifier.weight(1f),
                        tonal = true,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                // Sección plegable para MusicBrainz User-Agent e IA opcional (Gemini)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { showAdvancedClassification = !showAdvancedClassification }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Opciones avanzadas (MusicBrainz y Gemini opcional)",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            if (ai.enabled) "Gemini activo · Modelo: ${ai.model}"
                            else "Gemini desactivado (la app funciona 100 % sin clave API)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        if (showAdvancedClassification) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

                if (showAdvancedClassification) {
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

                    SettingsSwitchRow(
                        title = "Usar IA en canciones difíciles",
                        subtitle = "Requiere clave guardada e internet. Sin ella todo funciona con reglas y cascada gratuita.",
                        checked = ai.enabled,
                        onCheckedChange = vm::setAiEnabled,
                    )

                    Text(
                        if (ai.hasApiKey) "Clave API guardada y cifrada (Android Keystore)."
                        else "No hay clave API guardada.",
                        style = MaterialTheme.typography.bodySmall,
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
            }

            Spacer(Modifier.height(12.dp))
        }
    }

    if (showAiLogsDialog) {
        AiDiagnosticsConsoleDialog(
            report = aiDiagnosticsReport,
            isRunning = vocalSepState.running || forcedAlignState.running,
            onClear = vm::clearAiDiagnostics,
            onDismiss = { showAiLogsDialog = false },
        )
    }

    if (showClearLyricsDialog) {
        AlertDialog(
            onDismissRequest = { showClearLyricsDialog = false },
            title = { Text("¿Limpiar caché de letras?") },
            text = {
                Text(
                    "Se eliminarán las $lyricsCacheCount letras guardadas en caché local. No afecta tus archivos .lrc ni tus canciones.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.clearAllLyricsCache()
                        showClearLyricsDialog = false
                    },
                ) { Text("Limpiar") }
            },
            dismissButton = {
                TextButton(onClick = { showClearLyricsDialog = false }) { Text("Cancelar") }
            },
        )
    }

    if (showClearStemsDialog) {
        AlertDialog(
            onDismissRequest = { showClearStemsDialog = false },
            title = { Text("¿Limpiar pistas separadas?") },
            text = {
                Text(
                    "Se eliminarán las ${stemCache.songCount} pistas separadas (${stemCache.sizeMbLabel}) de la caché privada. Tus archivos originales .flac nunca se tocan.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.clearAllSeparatedStems()
                        showClearStemsDialog = false
                    },
                ) { Text("Limpiar") }
            },
            dismissButton = {
                TextButton(onClick = { showClearStemsDialog = false }) { Text("Cancelar") }
            },
        )
    }
}

@Composable
private fun PulsarSettingsBlock(
    title: String,
    subtitle: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, null, tint = accent, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = accent,
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun AccentOptionChip(
    mode: AccentMode,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val activeAccent = MaterialTheme.colorScheme.primary
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) activeAccent else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(
                        if (mode.fixedArgb != null) Brush.linearGradient(listOf(Color(mode.fixedArgb!!), Color(mode.fixedArgb!!)))
                        else Brush.sweepGradient(
                            listOf(
                                Color(0xFF22E568),
                                Color(0xFF00E5FF),
                                Color(0xFFFF5A5F),
                                Color(0xFFFFB300),
                                Color(0xFF22E568),
                            )
                        )
                    )
                    .border(
                        width = if (selected) 1.5.dp else 0.75.dp,
                        color = Color.White.copy(alpha = if (selected) 0.9f else 0.35f),
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        Icons.Filled.Check,
                        null,
                        tint = Color.Black,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
            Text(
                mode.labelEs,
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun OnnxModelSlotCard(
    state: ModelSlotState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onImportLocal: (() -> Unit)?,
) {
    val accent = MaterialTheme.colorScheme.primary
    val (badgeText, badgeColor) = when (state.status) {
        ModelInstallStatus.READY -> "Listo offline" to accent
        ModelInstallStatus.DOWNLOADING -> "Descargando ${(state.progress * 100f).roundToInt()} %" to accent
        ModelInstallStatus.VERIFYING -> "Verificando ONNX…" to accent
        ModelInstallStatus.COMING_SOON -> "Parte 2" to MaterialTheme.colorScheme.onSurfaceVariant
        ModelInstallStatus.ERROR -> "Error" to Color(0xFFFF5A5F)
        ModelInstallStatus.NOT_DOWNLOADED -> "No descargado" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF0F1215),
        border = BorderStroke(
            1.dp,
            if (state.status == ModelInstallStatus.READY) accent.copy(alpha = 0.45f) else Color(0xFF1F2429),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.slot.titleEs,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = badgeColor.copy(alpha = 0.16f),
                    border = BorderStroke(0.75.dp, badgeColor.copy(alpha = 0.6f)),
                ) {
                    Text(
                        text = badgeText,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }

            Text(
                text = "${state.slot.descriptionEs} (${state.sizeMbLabel})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.status == ModelInstallStatus.DOWNLOADING || state.status == ModelInstallStatus.VERIFYING) {
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    color = accent,
                    trackColor = Color(0xFF1F2429),
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                )
            }

            if (state.errorMessage != null) {
                Text(
                    text = state.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFFF5A5F),
                )
            }

            when (state.status) {
                ModelInstallStatus.NOT_DOWNLOADED, ModelInstallStatus.ERROR -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BigButton(
                            text = "Descargar (${state.sizeMbLabel})",
                            icon = Icons.Filled.Download,
                            onClick = onDownload,
                            modifier = Modifier.weight(1f),
                        )
                        if (onImportLocal != null) {
                            BigButton(
                                text = "Archivo .onnx",
                                icon = Icons.Filled.FolderOpen,
                                onClick = onImportLocal,
                                modifier = Modifier.weight(0.85f),
                                tonal = true,
                            )
                        }
                    }
                }
                ModelInstallStatus.DOWNLOADING, ModelInstallStatus.VERIFYING -> {
                    BigButton(
                        text = "Cancelar descarga",
                        icon = Icons.Filled.Close,
                        onClick = onCancel,
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                }
                ModelInstallStatus.READY -> {
                    BigButton(
                        text = "Eliminar modelo (${state.sizeMbLabel})",
                        icon = Icons.Filled.Delete,
                        onClick = onDelete,
                        modifier = Modifier.fillMaxWidth(),
                        tonal = true,
                    )
                }
                ModelInstallStatus.COMING_SOON -> Unit
            }
        }
    }
}
