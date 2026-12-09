@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.marea.music.ui.screens

import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.ui.unit.sp
import com.marea.music.ui.components.pressScale
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Stop
import com.marea.music.domain.model.DownloadStatus
import com.marea.music.ui.components.Glass
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.marea.music.domain.model.LocalPlaylist
import com.marea.music.domain.model.TrackItem
import com.marea.music.ui.components.CoverArt
import com.marea.music.ui.components.GlassCard
import com.marea.music.ui.components.GlassChip
import com.marea.music.ui.components.GlassIconButton
import com.marea.music.ui.components.GlowButton
import com.marea.music.ui.components.LocalIsPremium
import com.marea.music.ui.components.NeonTag
import com.marea.music.ui.components.TrackRow
import com.marea.music.ui.components.glass
import com.marea.music.ui.components.glow
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaTextSecondary
import com.marea.music.ui.theme.MareaOnAccent

@Composable
fun LibraryScreen(
    downloadedTracks: List<TrackItem>,
    activeDownloads: List<TrackItem>,
    playlists: List<LocalPlaylist>,
    currentTrackId: String?,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onPlayShuffled: (List<TrackItem>) -> Unit,
    onRetryDownload: (TrackItem) -> Unit,
    onCancelQueueTrack: (TrackItem) -> Unit,
    onArtistClick: (String) -> Unit,
    onAddToPlaylist: (TrackItem) -> Unit,
    onDeleteTrack: (TrackItem) -> Unit,
    onRemoveTrackFromPlaylist: (Long, String) -> Unit,
    onDeletePlaylist: (Long) -> Unit,
    onCreateNewPlaylist: () -> Unit,
    onDownloadPlaylist: (List<TrackItem>) -> Unit = {},
    onStopPlaylistDownload: (List<TrackItem>) -> Unit = {},
    onExportBackup: (android.net.Uri) -> Unit = {},
    onImportBackup: (android.net.Uri) -> Unit = {},
    resetSignal: Int = 0
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var openedPlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }
    var showBackup by remember { mutableStateOf(false) }
    // Square: una sola tecla alterna cuadrícula y lista.
    var gridLayout by remember { mutableStateOf(true) }
    var pendingDelete by remember { mutableStateOf<LocalPlaylist?>(null) }

    // Tocar "Biblioteca" estando dentro de una playlist regresa a la pantalla principal.
    androidx.compose.runtime.LaunchedEffect(resetSignal) {
        if (resetSignal > 0) openedPlaylist = null
    }

    val exportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let(onExportBackup) }
    val importLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(onImportBackup) }

    if (showBackup) {
        BackupDialog(
            onExport = {
                showBackup = false
                val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                exportLauncher.launch("marea-respaldo-$date.json")
            },
            onImport = {
                showBackup = false
                importLauncher.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
            },
            onDismiss = { showBackup = false }
        )
    }

    val currentOpened = openedPlaylist?.let { open ->
        playlists.find { it.id == open.id }
    }

    if (currentOpened != null) {
        Column(modifier = Modifier.fillMaxSize()) {
            val openedCover = currentOpened.coverUrl.ifBlank {
                currentOpened.tracks.firstOrNull { it.bestCoverUrl.isNotBlank() }?.bestCoverUrl.orEmpty()
            }
            GlassCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                shape = RoundedCornerShape(28.dp),
                contentPadding = 16.dp
            ) {
                GlassIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Volver",
                    onClick = { openedPlaylist = null },
                    size = 38.dp,
                    iconSize = 20.dp
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CoverArt(
                        url = openedCover,
                        modifier = Modifier
                            .size(96.dp)
                            .glow(MareaAccent, spread = 12.dp, alpha = 0.35f),
                        shape = RoundedCornerShape(22.dp),
                        requestSize = 360,
                        fallback = Icons.AutoMirrored.Rounded.PlaylistPlay
                    )
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        NeonTag("Playlist")
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = currentOpened.name,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                            color = MareaText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = songCount(currentOpened.tracks.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MareaTextSecondary
                        )
                    }
                }
                if (currentOpened.tracks.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlowButton(
                            text = "Reproducir",
                            icon = Icons.Rounded.PlayArrow,
                            onClick = { onPlayTrack(currentOpened.tracks.first(), currentOpened.tracks) },
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(10.dp))
                        GlassIconButton(
                            icon = Icons.Rounded.Shuffle,
                            contentDescription = "Aleatorio",
                            onClick = { onPlayShuffled(currentOpened.tracks) },
                            size = 52.dp,
                            tint = MareaCyan
                        )
                        Spacer(Modifier.width(10.dp))
                        val total = currentOpened.tracks.size
                        val done = currentOpened.tracks.count { it.downloadStatus == DownloadStatus.COMPLETED }
                        val inProgress = currentOpened.tracks.count {
                            it.downloadStatus == DownloadStatus.QUEUED ||
                                it.downloadStatus == DownloadStatus.DOWNLOADING ||
                                it.downloadStatus == DownloadStatus.TAGGING
                        }
                        PlaylistDownloadButton(
                            done = done,
                            total = total,
                            downloading = inProgress > 0,
                            onDownload = { onDownloadPlaylist(currentOpened.tracks) },
                            onStop = { onStopPlaylistDownload(currentOpened.tracks) }
                        )
                    }
                    val inProgressNow = currentOpened.tracks.any {
                        it.downloadStatus == DownloadStatus.QUEUED ||
                            it.downloadStatus == DownloadStatus.DOWNLOADING ||
                            it.downloadStatus == DownloadStatus.TAGGING
                    }
                    if (inProgressNow) {
                        val doneNow = currentOpened.tracks.count { it.downloadStatus == DownloadStatus.COMPLETED }
                        Spacer(Modifier.height(12.dp))
                        PlaylistDownloadProgress(done = doneNow, total = currentOpened.tracks.size)
                    }
                }
            }

            if (currentOpened.tracks.isEmpty()) {
                EmptyState("Esta playlist está vacía. Agrega canciones desde el menú ⋮ de cualquier canción.")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = com.marea.music.ui.components.LocalBottomInset.current)
                ) {
                    items(currentOpened.tracks, key = { it.id }, contentType = { "track" }) { track ->
                        TrackRow(
                            track = track,
                            isPlaying = track.id == currentTrackId,
                            onClick = { onPlayTrack(track, currentOpened.tracks) },
                            onDownloadClick = { onRetryDownload(track) },
                            onArtistClick = onArtistClick,
                            onAddToPlaylist = { onAddToPlaylist(track) },
                            onRemoveFromPlaylist = {
                                onRemoveTrackFromPlaylist(currentOpened.id, track.id)
                            },
                            onDeleteTrack = { onDeleteTrack(track) }
                        )
                    }
                }
            }
        }
        return
    }

    val uriHandler = LocalUriHandler.current
    val isPremium = LocalIsPremium.current

    Column(modifier = Modifier.fillMaxSize()) {
        // Cabecera de Square: el conteo pequeño arriba, "Biblioteca" grande y botones de cristal.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 20.dp, top = 18.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when (selectedTab) {
                        0 -> songCount(downloadedTracks.size) + " sin conexión"
                        1 -> "${playlists.size} playlists"
                        else -> "${activeDownloads.size} en cola"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MareaTextSecondary
                )
                com.marea.music.ui.components.KineticText(
                    text = "Biblioteca",
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontFamily = com.marea.music.ui.theme.BricolageGrotesque,
                        fontWeight = FontWeight.Black,
                        fontSize = 40.sp,
                        lineHeight = 44.sp
                    ),
                    color = MareaText,
                    stepMs = 40L
                )
            }
            GlassIconButton(
                icon = Icons.Rounded.Add,
                contentDescription = "Nueva playlist",
                onClick = onCreateNewPlaylist,
                size = 42.dp,
                iconSize = 20.dp
            )
            Spacer(Modifier.width(8.dp))
            GlassIconButton(
                icon = if (gridLayout) Icons.AutoMirrored.Rounded.QueueMusic else Icons.Rounded.GridView,
                contentDescription = if (gridLayout) "Ver como lista" else "Ver como cuadrícula",
                onClick = { gridLayout = !gridLayout },
                size = 42.dp,
                iconSize = 20.dp
            )
            Spacer(Modifier.width(8.dp))
            GlassIconButton(
                icon = Icons.Rounded.Backup,
                contentDescription = "Respaldo",
                onClick = { showBackup = true },
                size = 42.dp,
                iconSize = 20.dp
            )
        }

        val tabs = listOf(
            "Descargas (${downloadedTracks.size})",
            "Playlists (${playlists.size})",
            "Cola (${activeDownloads.size})"
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val icons = listOf(Icons.Rounded.DownloadDone, Icons.AutoMirrored.Rounded.QueueMusic, Icons.Rounded.Downloading)
            tabs.forEachIndexed { index, title ->
                GlassChip(
                    text = title,
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    icon = icons[index]
                )
            }
        }
        // Buscador dentro de la biblioteca, como Square.
        var libraryQuery by remember { mutableStateOf("") }
        val q = libraryQuery.trim().lowercase()
        val shownTracks = if (q.isEmpty()) downloadedTracks else downloadedTracks.filter {
            it.title.lowercase().contains(q) || it.artist.lowercase().contains(q)
        }
        val shownPlaylists = if (q.isEmpty()) playlists else playlists.filter { it.name.lowercase().contains(q) }
        if (selectedTab != 2) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF16304A))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = MareaTextSecondary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (libraryQuery.isEmpty()) {
                        Text("Buscar en tu biblioteca", color = MareaTextSecondary, style = MaterialTheme.typography.bodyLarge)
                    }
                    androidx.compose.foundation.text.BasicTextField(
                        value = libraryQuery,
                        onValueChange = { libraryQuery = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MareaText),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MareaCyan),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (libraryQuery.isNotEmpty()) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Borrar búsqueda",
                        tint = MareaTextSecondary,
                        modifier = Modifier.size(20.dp).clickable { libraryQuery = "" }
                    )
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }

        when (selectedTab) {
            0 -> {
                if (downloadedTracks.isEmpty()) {
                    EmptyState(
                        if (isPremium) "Aún no descargas canciones. Toca el ícono de descarga en cualquier canción."
                        else "Descargar para escuchar sin conexión es de Premium. Actívalo en Cuenta."
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = com.marea.music.ui.components.LocalBottomInset.current)
                    ) {
                        items(shownTracks, key = { it.id }, contentType = { "track" }) { track ->
                            TrackRow(
                                track = track,
                                isPlaying = track.id == currentTrackId,
                                onClick = { onPlayTrack(track, shownTracks) },
                                onDownloadClick = { onRetryDownload(track) },
                                onArtistClick = onArtistClick,
                                onAddToPlaylist = { onAddToPlaylist(track) },
                                onDeleteTrack = { onDeleteTrack(track) }
                            )
                        }
                    }
                }
            }

            1 -> {
                if (playlists.isEmpty()) {
                    EmptyState("Crea tu primera playlist con el botón + y junta tus canciones favoritas.")
                } else if (gridLayout) {
                    // Cuadrícula de Square: portadas cuadradas con sombra suave y el nombre debajo.
                    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                        columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 20.dp, end = 20.dp, top = 10.dp,
                            bottom = com.marea.music.ui.components.LocalBottomInset.current + 12.dp
                        ),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(22.dp)
                    ) {
                        items(shownPlaylists.size, key = { shownPlaylists[it].id }) { index ->
                            val playlist = shownPlaylists[index]
                            LibraryGridTile(
                                playlist = playlist,
                                onClick = { openedPlaylist = playlist },
                                onLongClick = { pendingDelete = playlist }
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(
                            start = 20.dp, end = 20.dp, top = 6.dp,
                            bottom = com.marea.music.ui.components.LocalBottomInset.current
                        )
                    ) {
                        items(shownPlaylists, key = { it.id }, contentType = { "playlist" }) { playlist ->
                            LibraryListRow(
                                playlist = playlist,
                                onClick = { openedPlaylist = playlist },
                                onLongClick = { pendingDelete = playlist }
                            )
                        }
                    }
                }
                pendingDelete?.let { target ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { pendingDelete = null },
                        containerColor = Color(0xFF0E1C27),
                        title = { Text("¿Eliminar \"${target.name}\"?", color = MareaText, fontWeight = FontWeight.ExtraBold) },
                        text = { Text("Se borra la playlist, no las canciones descargadas.", color = MareaTextSecondary) },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = {
                                onDeletePlaylist(target.id)
                                pendingDelete = null
                            }) { Text("Eliminar", color = Color(0xFFFF6B7A), fontWeight = FontWeight.Bold) }
                        },
                        dismissButton = {
                            androidx.compose.material3.TextButton(onClick = { pendingDelete = null }) {
                                Text("Cancelar", color = MareaText)
                            }
                        }
                    )
                }
            }

            2 -> {
                if (activeDownloads.isEmpty()) {
                    EmptyState("No hay descargas en curso.")
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = com.marea.music.ui.components.LocalBottomInset.current)
                    ) {
                        items(activeDownloads, key = { it.id }, contentType = { "track" }) { track ->
                            TrackRow(
                                track = track,
                                isPlaying = track.id == currentTrackId,
                                onClick = { onPlayTrack(track, activeDownloads) },
                                onDownloadClick = { onRetryDownload(track) },
                                onArtistClick = onArtistClick,
                                onCancelOrRemoveQueue = { onCancelQueueTrack(track) }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun songCount(n: Int): String = if (n == 1) "1 canción" else "$n canciones"

@Composable
private fun EmptyState(message: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        GlassCard(modifier = Modifier.fillMaxWidth()) {
            Icon(
                Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = MareaCyan,
                modifier = Modifier.glow(MareaAccent, spread = 10.dp, alpha = 0.4f)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = message,
                color = MareaTextSecondary,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

/** Botón de descarga de playlist: anillo con el avance mientras descarga, palomita al terminar. */
@Composable
private fun PlaylistDownloadButton(
    done: Int,
    total: Int,
    downloading: Boolean,
    onDownload: () -> Unit,
    onStop: () -> Unit
) {
    val allDone = total > 0 && done >= total
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(Glass.fill, androidx.compose.foundation.shape.CircleShape)
            .border(1.dp, Glass.border, androidx.compose.foundation.shape.CircleShape)
            .clickable(enabled = !allDone) { if (downloading) onStop() else onDownload() },
        contentAlignment = Alignment.Center
    ) {
        when {
            allDone -> Icon(Icons.Rounded.DownloadDone, contentDescription = "Playlist descargada", tint = MareaCyan)
            downloading -> {
                androidx.compose.material3.CircularProgressIndicator(
                    progress = { if (total > 0) done.toFloat() / total else 0f },
                    color = MareaCyan,
                    trackColor = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.10f),
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(40.dp)
                )
                Icon(
                    Icons.Rounded.Stop,
                    contentDescription = "Detener descarga",
                    tint = MareaText,
                    modifier = Modifier.size(18.dp)
                )
            }
            else -> Icon(Icons.Rounded.Download, contentDescription = "Descargar playlist", tint = MareaText)
        }
    }
}

/** "Descargando 3 de 20" con una barra luminosa. */
@Composable
private fun PlaylistDownloadProgress(done: Int, total: Int) {
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    Column {
        Text(
            "Descargando $done de $total",
            color = MareaTextSecondary,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
        )
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.10f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(4.dp)
                    .background(Glass.accentHorizontal)
            )
        }
    }
}

/** Guardar o recuperar playlists, historial y ajustes en un archivo. */
@Composable
private fun BackupDialog(onExport: () -> Unit, onImport: () -> Unit, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = androidx.compose.ui.graphics.Color(0xFF0E1C27),
        icon = { Icon(Icons.Rounded.Backup, contentDescription = null, tint = MareaCyan) },
        title = { Text("Respaldo", color = MareaText, fontWeight = FontWeight.ExtraBold) },
        text = {
            Text(
                "Guarda tus playlists, tu historial y tus ajustes de sonido en un archivo para no " +
                    "perderlos al cambiar de teléfono. Las canciones descargadas se vuelven a descargar.",
                color = MareaTextSecondary
            )
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onExport) {
                Text("Guardar respaldo", color = MareaCyan, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onImport) {
                Text("Importar", color = MareaText)
            }
        }
    )
}

private fun playlistCover(playlist: LocalPlaylist): String = playlist.coverUrl.ifBlank {
    playlist.tracks.firstOrNull { it.bestCoverUrl.isNotBlank() }?.bestCoverUrl.orEmpty()
}

/** Tarjeta de la cuadrícula (Square `GridTile`): mantener presionado para eliminar. */
@androidx.compose.runtime.Composable
private fun LibraryGridTile(playlist: LocalPlaylist, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(
        Modifier
            .com_marea_press()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        CoverArt(
            url = playlistCover(playlist),
            shape = RoundedCornerShape(20.dp),
            requestSize = 460,
            fallback = Icons.AutoMirrored.Rounded.PlaylistPlay,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .softShadow(RoundedCornerShape(20.dp), 18.dp)
        )
        Text(
            playlist.name,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MareaText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp)
        )
        Text(
            songCount(playlist.tracks.size),
            style = MaterialTheme.typography.bodySmall,
            color = MareaTextSecondary,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}

/** Fila de la lista (Square `ListRow`). */
@androidx.compose.runtime.Composable
private fun LibraryListRow(playlist: LocalPlaylist, onClick: () -> Unit, onLongClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .com_marea_press(0.98f)
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverArt(
            url = playlistCover(playlist),
            shape = RoundedCornerShape(14.dp),
            requestSize = 160,
            fallback = Icons.AutoMirrored.Rounded.PlaylistPlay,
            modifier = Modifier.size(52.dp).softShadow(RoundedCornerShape(14.dp), 10.dp)
        )
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Text(
                playlist.name,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MareaText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(songCount(playlist.tracks.size), style = MaterialTheme.typography.bodySmall, color = MareaTextSecondary)
        }
    }
}

private fun Modifier.com_marea_press(scale: Float = 0.96f): Modifier = this.then(Modifier.pressScale(scale))
