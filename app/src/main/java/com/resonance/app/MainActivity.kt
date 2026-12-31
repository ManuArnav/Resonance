package com.resonance.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.resonance.app.ui.artist.ArtistDetailScreen
import com.resonance.app.ui.artist.ArtistDetailViewModel
import com.resonance.app.ui.discover.DiscoverScreen
import com.resonance.app.ui.discover.DiscoverViewModel
import com.resonance.app.ui.library.LibraryScreen
import com.resonance.app.ui.library.LibraryViewModel
import com.resonance.app.ui.player.NowPlayingScreen
import com.resonance.app.ui.release.ReleaseDetailScreen
import com.resonance.app.ui.release.ReleaseDetailViewModel
import com.resonance.app.ui.seek.SeekScreen
import com.resonance.app.ui.seek.SeekViewModel
import com.resonance.app.ui.settings.SettingsAndCreditsScreen
import com.resonance.app.ui.settings.SettingsViewModel
import com.resonance.core.data.matching.TrackMatchingEngine
import com.resonance.core.data.model.ReleaseType
import com.resonance.core.ui.components.MiniPlayerDock
import com.resonance.core.ui.theme.ResonanceTheme
import com.resonance.core.ui.theme.extractAccentColorFromBitmap
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ResonanceRootApp()
        }
    }
}

private object Routes {
    const val LIBRARY = "library"
    const val DISCOVER = "discover"
    const val SEEK = "seek"
    const val SETTINGS = "settings"
    const val NOW_PLAYING = "now_playing"
    const val ARTIST = "artist?key={key}&name={name}&mbid={mbid}"
    const val RELEASE = "release?rgMbid={rgMbid}&artistMbid={artistMbid}&artistName={artistName}&title={title}&type={type}"

    fun artist(key: String, name: String, mbid: String?): String =
        "artist?key=${Uri.encode(key)}&name=${Uri.encode(name)}&mbid=${Uri.encode(mbid.orEmpty())}"

    fun release(
        rgMbid: String,
        artistMbid: String,
        artistName: String,
        title: String,
        type: ReleaseType,
    ): String =
        "release?rgMbid=${Uri.encode(rgMbid)}&artistMbid=${Uri.encode(artistMbid)}&artistName=${Uri.encode(artistName)}&title=${Uri.encode(title)}&type=${type.name}"
}

@Composable
fun ResonanceRootApp() {
    val libraryViewModel: LibraryViewModel = hiltViewModel()
    val discoverViewModel: DiscoverViewModel = hiltViewModel()
    val seekViewModel: SeekViewModel = hiltViewModel()
    val settingsViewModel: SettingsViewModel = hiltViewModel()
    val libraryState by libraryViewModel.uiState.collectAsStateWithLifecycle()
    val discoverState by discoverViewModel.uiState.collectAsStateWithLifecycle()
    val seekState by seekViewModel.uiState.collectAsStateWithLifecycle()
    val downloads by seekViewModel.downloads.collectAsStateWithLifecycle()
    val playerState by libraryViewModel.playerState.collectAsStateWithLifecycle()
    val prefs by libraryViewModel.preferences.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionsToRequest = remember {
        buildList {
            add(audioPermission)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        hasAudioPermission = result[audioPermission] == true
        if (hasAudioPermission) {
            libraryViewModel.rescanLibrary()
        }
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            libraryViewModel.addSafFolder(uri)
        }
    }

    val downloadFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            settingsViewModel.setDownloadFolderUri(uri)
        }
    }

    LaunchedEffect(Unit) {
        if (hasAudioPermission) {
            libraryViewModel.rescanLibrary()
        } else {
            permissionLauncher.launch(permissionsToRequest)
        }
    }

    var artworkAccent by remember { mutableStateOf<Color?>(null) }
    val currentArtworkPath = playerState.currentTrack?.artworkPath
    LaunchedEffect(currentArtworkPath) {
        artworkAccent = if (!currentArtworkPath.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(currentArtworkPath)
                    if (file.exists()) {
                        BitmapFactory.decodeFile(file.absolutePath)?.let { extractAccentColorFromBitmap(it) }
                    } else null
                }.getOrNull()
            }
        } else null
    }

    ResonanceTheme(
        themePreference = prefs.themePreference,
        useDynamicColor = prefs.useDynamicColor,
        artworkAccent = artworkAccent,
    ) {
        val showBottomChrome = currentRoute != Routes.NOW_PLAYING
        Scaffold(
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
            bottomBar = {
                if (showBottomChrome) {
                    Column {
                        playerState.currentTrack?.let { currentTrack ->
                            MiniPlayerDock(
                                title = currentTrack.title,
                                artist = currentTrack.artist,
                                localArtworkPath = currentTrack.artworkPath,
                                isPlaying = playerState.isPlaying,
                                progress = playerState.progress,
                                onTogglePlayPause = { libraryViewModel.playerController.togglePlayPause() },
                                onOpenNowPlaying = { navController.navigate(Routes.NOW_PLAYING) },
                            )
                        }
                        NavigationBar {
                            NavigationBarItem(
                                selected = currentRoute == Routes.LIBRARY,
                                onClick = {
                                    navController.navigate(Routes.LIBRARY) {
                                        launchSingleTop = true
                                        popUpTo(Routes.LIBRARY) { saveState = true }
                                    }
                                },
                                icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = "Library") },
                                label = { Text("Library") },
                            )
                            NavigationBarItem(
                                selected = currentRoute == Routes.DISCOVER,
                                onClick = {
                                    navController.navigate(Routes.DISCOVER) {
                                        launchSingleTop = true
                                    }
                                },
                                icon = { Icon(Icons.Rounded.Explore, contentDescription = "Discover") },
                                label = { Text("Discover") },
                            )
                            NavigationBarItem(
                                selected = currentRoute == Routes.SEEK,
                                onClick = {
                                    navController.navigate(Routes.SEEK) {
                                        launchSingleTop = true
                                    }
                                },
                                icon = { Icon(Icons.Rounded.Download, contentDescription = "Soulseek") },
                                label = { Text("Soulseek") },
                            )
                            NavigationBarItem(
                                selected = currentRoute == Routes.SETTINGS,
                                onClick = {
                                    navController.navigate(Routes.SETTINGS) {
                                        launchSingleTop = true
                                    }
                                },
                                icon = { Icon(Icons.Rounded.Settings, contentDescription = "Settings") },
                                label = { Text("Settings") },
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding)) {
                NavHost(
                    navController = navController,
                    startDestination = Routes.LIBRARY,
                ) {
                    composable(Routes.LIBRARY) {
                        LibraryScreen(
                            uiState = libraryState,
                            currentPlayingTrackId = playerState.currentTrack?.id,
                            hasAudioPermission = hasAudioPermission,
                            onRequestPermission = { permissionLauncher.launch(permissionsToRequest) },
                            onPickSafFolder = { safFolderLauncher.launch(null) },
                            onSelectTab = libraryViewModel::selectTab,
                            onSelectSort = libraryViewModel::selectSort,
                            onSearchQueryChange = libraryViewModel::updateSearchQuery,
                            onRescan = libraryViewModel::rescanLibrary,
                            onPlayTrack = libraryViewModel::playTrack,
                            onOpenAlbum = { album ->
                                if (!album.mbReleaseGroupId.isNullOrBlank()) {
                                    navController.navigate(
                                        Routes.release(
                                            rgMbid = album.mbReleaseGroupId!!,
                                            artistMbid = "",
                                            artistName = album.artistName,
                                            title = album.title,
                                            type = ReleaseType.ALBUM,
                                        )
                                    )
                                } else {
                                    libraryViewModel.playAlbum(album)
                                }
                            },
                            onOpenArtist = { artist ->
                                navController.navigate(
                                    Routes.artist(artist.artistKey, artist.name, artist.mbArtistId)
                                )
                            },
                            onSearchPublicCatalog = { query ->
                                discoverViewModel.searchFromExternal(query)
                                navController.navigate(Routes.DISCOVER) {
                                    launchSingleTop = true
                                }
                            },
                        )
                    }

                    composable(Routes.DISCOVER) {
                        DiscoverScreen(
                            uiState = discoverState,
                            currentPlayingTrackId = playerState.currentTrack?.id,
                            onQueryChange = discoverViewModel::updateQuery,
                            onSubmitSearch = discoverViewModel::submitSearch,
                            onSelectTab = discoverViewModel::selectTab,
                            onSelectArchiveFilter = discoverViewModel::selectArchiveFilter,
                            onOpenArtist = { artistKey, artistName, mbid ->
                                navController.navigate(Routes.artist(artistKey, artistName, mbid))
                            },
                            onOpenRelease = { release ->
                                navController.navigate(
                                    Routes.release(
                                        rgMbid = release.releaseGroupMbid,
                                        artistMbid = release.artistMbid,
                                        artistName = release.artistName,
                                        title = release.title,
                                        type = release.releaseType,
                                    )
                                )
                            },
                            onPlayLocalTrack = discoverViewModel::playLocalTrack,
                            onRequestSeekDownload = { query, meta ->
                                seekViewModel.prefillSearch(query, meta)
                                navController.navigate(Routes.SEEK) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenArchiveItem = discoverViewModel::openArchiveItem,
                            onCloseArchiveItem = discoverViewModel::closeArchiveItem,
                            onDownloadArchiveFile = discoverViewModel::downloadArchiveFile,
                        )
                    }

                    composable(
                        route = Routes.ARTIST,
                        arguments = listOf(
                            navArgument("key") { type = NavType.StringType; defaultValue = "" },
                            navArgument("name") { type = NavType.StringType; defaultValue = "" },
                            navArgument("mbid") { type = NavType.StringType; defaultValue = "" },
                        ),
                    ) { entry ->
                        val artistKey = entry.arguments?.getString("key").orEmpty()
                        val artistName = entry.arguments?.getString("name").orEmpty()
                        val mbid = entry.arguments?.getString("mbid")?.takeIf { it.isNotBlank() }
                        val vm: ArtistDetailViewModel = hiltViewModel()
                        val state by vm.uiState.collectAsStateWithLifecycle()
                        ArtistDetailScreen(
                            artistKey = artistKey,
                            artistName = artistName,
                            knownMbid = mbid,
                            currentPlayingTrackId = playerState.currentTrack?.id,
                            viewModel = vm,
                            uiState = state,
                            onBack = { navController.popBackStack() },
                            onOpenRelease = { rg, resolvedArtistMbid, resolvedArtistName ->
                                navController.navigate(
                                    Routes.release(
                                        rgMbid = rg.mbid,
                                        artistMbid = resolvedArtistMbid,
                                        artistName = resolvedArtistName,
                                        title = rg.title,
                                        type = rg.releaseType,
                                    )
                                )
                            },
                        )
                    }

                    composable(
                        route = Routes.RELEASE,
                        arguments = listOf(
                            navArgument("rgMbid") { type = NavType.StringType; defaultValue = "" },
                            navArgument("artistMbid") { type = NavType.StringType; defaultValue = "" },
                            navArgument("artistName") { type = NavType.StringType; defaultValue = "" },
                            navArgument("title") { type = NavType.StringType; defaultValue = "" },
                            navArgument("type") { type = NavType.StringType; defaultValue = ReleaseType.ALBUM.name },
                        ),
                    ) { entry ->
                        val rgMbid = entry.arguments?.getString("rgMbid").orEmpty()
                        val artistMbid = entry.arguments?.getString("artistMbid").orEmpty()
                        val artistName = entry.arguments?.getString("artistName").orEmpty()
                        val title = entry.arguments?.getString("title").orEmpty()
                        val type = entry.arguments?.getString("type")
                            ?.let { runCatching { ReleaseType.valueOf(it) }.getOrNull() }
                            ?: ReleaseType.ALBUM
                        val vm: ReleaseDetailViewModel = hiltViewModel()
                        val state by vm.uiState.collectAsStateWithLifecycle()
                        ReleaseDetailScreen(
                            releaseGroupMbid = rgMbid,
                            artistMbid = artistMbid,
                            artistName = artistName,
                            releaseTitle = title,
                            releaseType = type,
                            currentPlayingTrackId = playerState.currentTrack?.id,
                            viewModel = vm,
                            uiState = state,
                            onBack = { navController.popBackStack() },
                            onRequestSeekDownload = { query, meta ->
                                seekViewModel.prefillSearch(query, meta)
                                navController.navigate(Routes.SEEK) {
                                    launchSingleTop = true
                                }
                            },
                        )
                    }

                    composable(Routes.NOW_PLAYING) {
                        NowPlayingScreen(
                            playerState = playerState,
                            onBack = { navController.popBackStack() },
                            onTogglePlayPause = { libraryViewModel.playerController.togglePlayPause() },
                            onSeekTo = { libraryViewModel.playerController.seekTo(it) },
                            onSkipNext = { libraryViewModel.playerController.skipNext() },
                            onSkipPrevious = { libraryViewModel.playerController.skipPrevious() },
                            onToggleShuffle = { libraryViewModel.playerController.toggleShuffle() },
                            onCycleRepeat = { libraryViewModel.playerController.cycleRepeatMode() },
                            onSelectQueueIndex = { libraryViewModel.playerController.skipToQueueIndex(it) },
                            onOpenArtist = { artistName ->
                                val key = TrackMatchingEngine.normalizeArtist(artistName)
                                navController.navigate(Routes.artist(key, artistName, null))
                            },
                        )
                    }

                    composable(Routes.SEEK) {
                        SeekScreen(
                            uiState = seekState,
                            downloads = downloads,
                            onQueryChange = seekViewModel::updateQuery,
                            onSearch = { seekViewModel.runSearch() },
                            onConnect = seekViewModel::connectBackend,
                            onSelectFilter = seekViewModel::selectFilter,
                            onBrowseUser = seekViewModel::browseUser,
                            onCloseUserBrowser = seekViewModel::closeUserBrowser,
                            onDownloadResult = seekViewModel::downloadResult,
                            onDownloadBrowsedFile = seekViewModel::downloadBrowsedFile,
                            onResumeDownload = seekViewModel::resumeDownload,
                            onCancelDownload = seekViewModel::cancelDownload,
                        )
                    }

                    composable(Routes.SETTINGS) {
                        SettingsAndCreditsScreen(
                            prefs = prefs,
                            onUpdate = settingsViewModel::update,
                            onPickDownloadFolder = { downloadFolderLauncher.launch(null) },
                        )
                    }
                }
            }
        }
    }
}
