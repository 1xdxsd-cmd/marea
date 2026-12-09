package com.marea.music

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.marea.music.ui.components.Glass
import com.marea.music.ui.components.LocalIsPremium
import com.marea.music.ui.components.MareaBackdrop
import com.marea.music.ui.PodcastViewModel
import com.marea.music.ui.screens.PodcastsScreen
import androidx.compose.material.icons.rounded.Podcasts
import com.marea.music.ui.components.LocalPlaybackPosition
import com.marea.music.ui.components.glow
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.marea.music.data.access.AccessState
import com.marea.music.data.access.hasAccess
import com.marea.music.data.extractor.YouTubeUrlParser
import com.marea.music.domain.model.TrackItem
import com.marea.music.ui.MareaViewModel
import com.marea.music.ui.components.AddToPlaylistDialog
import com.marea.music.ui.components.ArtistSheet
import com.marea.music.ui.components.CreatePlaylistDialog
import com.marea.music.ui.components.EffectsSheet
import com.marea.music.ui.components.EqualizerSheet
import com.marea.music.ui.components.FullPlayerSheet
import com.marea.music.ui.components.LyricsControls
import com.marea.music.ui.components.FrostSource
import com.marea.music.ui.components.LiquidTab
import com.marea.music.ui.components.LocalBottomInset
import com.marea.music.ui.components.LocalFrostSource
import com.marea.music.ui.components.frostSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.marea.music.ui.glass.backdrop.backdrops.layerBackdrop
import com.marea.music.ui.components.LiquidTabBar
import com.marea.music.ui.components.MiniPlayer
import com.marea.music.ui.components.QueueSheet
import com.marea.music.ui.components.SleepTimerSheet
import com.marea.music.ui.screens.AccessGate
import com.marea.music.ui.screens.HomeScreen
import com.marea.music.ui.screens.LibraryScreen
import com.marea.music.ui.screens.SearchScreen
import com.marea.music.ui.screens.SubscriptionScreen
import com.marea.music.ui.theme.MareaTextSecondary
import com.marea.music.ui.theme.MareaTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MareaViewModel by viewModels {
        MareaViewModel.factory((application as MareaApp).container)
    }

    private val podcastViewModel: PodcastViewModel by viewModels {
        PodcastViewModel.factory((application as MareaApp).container)
    }

    private val container get() = (application as MareaApp).container

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        askNotificationPermissionIfNeeded()

        // Premium según la suscripción; si se cierra la sesión, detener la reproducción.
        lifecycleScope.launch {
            container.accessRepository.state.collect { state ->
                container.playerController.setPremium(state.hasAccess)
                if (state is AccessState.SignedOut) container.playerController.pause()
            }
        }

        val initialSharedUrl = extractUrlFromIntent(intent)

        setContent {
            MareaTheme {
                MareaBackdrop {
                AccessGate(access = container.accessRepository) {
                    var selectedTab by remember {
                        mutableIntStateOf(if (initialSharedUrl != null) 1 else 0)
                    }
                    var showFullPlayer by remember { mutableStateOf(false) }
                    // Contenido que el vidrio de la barra y el mini reproductor muestra difuminado.
                    val frostSource = remember { FrostSource() }
                    // Plegado de la barra (0 abierta, 1 plegada) que maneja el desplazamiento.
                    val barFold = remember { androidx.compose.animation.core.Animatable(0f) }
                    val barFoldState = barFold.asState()
                    val barScope = androidx.compose.runtime.rememberCoroutineScope()
                    fun animateBar(target: Float) {
                        if (barFold.targetValue == target) return
                        barScope.launch {
                            barFold.animateTo(
                                target,
                                androidx.compose.animation.core.tween(280, easing = com.marea.music.ui.components.MareaEasing.Drawer)
                            )
                        }
                    }
                    fun unfoldBar() = animateBar(0f)
                    val dockScroll = remember {
                        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                            override fun onPreScroll(
                                available: androidx.compose.ui.geometry.Offset,
                                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
                            ): androidx.compose.ui.geometry.Offset {
                                if (available.y < -8f) animateBar(1f)
                                else if (available.y > 8f) animateBar(0f)
                                return androidx.compose.ui.geometry.Offset.Zero
                            }
                        }
                    }
                    // Lo que hay en pantalla, para que el vidrio de la barra lo refracte.
                    val pageBackdrop = com.marea.music.ui.glass.backdrop.backdrops.rememberLayerBackdrop()
                    // Sube cada vez que se toca la pestaña en la que ya estás: la pantalla vuelve a su inicio.
                    var tabReselect by remember { mutableIntStateOf(0) }
                    var trackForPlaylist by remember { mutableStateOf<TrackItem?>(null) }
                    var showCreatePlaylist by remember { mutableStateOf(false) }
                    var showEqualizer by remember { mutableStateOf(false) }
                    var showSleepTimer by remember { mutableStateOf(false) }
                    var showEffects by remember { mutableStateOf(false) }
                    var showQueue by remember { mutableStateOf(false) }
                    val likedIds by viewModel.likedIds.collectAsState()

                    val snackbarHostState = remember { SnackbarHostState() }

                    val searchState by viewModel.mergedSearchState.collectAsState()
                    val playbackState by viewModel.playbackState.collectAsState()
                    val downloadedTracks by viewModel.downloadedTracks.collectAsState()
                    val activeDownloads by viewModel.activeDownloads.collectAsState()
                    val localPlaylists by viewModel.localPlaylists.collectAsState()
                    val savedTracksMap by viewModel.allSavedTracksMap.collectAsState()
                    val recommendations by viewModel.recommendations.collectAsState()
                    val isLoadingRecs by viewModel.isLoadingRecommendations.collectAsState()
                    val artistState by viewModel.artistState.collectAsState()
                    val lyrics by viewModel.lyricsState.collectAsState()
                    val isLoadingLyrics by viewModel.isLoadingLyrics.collectAsState()
                    val lyricsTranslation by viewModel.lyricsTranslation.collectAsState()
                    val showTranslation by viewModel.showTranslation.collectAsState()
                    val isTranslating by viewModel.isTranslating.collectAsState()
                    val lyricsOffsetMs by viewModel.lyricsOffsetMs.collectAsState()
                    val uiMessage by viewModel.uiMessage.collectAsState()
                    val accessState by container.accessRepository.state.collectAsState()
                    val topTracks by viewModel.topTracks.collectAsState()
                    val recentTracks by viewModel.recentTracks.collectAsState()
                    val monthTopTracks by viewModel.monthTopTracks.collectAsState()
                    val dayMix by viewModel.dayMix.collectAsState()
                    val weekTopTracks by viewModel.weekTopTracks.collectAsState()
                    val similarArtists by viewModel.similarArtists.collectAsState()
                    val artistSimilar by viewModel.artistSimilar.collectAsState()
                    val artistPhotos by viewModel.artistPhotos.collectAsState()
                    // Artistas con su foto nítida (Deezer) cuando ya llegó; si no, la portada.
                    fun withPhotos(list: List<com.marea.music.data.history.TopArtist>) =
                        list.map { a -> artistPhotos[viewModel.artistPhotoKey(a.name)]?.let { a.copy(coverUrl = it) } ?: a }
                    val topArtists by viewModel.topArtists.collectAsState()
                    val artistMix by viewModel.artistMix.collectAsState()
                    val isLoadingArtistMix by viewModel.isLoadingArtistMix.collectAsState()

                    LaunchedEffect(initialSharedUrl) {
                        if (initialSharedUrl != null) {
                            viewModel.submitSearchOrLink(initialSharedUrl)
                        }
                    }

                    LaunchedEffect(playbackState.errorMessage) {
                        playbackState.errorMessage?.let { msg ->
                            snackbarHostState.showSnackbar(msg)
                            (application as MareaApp).container.playerController.clearError()
                        }
                    }

                    // Actualización automática: si el servidor tiene un APK más nuevo, se descarga e
                    // instala solo. Solo la primera vez hace falta permitir "Instalar apps".
                    var needsInstallPermission by remember { mutableStateOf<com.marea.music.data.update.AppUpdate?>(null) }
                    LaunchedEffect(resumeTick.intValue) {
                        // Si la app se cerró por un error la vez pasada, no se actualiza en esta apertura.
                        if (com.marea.music.core.CrashLog.crashedLastTime(this@MainActivity)) return@LaunchedEffect
                        val update = container.updateChecker.check() ?: return@LaunchedEffect
                        if (update.versionCode in updateAttempted) return@LaunchedEffect
                        if (!com.marea.music.data.update.UpdateInstaller.mayTry(this@MainActivity, update.versionCode)) return@LaunchedEffect
                        if (!com.marea.music.data.update.UpdateInstaller.canInstall(this@MainActivity)) {
                            needsInstallPermission = update
                            return@LaunchedEffect
                        }
                        needsInstallPermission = null
                        updateAttempted += update.versionCode
                        snackbarHostState.showSnackbar("Actualizando Marea a la versión ${update.version}…")
                        val result = com.marea.music.data.update.UpdateInstaller.downloadAndInstall(
                            applicationContext, container.httpClient, update
                        )
                        if (result == com.marea.music.data.update.UpdateInstaller.Result.SKIPPED) {
                            return@LaunchedEffect
                        }
                        if (result == com.marea.music.data.update.UpdateInstaller.Result.FAILED) {
                            snackbarHostState.showSnackbar("No se pudo descargar la actualización. Se intentará más tarde.")
                            updateAttempted -= update.versionCode
                        }
                    }
                    // Si la app se cerró por un error, se muestra aquí para copiarlo y enviarlo.
                    var crashText by remember { mutableStateOf(com.marea.music.core.CrashLog.pending(this@MainActivity)) }
                    crashText?.let { text ->
                        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                        val dismiss = {
                            com.marea.music.core.CrashLog.clear(this@MainActivity)
                            crashText = null
                        }
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = dismiss,
                            containerColor = androidx.compose.ui.graphics.Color(0xFF0E1C27),
                            title = { Text("Marea se cerró la vez pasada", color = MareaText) },
                            text = {
                                androidx.compose.foundation.layout.Column(
                                    Modifier
                                        .heightIn(max = 360.dp)
                                        .verticalScroll(androidx.compose.foundation.rememberScrollState())
                                ) {
                                    Text(
                                        "Copia este detalle y mándaselo al creador para arreglarlo:",
                                        color = MareaText
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text,
                                        color = androidx.compose.ui.graphics.Color(0xFF9FB4C4),
                                        fontSize = 11.sp,
                                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                    )
                                }
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                                    dismiss()
                                }) { Text("Copiar y cerrar") }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = dismiss) { Text("Cerrar") }
                            }
                        )
                    }
                    // Ánimos del Inicio: primero la lista para escoger.
                    val mood by viewModel.mood.collectAsState()
                    val lastCloudSync by viewModel.lastCloudSync.collectAsState()
                    mood?.let { m ->
                        // Dentro de LocalIsPremium: fuera de él las descargas salían con candado.
                        CompositionLocalProvider(LocalIsPremium provides playbackState.isPremium) {
                        com.marea.music.ui.components.MoodSheet(
                            label = m.label,
                            loading = m.loading,
                            tracks = m.tracks,
                            currentTrackId = playbackState.currentTrack?.id,
                            onDismiss = viewModel::closeMood,
                            onPlay = viewModel::playTrack,
                            onDownload = viewModel::downloadSingleTrack,
                            onArtistClick = { name -> viewModel.closeMood(); viewModel.openArtistPage(name) },
                            onAddToPlaylist = { trackForPlaylist = it }
                        )
                        }
                    }
                    needsInstallPermission?.let { update ->
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { needsInstallPermission = null },
                            containerColor = androidx.compose.ui.graphics.Color(0xFF0E1C27),
                            title = {
                                Text(
                                    "Marea ${update.version} está lista",
                                    fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold
                                )
                            },
                            text = {
                                Text(
                                    (update.notes.ifBlank { "Hay una versión nueva de Marea." }) +
                                        "\n\nPara que Marea se actualice sola, permite \"Instalar apps de esta fuente\" " +
                                        "una única vez. Después se actualiza sin preguntarte."
                                )
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = {
                                    needsInstallPermission = null
                                    runCatching {
                                        startActivity(com.marea.music.data.update.UpdateInstaller.permissionIntent(this@MainActivity))
                                    }
                                }) { Text("Permitir") }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(onClick = { needsInstallPermission = null }) {
                                    Text("Ahora no")
                                }
                            }
                        )
                    }

                    LaunchedEffect(uiMessage) {
                        uiMessage?.let { msg ->
                            snackbarHostState.showSnackbar(msg)
                            viewModel.clearUiMessage()
                        }
                    }

                    CompositionLocalProvider(
                        LocalIsPremium provides playbackState.isPremium,
                        LocalPlaybackPosition provides container.playerController.position,
                        LocalFrostSource provides frostSource
                    ) {
                    Scaffold(
                        containerColor = Color.Transparent,
                        contentColor = MareaText,
                        snackbarHost = {
                            SnackbarHost(snackbarHostState) { data ->
                                Snackbar(
                                    snackbarData = data,
                                    shape = RoundedCornerShape(18.dp),
                                    containerColor = Color(0xF2132636),
                                    contentColor = MareaText,
                                    actionColor = MareaCyan,
                                    modifier = Modifier.border(1.dp, Glass.border, RoundedCornerShape(18.dp))
                                )
                            }
                        },
                        bottomBar = {
                            // Barra de Square en azul: vidrio líquido que refracta la página,
                            // píldora que se arrastra, y se pliega al desplazar hacia abajo.
                            // Pestañas de la cápsula: Inicio, Biblioteca, Podcasts y Cuenta;
                            // Buscar es el círculo de la derecha.
                            val capsuleTabs = remember { listOf(0, 2, 3, 4, 1) } // Buscar dentro de la cápsula, como Square
                            val capsuleIndex = capsuleTabs.indexOf(selectedTab).coerceAtLeast(0)
                            com.marea.music.ui.components.MareaLiquidBar(
                                destinations = capsuleTabs.map {
                                    com.marea.music.ui.components.BarDestination(NAV_DESTINATIONS[it].label, NAV_DESTINATIONS[it].icon)
                                },
                                selected = capsuleIndex,
                                onSelect = { i ->
                                    val tab = capsuleTabs[i]
                                    if (barFold.value > 0.5f) unfoldBar()
                                    if (tab == selectedTab) tabReselect++ else selectedTab = tab
                                },
                                onSearch = {
                                    unfoldBar()
                                    if (selectedTab == 1) tabReselect++ else selectedTab = 1
                                },
                                fold = barFoldState,
                                backdrop = if (com.marea.music.ui.glass.morph.LiquidGlassRenderer.userEnabled) pageBackdrop
                                    else com.marea.music.ui.glass.backdrop.backdrops.emptyBackdrop(),
                                accessoryVisible = playbackState.currentTrack != null,
                                indicatorVisible = true,
                                modifier = Modifier
                                    .navigationBarsPadding()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 8.dp)
                            ) {
                                MiniPlayer(
                                    playbackState = playbackState,
                                    onTogglePlayPause = viewModel::togglePlayPause,
                                    onExpand = { showFullPlayer = true },
                                    onSwipeNext = viewModel::playNext,
                                    onSwipePrevious = viewModel::swipeToPrevious,
                                    edgeToEdge = true,
                                    capsule = true
                                )
                            }
                        }
                    ) { innerPadding ->
                        // El contenido llega hasta abajo y pasa detrás de la barra y el mini
                        // reproductor, que lo muestran difuminado (vidrio esmerilado).
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalBottomInset provides innerPadding.calculateBottomPadding() + 24.dp
                        ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (com.marea.music.ui.glass.morph.LiquidGlassRenderer.userEnabled)
                                        // Como Square: la copia incluye el fondo opaco. Sin él, las zonas
                                        // transparentes salían como franjas y "pixeles" en el vidrio.
                                        Modifier.frostSource(frostSource).layerBackdrop(pageBackdrop)
                                            .background(com.marea.music.ui.components.MareaPageBrush)
                                    else Modifier
                                )
                                .nestedScroll(dockScroll)
                                .padding(top = innerPadding.calculateTopPadding())
                        ) {
                            // Cambio de pestaña suave: la nueva aparece con un leve acercamiento.
                            androidx.compose.animation.AnimatedContent(
                                targetState = selectedTab,
                                transitionSpec = {
                                    // Se usa decenas de veces al día: rápido y sutil (180 ms entra, 90 ms sale).
                                    (androidx.compose.animation.fadeIn(
                                        androidx.compose.animation.core.tween(180, easing = com.marea.music.ui.components.MareaEasing.Out)
                                    ) + androidx.compose.animation.scaleIn(
                                        androidx.compose.animation.core.tween(180, easing = com.marea.music.ui.components.MareaEasing.Out),
                                        initialScale = 0.985f
                                    )) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(90))
                                },
                                label = "tabs"
                            ) { shownTab ->
                            when (shownTab) {
                                0 -> HomeScreen(
                                    userName = (accessState as? AccessState.SignedIn)?.name.orEmpty(),
                                    playlists = localPlaylists,
                                    recommendations = recommendations,
                                    isLoadingRecommendations = isLoadingRecs,
                                    topTracks = topTracks,
                                    topArtists = withPhotos(topArtists),
                                    artistMix = artistMix,
                                    isLoadingArtistMix = isLoadingArtistMix,
                                    currentTrackId = playbackState.currentTrack?.id,
                                    onSearchSubmit = { query ->
                                        selectedTab = 1
                                        viewModel.submitSearchOrLink(query)
                                    },
                                    onRefreshRecommendations = viewModel::refreshRecommendations,
                                    onPlayTrack = viewModel::playTrack,
                                    onDownloadTrack = viewModel::downloadSingleTrack,
                                    onAddToPlaylist = { trackForPlaylist = it },
                                    onArtistClick = viewModel::openArtistPage,
                                    onPlayArtist = viewModel::playArtist,
                                    recentTracks = recentTracks,
                                    monthTopTracks = monthTopTracks,
                                    dayMix = dayMix,
                                    scrollToTopSignal = tabReselect,
                                    weekTopTracks = weekTopTracks,
                                    similarArtists = withPhotos(similarArtists),
                                    onPlayPersonalRadio = viewModel::playPersonalRadio,
                                    onPlayArtistRadio = viewModel::playArtistRadio,
                                    isPlaying = playbackState.isPlaying,
                                    onOpenAccount = { selectedTab = 4 },
                                    onOpenMood = viewModel::openMood
                                )

                                1 -> SearchScreen(
                                    state = searchState,
                                    currentTrackId = playbackState.currentTrack?.id,
                                    onQueryChange = viewModel::updateQuery,
                                    onOriginalsFilterChange = viewModel::setOriginalsOnly,
                                    onSubmitSearch = viewModel::submitSearchOrLink,
                                    onPlayTrack = viewModel::playTrack,
                                    onDownloadSingle = viewModel::downloadSingleTrack,
                                    onArtistClick = viewModel::openArtistPage,
                                    onAddToPlaylist = { trackForPlaylist = it },
                                    onDeleteTrack = { viewModel.deleteDownloadedTrack(it.id) },
                                    onTogglePlaylistSelection = viewModel::togglePlaylistSelection,
                                    onSelectAllPlaylist = viewModel::selectAllPlaylistTracks,
                                    onDownloadSelectedPlaylist = viewModel::downloadSelectedPlaylist,
                                    onClearPlaylist = viewModel::clearPlaylistPreview,
                                    onOpenPlaylist = viewModel::openSearchPlaylist,
                                    onPlayShuffled = { tracks ->
                                        if (tracks.isNotEmpty()) {
                                            if (!playbackState.shuffleEnabled) {
                                                viewModel.toggleShuffle()
                                            }
                                            viewModel.playTrack(tracks.random(), tracks)
                                        }
                                    }
                                )

                                2 -> LibraryScreen(
                                    downloadedTracks = downloadedTracks,
                                    activeDownloads = activeDownloads,
                                    playlists = localPlaylists,
                                    currentTrackId = playbackState.currentTrack?.id,
                                    onPlayTrack = viewModel::playTrack,
                                    onPlayShuffled = { tracks ->
                                        if (tracks.isNotEmpty()) {
                                            if (!playbackState.shuffleEnabled) {
                                                viewModel.toggleShuffle()
                                            }
                                            viewModel.playTrack(tracks.random(), tracks)
                                        }
                                    },
                                    onRetryDownload = viewModel::downloadSingleTrack,
                                    onCancelQueueTrack = { viewModel.cancelOrRemoveQueuedDownload(it.id) },
                                    onArtistClick = viewModel::openArtistPage,
                                    onAddToPlaylist = { trackForPlaylist = it },
                                    onDeleteTrack = { viewModel.deleteDownloadedTrack(it.id) },
                                    onRemoveTrackFromPlaylist = viewModel::removeTrackFromPlaylist,
                                    onDeletePlaylist = viewModel::deletePlaylist,
                                    onCreateNewPlaylist = { showCreatePlaylist = true },
                                    onDownloadPlaylist = viewModel::downloadPlaylist,
                                    onStopPlaylistDownload = viewModel::stopPlaylistDownload,
                                    onExportBackup = viewModel::exportBackup,
                                    onImportBackup = viewModel::importBackup,
                                    resetSignal = tabReselect
                                )

                                3 -> {
                                    val podcastState by podcastViewModel.state.collectAsState()
                                    val following by podcastViewModel.following.collectAsState()
                                    PodcastsScreen(
                                        state = podcastState,
                                        following = following,
                                        currentTrackId = playbackState.currentTrack?.id,
                                        onQueryChange = podcastViewModel::updateQuery,
                                        onSearch = podcastViewModel::search,
                                        onOpenShow = { podcastViewModel.openShow(it) },
                                        onRefreshShow = { podcastViewModel.openShow(it, refresh = true) },
                                        onCloseShow = podcastViewModel::closeShow,
                                        onToggleFollow = podcastViewModel::toggleFollow,
                                        onPlayEpisode = podcastViewModel::playEpisode
                                    )
                                }

                                4 -> (accessState as? AccessState.SignedIn)?.let { signedIn ->
                                    SubscriptionScreen(
                                        access = container.accessRepository,
                                        state = signedIn,
                                        actions = com.marea.music.ui.screens.AccountActions(
                                            appVersion = BuildConfig.VERSION_NAME,
                                            onOpenEqualizer = { showEqualizer = true },
                                            onOpenEffects = { showEffects = true },
                                            onOpenSleepTimer = { showSleepTimer = true },
                                            onOpenDownloads = { selectedTab = 2 },
                                            onCheckUpdates = {
                                                updateAttempted.clear()
                                                barScope.launch {
                                                    val update = container.updateChecker.check()
                                                    if (update == null) {
                                                        snackbarHostState.showSnackbar("Ya tienes la versión más reciente de Marea.")
                                                    } else {
                                                        resumeTick.intValue++
                                                    }
                                                }
                                            },
                                            onExportBackup = viewModel::exportBackup,
                                            onImportBackup = viewModel::importBackup,
                                            lastCloudSync = lastCloudSync,
                                            onCloudSave = { viewModel.pushCloudBackup(showResult = true) },
                                            onCloudRestore = viewModel::pullCloudBackup
                                        )
                                    )
                                }
                            }
                            }
                        }
                        }
                    }

                    if (showFullPlayer && playbackState.currentTrack != null) {
                        val synced = playbackState.currentTrack?.let { savedTracksMap[it.id] ?: it }
                        FullPlayerSheet(
                            playbackState = playbackState,
                            syncedTrack = synced,
                            lyrics = lyrics,
                            isLoadingLyrics = isLoadingLyrics,
                            onDismiss = { showFullPlayer = false },
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onNext = viewModel::playNext,
                            onPrevious = viewModel::playPrevious,
                            onSeekTo = viewModel::seekTo,
                            onToggleShuffle = viewModel::toggleShuffle,
                            onCycleRepeatMode = viewModel::cycleRepeatMode,
                            onDownloadClick = viewModel::downloadSingleTrack,
                            onAddToPlaylist = { trackForPlaylist = it },
                            onArtistClick = { artist ->
                                showFullPlayer = false
                                viewModel.openArtistPage(artist)
                            },
                            onOpenEqualizer = { showEqualizer = true },
                            onOpenSleepTimer = { showSleepTimer = true },
                            onSwipeNext = viewModel::playNext,
                            onSwipePrevious = viewModel::swipeToPrevious,
                            lyricsControls = LyricsControls(
                                offsetMs = lyricsOffsetMs,
                                translation = lyricsTranslation,
                                showTranslation = showTranslation,
                                isTranslating = isTranslating,
                                onAdjustOffset = viewModel::adjustLyricsOffset,
                                onResetOffset = viewModel::resetLyricsOffset,
                                onToggleTranslation = viewModel::toggleLyricsTranslation,
                                title = synced?.let { it.cleanTitle.ifBlank { it.title } }.orEmpty(),
                                artist = synced?.artist.orEmpty(),
                                coverUrl = synced?.bestCoverUrl.orEmpty(),
                                onTogglePlayPause = viewModel::togglePlayPause
                            ),
                            onOpenEffects = { showEffects = true },
                            isLiked = synced?.let { viewModel.isLiked(it, likedIds) } == true,
                            onToggleLike = viewModel::toggleLike,
                            onOpenQueue = { showQueue = true },
                            onPlayArtistRadio = { artist ->
                                showFullPlayer = false
                                viewModel.playArtistRadio(artist)
                            }
                        )
                    }

                    if (showQueue) {
                        QueueSheet(
                            playbackState = playbackState,
                            onJump = { viewModel.jumpToQueueIndex(it) },
                            onRemove = viewModel::removeFromQueue,
                            onAutoRadioChange = viewModel::setAutoRadio,
                            onDismiss = { showQueue = false }
                        )
                    }

                    if (showEffects) {
                        EffectsSheet(onDismiss = { showEffects = false })
                    }

                    if (showEqualizer) {
                        EqualizerSheet(onDismiss = { showEqualizer = false })
                    }

                    if (showSleepTimer) {
                        SleepTimerSheet(
                            playbackState = playbackState,
                            onSelectMinutes = viewModel::setSleepTimer,
                            onSelectTrackEnd = viewModel::setSleepAtTrackEnd,
                            onCancel = viewModel::cancelSleepTimer,
                            onDismiss = { showSleepTimer = false }
                        )
                    }

                    artistState?.let { currentArtist ->
                        ArtistSheet(
                            state = currentArtist,
                            similarArtists = withPhotos(artistSimilar),
                            artistPhoto = artistPhotos[viewModel.artistPhotoKey(currentArtist.artistName)],
                            onPlayRadio = { viewModel.playArtistRadio(currentArtist.artistName) },
                            onOpenArtist = viewModel::openArtistPage,
                            currentTrackId = playbackState.currentTrack?.id,
                            onDismiss = viewModel::closeArtistPage,
                            onPlayTrack = viewModel::playTrack,
                            onPlayShuffled = { tracks ->
                                if (tracks.isNotEmpty()) {
                                    if (!playbackState.shuffleEnabled) {
                                        viewModel.toggleShuffle()
                                    }
                                    viewModel.playTrack(tracks.random(), tracks)
                                }
                            },
                            onDownloadTrack = viewModel::downloadSingleTrack,
                            onAddToPlaylist = { trackForPlaylist = it },
                            onDeleteTrack = { viewModel.deleteDownloadedTrack(it.id) }
                        )
                    }

                    trackForPlaylist?.let { target ->
                        AddToPlaylistDialog(
                            track = target,
                            playlists = localPlaylists,
                            onDismiss = { trackForPlaylist = null },
                            onSelectPlaylist = { plId -> viewModel.addTrackToPlaylist(plId, target) },
                            onCreatePlaylistWithTrack = { name -> viewModel.createPlaylist(name, target) }
                        )
                    }

                    if (showCreatePlaylist) {
                        CreatePlaylistDialog(
                            onDismiss = { showCreatePlaylist = false },
                            onCreate = { name -> viewModel.createPlaylist(name, null) }
                        )
                    }
                    }
                }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch { container.accessRepository.verify() }
    }

    /** Sube cada vez que la app vuelve al frente (por ejemplo, tras permitir instalar apps). */
    private val resumeTick = androidx.compose.runtime.mutableIntStateOf(0)
    /** Versiones que ya se intentaron instalar en esta sesión (no se repite en cada regreso). */
    private val updateAttempted = mutableSetOf<Int>()

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
    }

    // Al salir de la app, el respaldo de la cuenta se sube solo.
    override fun onStop() {
        super.onStop()
        if (container.accessRepository.state.value is AccessState.SignedIn) viewModel.pushCloudBackup()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (container.accessRepository.state.value !is AccessState.SignedIn) return
        extractUrlFromIntent(intent)?.let { url ->
            viewModel.submitSearchOrLink(url)
        }
    }

    private fun extractUrlFromIntent(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
                ?.let { YouTubeUrlParser.extractFirstUrl(it) }
            Intent.ACTION_VIEW -> intent.dataString
            else -> null
        }
    }

    private fun askNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

private data class NavDestination(val label: String, val icon: ImageVector)

private val NAV_DESTINATIONS = listOf(
    NavDestination("Inicio", Icons.Rounded.Home),
    NavDestination("Buscar", Icons.Rounded.Search),
    NavDestination("Biblioteca", Icons.Rounded.LibraryMusic),
    NavDestination("Podcasts", Icons.Rounded.Podcasts),
    NavDestination("Cuenta", Icons.Rounded.AccountCircle)
)

/** Barra de navegación flotante de cristal; la pestaña activa se ilumina. */
@Composable
private fun GlassNavBar(selected: Int, onSelect: (Int) -> Unit) {
    LiquidTabBar(
        tabs = NAV_DESTINATIONS.map { LiquidTab(it.label, it.icon) },
        selected = selected,
        onSelect = onSelect
    )
}
