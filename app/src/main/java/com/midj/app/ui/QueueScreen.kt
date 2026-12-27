package com.midj.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.midj.app.playback.PlayerConnection

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(player: PlayerConnection, onBack: () -> Unit) {
    val state by player.state.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cola (${state.queue.size})") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver")
                    }
                },
                actions = {
                    if (state.queue.isNotEmpty()) {
                        IconButton(onClick = player::clearQueue, modifier = Modifier.size(56.dp)) {
                            Icon(Icons.Filled.DeleteSweep, "Vaciar cola")
                        }
                    }
                },
            )
        },
    ) { pad ->
        if (state.queue.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Text("La cola está vacía.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(state.queue, key = { "${it.index}-${it.mediaId}" }) { e ->
                val current = e.index == state.currentIndex
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 68.dp)
                        .clickable { player.jumpTo(e.index) }
                        .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            e.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            e.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(
                        onClick = { player.move(e.index, e.index - 1) },
                        enabled = e.index > 0,
                        modifier = Modifier.size(48.dp),
                    ) { Icon(Icons.Filled.ArrowUpward, "Subir") }
                    IconButton(
                        onClick = { player.move(e.index, e.index + 1) },
                        enabled = e.index < state.queue.lastIndex,
                        modifier = Modifier.size(48.dp),
                    ) { Icon(Icons.Filled.ArrowDownward, "Bajar") }
                    IconButton(
                        onClick = { player.remove(e.index) },
                        modifier = Modifier.size(48.dp),
                    ) { Icon(Icons.Filled.Close, "Quitar") }
                }
            }
        }
    }
}
