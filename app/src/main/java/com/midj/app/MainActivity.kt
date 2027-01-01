package com.midj.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.midj.app.data.TrackEntity
import com.midj.app.ui.BulkExportScreen
import com.midj.app.ui.BulkImportScreen
import com.midj.app.ui.DjScreen
import com.midj.app.ui.EqualizerScreen
import com.midj.app.ui.ExcludeTrackDialog
import com.midj.app.ui.ExclusionsScreen
import com.midj.app.ui.LibraryScreen
import com.midj.app.ui.LocalAppStrings
import com.midj.app.ui.LyricsScreen
import com.midj.app.ui.MainViewModel
import com.midj.app.ui.MiniPlayer
import com.midj.app.ui.PlayerScreen
import com.midj.app.ui.QueueScreen
import com.midj.app.ui.ReviewScreen
import com.midj.app.ui.RunLogScreen
import com.midj.app.ui.SettingsScreen
import com.midj.app.ui.TrackClassifyScreen
import com.midj.app.ui.TrackListDetailScreen
import com.midj.app.ui.appStringsFor
import com.midj.app.ui.theme.ArtworkAccentExtractor
import com.midj.app.ui.theme.PulsarTheme
import com.midj.core.theme.AccentColorMath
import com.midj.core.theme.AccentMode
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            MiDjRoot()
        }
    }
}

@Composable
private fun MiDjRoot(vm: MainViewModel = viewModel()) {
    val appearance by vm.appearance.collectAsState()
    val playerState by vm.player.state.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val strings = remember(appearance.language) { appStringsFor(appearance.language) }

    var artworkRawArgb by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(playerState.artworkUri, appearance.accentMode) {
        val uri = playerState.artworkUri
        artworkRawArgb = if (appearance.accentMode == AccentMode.DYNAMIC && uri != null) {
            ArtworkAccentExtractor.extractVibrantArgb(context, uri)
        } else {
            null
        }
    }

    val resolvedAccentArgb = remember(appearance.accentMode, artworkRawArgb) {
        AccentColorMath.resolveAccentArgb(appearance.accentMode, artworkRawArgb)
    }

    CompositionLocalProvider(LocalAppStrings provides strings) {
        PulsarTheme(
            accentArgb = resolvedAccentArgb,
            amoledPureBlack = appearance.amoledPureBlack,
            fontScale = appearance.fontScale,
        ) {
            MiDjContent(vm = vm)
        }
    }
}

@Composable
private fun MiDjContent(vm: MainViewModel) {
    val s = LocalAppStrings.current
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "dj"
    val playerState by vm.player.state.collectAsState()
    val reviewCount by vm.reviewCount.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var excludeTarget by remember { mutableStateOf<TrackEntity?>(null) }

    LaunchedEffect(Unit) {
        vm.events.collect { ev ->
            val res = snackbar.showSnackbar(
                message = ev.message,
                actionLabel = if (ev.undoExclusionType != null) (if (s.isEnglish) "Undo" else "Deshacer") else null,
                duration = SnackbarDuration.Short,
            )
            if (res == SnackbarResult.ActionPerformed && ev.undoExclusionType != null && ev.undoExclusionValue != null) {
                vm.undoExclusion(ev.undoExclusionType, ev.undoExclusionValue)
            }
        }
    }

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

    val exportCorrections = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> if (uri != null) vm.exportCorrectionsTo(uri) }

    val importCorrections = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.importCorrectionsFrom(uri) }

    val saveBulkExportTxt = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri -> if (uri != null) vm.saveBulkExportTxtTo(uri) }

    val loadBulkImportTxt = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) vm.loadBulkImportTxtFrom(uri) }

    val importVocalOnnx = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importLocalAiModel(com.midj.app.ai.OnnxModelSlot.VOCAL_SEPARATOR, uri)
    }

    val importCtcOnnx = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) vm.importLocalAiModel(com.midj.app.ai.OnnxModelSlot.WORD_ALIGNER_CTC, uri)
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) vm.djQuery.value = spoken
        }
    }

    fun launchVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (s.isEnglish) "en-US" else "es-PE")
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PROMPT, s.queryPlaceholder)
        }
        runCatching { voiceLauncher.launch(intent) }.onFailure {
            scope.launch {
                snackbar.showSnackbar(
                    if (s.isEnglish) "Voice recognition is not available on this phone."
                    else "No hay reconocimiento de voz disponible en este teléfono."
                )
            }
        }
    }

    val showChrome = route == "dj" || route == "library" || route == "review" || route == "settings" ||
        route.startsWith("artist/") || route.startsWith("album")

    fun goTop(dest: String) {
        nav.navigate(dest) {
            popUpTo("dj") { inclusive = false }
            launchSingleTop = true
        }
    }

    // contentWindowInsets = WindowInsets(0) elimina el doble relleno superior entre Scaffold y TopAppBar.
    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (showChrome) {
                Column {
                    MiniPlayer(
                        state = playerState,
                        onOpen = { nav.navigate("player") },
                        onToggle = vm.player::togglePlay,
                        onNext = vm.player::next,
                    )
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        NavigationBarItem(
                            selected = route == "dj",
                            onClick = { goTop("dj") },
                            icon = { Icon(com.midj.app.ui.MiDjIcons.TabDj, null) },
                            label = { Text(s.navDj) },
                        )
                        NavigationBarItem(
                            selected = route == "library" || route.startsWith("artist/") || route.startsWith("album"),
                            onClick = { goTop("library") },
                            icon = { Icon(com.midj.app.ui.MiDjIcons.TabLibrary, null) },
                            label = { Text(s.navLibrary) },
                        )
                        NavigationBarItem(
                            selected = route == "review",
                            onClick = { goTop("review") },
                            icon = {
                                BadgedBox(badge = {
                                    if (reviewCount > 0) {
                                        Badge { Text(if (reviewCount > 999) "999+" else "$reviewCount") }
                                    }
                                }) {
                                    Icon(com.midj.app.ui.MiDjIcons.TabReview, null)
                                }
                            },
                            label = { Text(s.navReview) },
                        )
                        NavigationBarItem(
                            selected = route == "settings",
                            onClick = { goTop("settings") },
                            icon = { Icon(com.midj.app.ui.MiDjIcons.TabSettings, null) },
                            label = { Text(s.navSettings) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        NavHost(
            nav,
            startDestination = "dj",
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = pad.calculateBottomPadding()),
        ) {
            composable("dj") {
                DjScreen(
                    vm = vm,
                    onVoiceInput = ::launchVoice,
                    onOpenExclusions = { nav.navigate("exclusions") },
                    onOpenTrackClassify = { id -> nav.navigate("track_classify/$id") },
                    onRequestExclude = { t -> excludeTarget = t },
                )
            }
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
                    onOpenTrackClassify = { id -> nav.navigate("track_classify/$id") },
                    onRequestExclude = { t -> excludeTarget = t },
                )
            }
            composable("review") {
                ReviewScreen(
                    vm = vm,
                    onOpenTrack = { id -> nav.navigate("track_classify/$id") },
                    onOpenRunLog = { nav.navigate("run_log") },
                )
            }
            composable("track_classify/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                TrackClassifyScreen(
                    trackId = id,
                    vm = vm,
                    onBack = { nav.popBackStack() },
                )
            }
            composable("exclusions") {
                ExclusionsScreen(vm = vm, onBack = { nav.popBackStack() })
            }
            composable("run_log") {
                RunLogScreen(vm = vm, onBack = { nav.popBackStack() })
            }
            composable("artist/{id}", arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                val id = entry.arguments!!.getLong("id")
                var name by remember(id) { mutableStateOf("") }
                LaunchedEffect(id) { name = vm.artistName(id) }
                val tracks by remember(id) { vm.tracksOfArtist(id) }.collectAsState(emptyList())
                TrackListDetailScreen(
                    title = name.ifEmpty { s.artistsLabel },
                    subtitle = if (s.isEnglish) "${tracks.size} tracks (includes collaborations)"
                    else "${tracks.size} canciones (incluye colaboraciones)",
                    tracks = tracks,
                    vm = vm,
                    onBack = { nav.popBackStack() },
                    onOpenTrackClassify = { tid -> nav.navigate("track_classify/$tid") },
                    onRequestExclude = { t -> excludeTarget = t },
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
                    onOpenTrackClassify = { tid -> nav.navigate("track_classify/$tid") },
                    onRequestExclude = { t -> excludeTarget = t },
                )
            }
            composable("settings") {
                SettingsScreen(
                    vm = vm,
                    onPickFolder = { pickFolder.launch(null) },
                    onExportCorrections = { exportCorrections.launch("pulsar-correcciones.json") },
                    onImportCorrections = { importCorrections.launch(arrayOf("application/json", "*/*")) },
                    onImportVocalOnnx = { importVocalOnnx.launch(arrayOf("*/*")) },
                    onImportCtcOnnx = { importCtcOnnx.launch(arrayOf("*/*")) },
                    onOpenBulkExport = { nav.navigate("bulk_export") },
                    onOpenBulkImport = { nav.navigate("bulk_import") },
                    onOpenEq = { nav.navigate("eq") },
                    onOpenRunLog = { nav.navigate("run_log") },
                    onOpenExclusions = { nav.navigate("exclusions") },
                )
            }
            composable("bulk_export") {
                BulkExportScreen(
                    vm = vm,
                    onSaveTxt = { saveBulkExportTxt.launch("pulsar-artistas-ia.txt") },
                    onBack = { nav.popBackStack() },
                )
            }
            composable("bulk_import") {
                BulkImportScreen(
                    vm = vm,
                    onLoadTxt = { loadBulkImportTxt.launch(arrayOf("text/plain", "*/*")) },
                    onBack = { nav.popBackStack() },
                )
            }
            composable("player") {
                PlayerScreen(
                    vm = vm,
                    onBack = { nav.popBackStack() },
                    onOpenQueue = { nav.navigate("queue") },
                    onOpenEq = { nav.navigate("eq") },
                    onOpenLyrics = { nav.navigate("lyrics") },
                )
            }
            composable("lyrics") {
                LyricsScreen(
                    vm = vm,
                    onBack = { nav.popBackStack() },
                    onOpenSettings = { goTop("settings") },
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

    excludeTarget?.let { target ->
        ExcludeTrackDialog(
            track = target,
            trackWithClass = vm.trackWithClassSnapshot(target.id),
            onDismiss = { excludeTarget = null },
            onExclude = vm::addExclusion,
        )
    }
}
