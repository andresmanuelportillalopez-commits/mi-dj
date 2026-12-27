package com.midj.app

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.midj.app.ui.EqualizerScreen
import com.midj.app.ui.LibraryScreen
import com.midj.app.ui.MainViewModel
import com.midj.app.ui.MiniPlayer
import com.midj.app.ui.PlayerScreen
import com.midj.app.ui.QueueScreen
import com.midj.app.ui.SettingsScreen
import com.midj.app.ui.TrackListDetailScreen
import com.midj.app.ui.theme.MiDjTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MiDjTheme {
                MiDjRoot()
            }
        }
    }
}

@Composable
private fun MiDjRoot(vm: MainViewModel = viewModel()) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "library"
    val playerState by vm.player.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.onFolderPicked(uri)
    }

    val showChrome = route == "library" || route == "settings" ||
        route.startsWith("artist/") || route.startsWith("album") || route == "date_review"

    Scaffold(
        bottomBar = {
            if (showChrome) {
                Column {
                    MiniPlayer(
                        state = playerState,
                        onOpen = { nav.navigate("player") },
                        onToggle = vm.player::togglePlay,
                        onNext = vm.player::next,
                    )
                    NavigationBar {
                        NavigationBarItem(
                            selected = route != "settings",
                            onClick = {
                                nav.navigate("library") {
                                    popUpTo("library") { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            icon = { Icon(Icons.Filled.LibraryMusic, null) },
                            label = { Text("Biblioteca") },
                        )
                        NavigationBarItem(
                            selected = route == "settings",
                            onClick = {
                                nav.navigate("settings") {
                                    popUpTo("library") { inclusive = false }
                                    launchSingleTop = true
                                }
                            },
                            icon = { Icon(Icons.Filled.Settings, null) },
                            label = { Text("Ajustes") },
                        )
                    }
                }
            }
        },
    ) { pad ->
        NavHost(nav, startDestination = "library", modifier = Modifier.fillMaxSize().padding(pad)) {
            composable("library") {
                LibraryScreen(
                    vm = vm,
                    onPickFolder = { pickFolder.launch(null) },
                    onOpenArtist = { id -> nav.navigate("artist/$id") },
                    onOpenAlbum = { album, artist ->
                        val a = Uri.encode(album)
                        val aa = Uri.encode(artist ?: "")
                        nav.navigate("album?a=$a&aa=$aa")
                    },
                )
            }
            composable("artist/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                var name by remember(id) { mutableStateOf("") }
                LaunchedEffect(id) { name = vm.artistName(id) }
                val tracks by remember(id) { vm.tracksOfArtist(id) }.collectAsState(emptyList())
                TrackListDetailScreen(
                    title = name.ifEmpty { "Artista" },
                    subtitle = "${tracks.size} canciones (incluye colaboraciones)",
                    tracks = tracks,
                    vm = vm,
                    onBack = { nav.popBackStack() },
                )
            }
            composable(
                "album?a={a}&aa={aa}",
                arguments = listOf(
                    navArgument("a") { type = NavType.StringType; defaultValue = "" },
                    navArgument("aa") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                val album = Uri.decode(entry.arguments?.getString("a") ?: "")
                val aa = Uri.decode(entry.arguments?.getString("aa") ?: "").ifEmpty { null }
                val tracks by remember(album, aa) { vm.tracksOfAlbum(album, aa) }.collectAsState(emptyList())
                TrackListDetailScreen(
                    title = album,
                    subtitle = aa,
                    tracks = tracks,
                    vm = vm,
                    onBack = { nav.popBackStack() },
                )
            }
            composable("date_review") {
                val tracks by vm.decadeReviewTracks.collectAsState(emptyList())
                TrackListDetailScreen(
                    title = "Fechas por revisar",
                    subtitle = "${tracks.size} canciones (reedición, recopilación o sin DATE)",
                    tracks = tracks,
                    vm = vm,
                    onBack = { nav.popBackStack() },
                    extraSubtitle = { t ->
                        listOfNotNull(t.date?.let { "DATE: $it" }, t.decadeReview).joinToString(" · ")
                            .ifEmpty { null }
                    },
                )
            }
            composable("settings") {
                SettingsScreen(
                    vm = vm,
                    onPickFolder = { pickFolder.launch(null) },
                    onOpenDateReview = { nav.navigate("date_review") },
                )
            }
            composable("player") {
                PlayerScreen(
                    player = vm.player,
                    onBack = { nav.popBackStack() },
                    onOpenQueue = { nav.navigate("queue") },
                    onOpenEq = { nav.navigate("eq") },
                )
            }
            composable("queue") {
                QueueScreen(player = vm.player, onBack = { nav.popBackStack() })
            }
            composable("eq") {
                EqualizerScreen(eq = vm.equalizer, onBack = { nav.popBackStack() })
            }
        }
    }
}
