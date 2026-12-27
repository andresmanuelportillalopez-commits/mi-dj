package com.midj.app.ui

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: MainViewModel,
    onPickFolder: () -> Unit,
    onOpenDateReview: () -> Unit,
) {
    val context = LocalContext.current
    val folder by vm.folderUri.collectAsState()
    val scan by vm.scan.collectAsState()
    val count by vm.trackCount.collectAsState()
    val reviewCount by vm.decadeReviewCount.collectAsState()
    val pm = context.getSystemService(PowerManager::class.java)
    val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Ajustes") })
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SectionCard("Carpeta de música (solo lectura)") {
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

            SectionCard("Fechas por revisar") {
                Text(
                    "$reviewCount canciones sin fecha válida o con indicios de reedición/recopilación.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (reviewCount > 0) {
                    BigButton("Ver lista ($reviewCount)", Icons.Filled.Warning, onClick = onOpenDateReview,
                        modifier = Modifier.fillMaxWidth(), tonal = true)
                }
            }

            SectionCard("Segundo plano (HyperOS / Xiaomi)") {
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
