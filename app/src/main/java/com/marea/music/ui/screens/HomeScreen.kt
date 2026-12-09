package com.marea.music.ui.screens

import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.marea.music.data.history.TopArtist
import com.marea.music.domain.model.LocalPlaylist
import com.marea.music.domain.model.TrackItem
import com.marea.music.ui.components.ArtworkBackdrop
import com.marea.music.ui.components.CoverArt
import com.marea.music.ui.components.pressScale
import com.marea.music.ui.components.enterOnce
import com.marea.music.ui.theme.MareaAccentDeep
import com.marea.music.ui.components.Glass
import com.marea.music.ui.components.GlassIconButton
import com.marea.music.ui.components.GlassSectionTitle
import com.marea.music.ui.components.NeonTag
import com.marea.music.ui.components.NowPlayingBars
import com.marea.music.ui.components.OneClickDownloadButton
import com.marea.music.ui.components.glass
import com.marea.music.ui.components.glassFieldColors
import com.marea.music.ui.components.glow
import com.marea.music.ui.theme.MareaBg
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.BricolageGrotesque
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCard
import com.marea.music.ui.theme.MareaOnAccent
import com.marea.music.ui.theme.MareaSurface
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary
import java.util.Calendar

@Composable
fun HomeScreen(
    userName: String,
    playlists: List<LocalPlaylist>,
    recommendations: List<TrackItem>,
    isLoadingRecommendations: Boolean,
    topTracks: List<TrackItem>,
    topArtists: List<TopArtist>,
    artistMix: List<TrackItem>,
    isLoadingArtistMix: Boolean,
    currentTrackId: String?,
    onSearchSubmit: (String) -> Unit,
    onRefreshRecommendations: () -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onDownloadTrack: (TrackItem) -> Unit,
    onAddToPlaylist: (TrackItem) -> Unit,
    onArtistClick: (String) -> Unit,
    onPlayArtist: (String) -> Unit,
    recentTracks: List<TrackItem> = emptyList(),
    monthTopTracks: List<TrackItem> = emptyList(),
    dayMix: List<TrackItem> = emptyList(),
    scrollToTopSignal: Int = 0,
    weekTopTracks: List<TrackItem> = emptyList(),
    similarArtists: List<TopArtist> = emptyList(),
    onPlayPersonalRadio: (Boolean) -> Unit = {},
    onPlayArtistRadio: (String) -> Unit = {},
    isPlaying: Boolean = false,
    onOpenAccount: () -> Unit = {},
    onOpenMood: (label: String, query: String) -> Unit = { _, _ -> }
) {
    var topQuery by remember { mutableStateOf("") }
    // "Tu radio": semanal o mensual.
    var radioWeekly by remember { mutableStateOf(true) }
    val shownTop = (if (radioWeekly) weekTopTracks else monthTopTracks)
        .ifEmpty { monthTopTracks }
        .ifEmpty { topTracks }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Tocar "Inicio" estando en Inicio regresa arriba.
    androidx.compose.runtime.LaunchedEffect(scrollToTopSignal) {
        if (scrollToTopSignal > 0) listState.animateScrollToItem(0)
    }
    val clipboard = LocalClipboardManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // Diseño de Square: cabecera con saludo y avatar, chips de ánimo, encabezados grandes con
    // una línea pequeña encima, "Selección rápida" en columnas y tarjetas con sombra suave.
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = com.marea.music.ui.components.LocalBottomInset.current)
    ) {
        item(contentType = "header") {
            Box {
                com.marea.music.ui.components.MeshGradientBackground(
                    accent = MareaAccent,
                    intensity = 0.8f,
                    modifier = Modifier.matchParentSize()
                )
                Column {
                    SquareHomeHeader(
                        greeting = greeting(userName),
                        initial = userName.trim().take(1).uppercase().ifBlank { "M" },
                        onAvatar = onOpenAccount
                    )
                    MoodChips(onMood = onOpenMood)
                }
            }
        }

        // Escenario: tarjetas grandes que se deslizan con profundidad (mezcla, radios, artistas).
        val stagePages = buildList {
            val part = when (com.marea.music.ui.dayPartIndex(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))) {
                0 -> "de la mañana"
                1 -> "de la tarde"
                else -> "de la noche"
            }
            if (dayMix.isNotEmpty()) add(
                StagePage("HECHA PARA TI", "Tu mezcla $part", dayMix.take(3).joinToString(", ") { it.artist },
                    dayMix.take(4).map { it.bestCoverUrl }, 0) { onPlayTrack(dayMix.first(), dayMix) }
            )
            val radioSeeds = weekTopTracks.ifEmpty { monthTopTracks }.ifEmpty { topTracks }
            if (radioSeeds.isNotEmpty()) {
                add(StagePage("RADIO SEMANAL", "Tu semana en Marea", "Tus favoritas y canciones parecidas",
                    radioSeeds.take(4).map { it.bestCoverUrl }, 1) { onPlayPersonalRadio(true) })
                add(StagePage("RADIO MENSUAL", "Tu mes en Marea", "Lo que más suena este mes y más",
                    monthTopTracks.ifEmpty { radioSeeds }.take(4).map { it.bestCoverUrl }, 2) { onPlayPersonalRadio(false) })
            }
            recentTracks.firstOrNull()?.let { last ->
                add(StagePage("SIGUE ESCUCHANDO", last.cleanTitle.ifBlank { last.title }, last.artist,
                    listOf(last.bestCoverUrl), 3) { onPlayTrack(last, recentTracks) })
            }
            topArtists.take(3).forEach { artist ->
                add(StagePage("RADIO DE ARTISTA", artist.name, "Y artistas parecidos",
                    listOf(artist.coverUrl), 4) { onPlayArtistRadio(artist.name) })
            }
        }
        if (stagePages.isNotEmpty()) {
            item(contentType = "stage") {
                Box(Modifier.enterOnce(0).padding(top = 16.dp)) { HomeStage(stagePages) }
            }
        }

        // Selección rápida: lo que más te gusta y recomendaciones, en columnas de 4.
        val quick = (shownTop + recommendations).distinctBy { it.id }.take(20)
        if (quick.isNotEmpty()) {
            item(contentType = "quick") {
                Column(Modifier.enterOnce(1)) {
                    SquareHeading("Selección rápida", strapline = "Empieza la radio con una canción")
                    QuickPicks(tracks = quick, currentTrackId = currentTrackId) { i -> onPlayTrack(quick[i], quick) }
                }
            }
        }

        if (recentTracks.size >= 2) {
            item(contentType = "recent") {
                Column(Modifier.enterOnce(2)) {
                    SquareHeading("Volver a escuchar")
                    SquareCarousel(recentTracks) { track ->
                        SquareTrackTile(track, playing = track.id == currentTrackId) { onPlayTrack(track, recentTracks) }
                    }
                }
            }
        }

        if (shownTop.isNotEmpty()) {
            item(contentType = "radio") {
                Column(Modifier.enterOnce(3)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Box(Modifier.weight(1f)) {
                            SquareHeading(
                                if (radioWeekly) "Tu radio semanal" else "Tu radio mensual",
                                strapline = if (radioWeekly) "Lo que más escuchaste esta semana" else "Lo que más escuchaste este mes"
                            )
                        }
                        SquarePlayButton(Modifier.padding(end = 20.dp)) { onPlayPersonalRadio(radioWeekly) }
                    }
                    Row(
                        modifier = Modifier.padding(start = 20.dp, top = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        com.marea.music.ui.components.GlassChip(text = "Semanal", selected = radioWeekly, onClick = { radioWeekly = true })
                        com.marea.music.ui.components.GlassChip(text = "Mensual", selected = !radioWeekly, onClick = { radioWeekly = false })
                    }
                    QuickPicks(tracks = shownTop, currentTrackId = currentTrackId) { i -> onPlayTrack(shownTop[i], shownTop) }
                }
            }
        }

        if (topArtists.isNotEmpty()) {
            item(contentType = "artist_radios") {
                Column(Modifier.enterOnce(4)) {
                    SquareHeading("Radios de tus artistas", strapline = "Radio")
                    SquareCarousel(topArtists) { artist ->
                        SquareArtistTile(artist.name, artist.coverUrl, subtitle = "Y artistas parecidos") {
                            onPlayArtistRadio(artist.name)
                        }
                    }
                }
            }
        }

        if (artistMix.isNotEmpty()) {
            item(contentType = "mix") {
                Column(Modifier.enterOnce(5)) {
                    SquareHeading("De tus artistas", strapline = "Más canciones de quienes escuchas")
                    SquareCarousel(artistMix) { track ->
                        SquareTrackTile(track, playing = track.id == currentTrackId) { onPlayTrack(track, artistMix) }
                    }
                }
            }
        }

        if (similarArtists.isNotEmpty()) {
            item(contentType = "similar") {
                Column(Modifier.enterOnce(6)) {
                    SquareHeading("Artistas similares", strapline = "Parecidos a lo que más escuchas")
                    SquareCarousel(similarArtists) { artist ->
                        SquareArtistTile(artist.name, artist.coverUrl, subtitle = "Artista") { onArtistClick(artist.name) }
                    }
                }
            }
        }

        if (playlists.isNotEmpty()) {
            item(contentType = "playlists") {
                Column(Modifier.enterOnce(7)) {
                    SquareHeading("Tus playlists")
                    SquareCarousel(playlists) { playlist ->
                        val cover = playlist.coverUrl.ifBlank {
                            playlist.tracks.firstOrNull { it.bestCoverUrl.isNotBlank() }?.bestCoverUrl.orEmpty()
                        }
                        SquarePlaylistTile(playlist.name, "${playlist.tracks.size} canciones", cover) {
                            playlist.tracks.firstOrNull()?.let { first -> onPlayTrack(first, playlist.tracks) }
                        }
                    }
                }
            }
        }

        item(contentType = "recs") {
            Column(Modifier.enterOnce(8)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Box(Modifier.weight(1f)) { SquareHeading("Recomendado para ti", strapline = "Hecho con lo que escuchas") }
                    com.marea.music.ui.components.GlassIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Actualizar",
                        onClick = onRefreshRecommendations,
                        size = 40.dp,
                        iconSize = 20.dp,
                        modifier = Modifier.padding(end = 20.dp)
                    )
                }
                if (isLoadingRecommendations && recommendations.isEmpty()) {
                    LoadingBox(height = 160.dp)
                } else {
                    QuickPicks(tracks = recommendations, currentTrackId = currentTrackId) { i ->
                        onPlayTrack(recommendations[i], recommendations)
                    }
                }
            }
        }
    }
}

private fun greeting(userName: String): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val salute = when (hour) {
        in 5..11 -> "Buenos días"
        in 12..18 -> "Buenas tardes"
        else -> "Buenas noches"
    }
    val first = userName.trim().substringBefore(' ')
    return if (first.isBlank()) salute else "$salute, $first"
}

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String? = null,
    actionIcon: ImageVector? = null,
    actionLabel: String? = null,
    actionFilled: Boolean = true,
    onAction: () -> Unit = {}
) {
    GlassSectionTitle(
        title = title,
        subtitle = subtitle,
        modifier = Modifier.padding(start = 18.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
        trailing = {
            if (actionIcon != null) {
                if (actionFilled) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .glow(MareaAccent, spread = 8.dp, alpha = 0.4f)
                            .clip(CircleShape)
                            .background(Glass.accent, CircleShape)
                            .clickable(onClick = onAction),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(actionIcon, contentDescription = actionLabel, tint = MareaOnAccent)
                    }
                } else {
                    GlassIconButton(
                        icon = actionIcon,
                        contentDescription = actionLabel,
                        onClick = onAction,
                        size = 40.dp,
                        iconSize = 20.dp,
                        tint = MareaCyan
                    )
                }
            }
        }
    )
}

/** Tarjeta destacada con tu canción más escuchada, sobre su portada difuminada. */
@Composable
private fun HeroCard(
    track: TrackItem,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onArtistClick: () -> Unit
) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(176.dp)
            .clip(shape)
            .border(1.dp, Glass.border, shape)
            .clickable(onClick = onPlay)
    ) {
        ArtworkBackdrop(url = track.bestCoverUrl)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.horizontalGradient(listOf(MareaBg.copy(alpha = 0.55f), Color.Transparent)))
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                NeonTag("Tu #1")
                Spacer(Modifier.height(10.dp))
                Text(
                    text = track.cleanTitle.ifBlank { track.title },
                    color = MareaText,
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 22.sp,
                    lineHeight = 26.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = track.artist,
                    color = MareaCyan,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(enabled = track.artist.isNotBlank(), onClick = onArtistClick)
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .glow(MareaAccent, spread = 10.dp, alpha = 0.5f)
                            .clip(CircleShape)
                            .background(Glass.accent, CircleShape)
                            .clickable(onClick = onPlay),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Reproducir", tint = MareaOnAccent)
                    }
                    Spacer(Modifier.width(10.dp))
                    if (isPlaying) {
                        NowPlayingBars()
                        Spacer(Modifier.width(8.dp))
                        Text("Sonando ahora", color = MareaText, style = MaterialTheme.typography.labelMedium)
                    } else {
                        Text("Reproducir tu top", color = MareaText, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            CoverArt(
                url = track.bestCoverUrl,
                modifier = Modifier
                    .size(116.dp)
                    .glow(MareaAccent, spread = 14.dp, alpha = 0.35f)
                    .border(1.dp, Glass.border, RoundedCornerShape(22.dp)),
                shape = RoundedCornerShape(22.dp),
                requestSize = 360
            )
        }
    }
}

@Composable
private fun LoadingBox(height: Dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(color = MareaCyan, strokeWidth = 2.5.dp)
    }
}

@Composable
private fun Cover(url: String, size: Dp, shape: RoundedCornerShape, fallbackIcon: ImageVector = Icons.Rounded.MusicNote) {
    CoverArt(url = url, modifier = Modifier.size(size), shape = shape, requestSize = 360, fallback = fallbackIcon)
}

/** Fila compacta: portada pequeña, título, artista y acciones (en vez de las tarjetas grandes). */
@Composable
private fun CompactTrackRow(
    track: TrackItem,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onArtistClick: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit,
    rank: Int? = null
) {
    val rowShape = RoundedCornerShape(18.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 2.dp)
            .clip(rowShape)
            .then(
                if (isPlaying) Modifier
                    .background(Glass.selected, rowShape)
                    .border(1.dp, Glass.border, rowShape)
                else Modifier
            )
            .clickable(onClick = onPlay)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (rank != null) {
            Text(
                text = rank.toString().padStart(2, '0'),
                style = TextStyle(
                    brush = if (rank <= 3) Glass.accent else Brush.linearGradient(
                        listOf(MareaTextSecondary, MareaTextSecondary)
                    ),
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 18.sp,
                    textAlign = TextAlign.Center
                ),
                modifier = Modifier.width(30.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Box(modifier = Modifier.size(52.dp), contentAlignment = Alignment.Center) {
            Cover(url = track.bestCoverUrl, size = 52.dp, shape = RoundedCornerShape(14.dp))
            if (isPlaying) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.Black.copy(alpha = 0.45f)),
                    contentAlignment = Alignment.Center
                ) { NowPlayingBars() }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.cleanTitle.ifBlank { track.title },
                color = if (isPlaying) MareaCyan else MareaText,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                color = MareaTextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(enabled = track.artist.isNotBlank(), onClick = onArtistClick)
            )
        }
        IconButton(onClick = onAddToPlaylist, modifier = Modifier.size(40.dp)) {
            Icon(
                Icons.AutoMirrored.Rounded.PlaylistAdd,
                contentDescription = "Agregar a playlist",
                tint = MareaTextSecondary
            )
        }
        OneClickDownloadButton(
            status = track.downloadStatus,
            progress = track.downloadProgress,
            onClick = onDownload
        )
    }
}

@Composable
private fun CoverCard(
    title: String,
    subtitle: String,
    coverUrl: String,
    onClick: () -> Unit,
    highlighted: Boolean = false,
    fallbackIcon: ImageVector = Icons.Rounded.MusicNote
) {
    Column(
        modifier = Modifier
            .width(152.dp)
            .pressScale()
            .glass(RoundedCornerShape(22.dp))
            .clickable(onClick = onClick)
            .padding(6.dp)
    ) {
        Box {
            Cover(url = coverUrl, size = 140.dp, shape = RoundedCornerShape(17.dp), fallbackIcon = fallbackIcon)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(34.dp)
                    .glow(MareaAccent, spread = 6.dp, alpha = 0.45f)
                    .clip(CircleShape)
                    .background(Glass.accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (highlighted) {
                    NowPlayingBars(color = MareaOnAccent, height = 12.dp, barWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MareaOnAccent, modifier = Modifier.size(20.dp))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            color = if (highlighted) MareaCyan else MareaText,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Text(
            text = subtitle,
            color = MareaTextSecondary,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)
        )
    }
}

@Composable
private fun ArtistBubble(
    artist: TopArtist,
    onOpen: () -> Unit,
    onPlay: () -> Unit
) {
    Column(
        modifier = Modifier
            .width(88.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onOpen),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .glow(MareaAccent, spread = 6.dp, alpha = 0.25f)
                    .clip(CircleShape)
                    .border(2.dp, Glass.accent, CircleShape)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(MareaCard),
                contentAlignment = Alignment.Center
            ) {
                if (artist.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = artist.coverUrl,
                        contentDescription = artist.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Rounded.Person, contentDescription = null, tint = MareaTextSecondary)
                }
            }
            Surface(
                onClick = onPlay,
                shape = CircleShape,
                color = MareaAccent,
                border = androidx.compose.foundation.BorderStroke(2.dp, MareaBg),
                modifier = Modifier
                    .size(30.dp)
                    .align(Alignment.BottomEnd)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.PlayArrow,
                        contentDescription = "Reproducir ${artist.name}",
                        tint = MareaOnAccent,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = artist.name,
            color = MareaText,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** "Tu mezcla de la tarde": portadas apiladas y botón para reproducirla. */
@Composable
private fun DayMixCard(tracks: List<TrackItem>, isPlaying: Boolean, onPlay: () -> Unit) {
    val part = when (com.marea.music.ui.dayPartIndex(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))) {
        0 -> "de la mañana"
        1 -> "de la tarde"
        else -> "de la noche"
    }
    val shape = RoundedCornerShape(28.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .glass(shape)
            .clickable(onClick = onPlay)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(width = 112.dp, height = 88.dp)) {
            tracks.take(3).reversed().forEachIndexed { i, t ->
                val offset = (2 - i) * 12
                CoverArt(
                    url = t.bestCoverUrl,
                    shape = RoundedCornerShape(16.dp),
                    requestSize = 240,
                    modifier = Modifier
                        .padding(start = (24 - offset).dp, top = (offset / 3).dp)
                        .size(80.dp)
                        .graphicsLayer {
                            rotationZ = (i - 1) * 6f
                            alpha = 0.55f + i * 0.22f
                        }
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            NeonTag("Hecha para ti")
            Spacer(Modifier.height(6.dp))
            Text(
                "Tu mezcla $part",
                color = MareaText,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                tracks.take(3).joinToString(", ") { it.artist }.ifBlank { "${tracks.size} canciones" },
                color = MareaTextSecondary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(48.dp)
                .glow(MareaAccent, spread = 8.dp, alpha = if (isPlaying) 0.55f else 0.35f)
                .clip(CircleShape)
                .background(Glass.accent, CircleShape)
                .clickable(onClick = onPlay),
            contentAlignment = Alignment.Center
        ) {
            if (isPlaying) {
                NowPlayingBars(height = 14.dp, barWidth = 3.dp)
            } else {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Reproducir mezcla", tint = MareaOnAccent)
            }
        }
    }
}

/** Tarjeta grande de "Tu radio semanal / mensual" con portadas en abanico. */
@Composable
private fun PersonalRadioCard(weekly: Boolean, tracks: List<TrackItem>, onPlay: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(150.dp)
            .pressScale()
            .clip(shape)
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    if (weekly) listOf(MareaAccentDeep, MareaAccent, MareaCyan)
                    else listOf(com.marea.music.ui.theme.MareaViolet, MareaAccentDeep, MareaAccent)
                ),
                shape
            )
            .border(1.dp, Glass.border, shape)
            .clickable(onClick = onPlay)
    ) {
        // Portadas en abanico a la derecha.
        tracks.take(3).forEachIndexed { i, t ->
            CoverArt(
                url = t.bestCoverUrl,
                shape = RoundedCornerShape(16.dp),
                requestSize = 240,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = (18 + i * 30).dp)
                    .size(92.dp)
                    .graphicsLayer {
                        rotationZ = (i - 1) * -8f
                        alpha = 1f - i * 0.18f
                    }
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 20.dp, end = 170.dp)
        ) {
            Text(
                if (weekly) "RADIO SEMANAL" else "RADIO MENSUAL",
                color = MareaOnAccent.copy(alpha = 0.75f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.6.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(
                if (weekly) "Tu semana en Marea" else "Tu mes en Marea",
                color = MareaOnAccent,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                maxLines = 2
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(MareaOnAccent)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = MareaAccent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Escuchar", color = MareaText, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
        }
    }
}

/** "Radio de X": portada del artista con un aro de luz y el nombre. */
@Composable
private fun ArtistRadioCard(artist: TopArtist, onPlay: () -> Unit, onOpen: () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .width(150.dp)
            .pressScale()
            .glass(shape)
            .clickable(onClick = onPlay)
            .padding(8.dp)
    ) {
        Box {
            CoverArt(
                url = artist.coverUrl,
                shape = RoundedCornerShape(16.dp),
                requestSize = 480,
                modifier = Modifier.size(134.dp)
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(androidx.compose.ui.graphics.Color.Transparent, MareaAccentDeep.copy(alpha = 0.75f))
                        )
                    )
            )
            Text(
                "RADIO",
                color = MareaOnAccent,
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.6.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MareaCyan)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Glass.accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Escuchar radio", tint = MareaOnAccent)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            artist.name,
            color = MareaText,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(onClick = onOpen)
        )
        Text(
            "Y artistas parecidos",
            color = MareaTextSecondary,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1
        )
    }
}

/** Una tarjeta del escenario de Inicio. [style] elige su degradado. */
private class StagePage(
    val kicker: String,
    val title: String,
    val subtitle: String,
    val covers: List<String>,
    val style: Int,
    val onPlay: () -> Unit
)

/**
 * Escenario de Inicio: tarjetas grandes en carrusel con profundidad 3D. La del centro queda al
 * frente; las de los lados se inclinan, se encogen y se oscurecen. Idea tomada del inicio
 * "Olimpo" de Apolo Music.
 */
@Composable
private fun HomeStage(pages: List<StagePage>) {
    val pagerState = androidx.compose.foundation.pager.rememberPagerState { pages.size }
    androidx.compose.foundation.pager.HorizontalPager(
        state = pagerState,
        contentPadding = PaddingValues(horizontal = 36.dp),
        pageSpacing = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .height(250.dp)
    ) { page ->
        val item = pages[page]
        val offset = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction)
        val abs = kotlin.math.abs(offset).coerceIn(0f, 1f)
        StageCard(
            item = item,
            modifier = Modifier.graphicsLayer {
                val scale = 1f - 0.12f * abs
                scaleX = scale
                scaleY = scale
                rotationY = offset * -14f
                cameraDistance = 14f * density
                alpha = 1f - 0.45f * abs
                translationX = offset * 18.dp.toPx()
            }
        )
    }
}

@Composable
private fun StageCard(item: StagePage, modifier: Modifier) {
    val shape = RoundedCornerShape(32.dp)
    val colors = when (item.style) {
        0 -> listOf(MareaAccentDeep, MareaAccent, MareaCyan)
        1 -> listOf(com.marea.music.ui.theme.MareaViolet, MareaAccentDeep, MareaAccent)
        2 -> listOf(androidx.compose.ui.graphics.Color(0xFF0B4F6C), MareaAccent, com.marea.music.ui.theme.MareaViolet)
        3 -> listOf(androidx.compose.ui.graphics.Color(0xFF10202B), androidx.compose.ui.graphics.Color(0xFF16293A), MareaAccentDeep)
        else -> listOf(androidx.compose.ui.graphics.Color(0xFF0378D4), com.marea.music.ui.theme.MareaViolet, androidx.compose.ui.graphics.Color(0xFF0B1720))
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .pressScale(0.97f)
            .glow(colors[1], spread = 10.dp, alpha = 0.25f)
            .clip(shape)
            .background(androidx.compose.ui.graphics.Brush.linearGradient(colors), shape)
            .border(1.dp, Glass.border, shape)
            .clickable(onClick = item.onPlay)
    ) {
        // Portadas: una grande o un mosaico difuminado de fondo + una al frente.
        val main = item.covers.firstOrNull().orEmpty()
        if (main.isNotBlank()) {
            AsyncImage(
                model = main,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.35f; scaleX = 1.2f; scaleY = 1.2f }
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(androidx.compose.ui.graphics.Color.Transparent, colors.first().copy(alpha = 0.92f))
                    )
                )
        )
        item.covers.take(3).forEachIndexed { i, url ->
            CoverArt(
                url = url,
                shape = RoundedCornerShape(18.dp),
                requestSize = 360,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = (18 + i * 10).dp, end = (18 + i * 22).dp)
                    .size((110 - i * 14).dp)
                    .graphicsLayer {
                        rotationZ = i * -7f
                        alpha = 1f - i * 0.2f
                    }
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(20.dp)
                .padding(end = 70.dp)
        ) {
            Text(
                item.kicker,
                color = MareaText.copy(alpha = 0.8f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.8.sp
            )
            Spacer(Modifier.height(4.dp))
            Text(
                item.title,
                color = MareaText,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.ExtraBold
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                item.subtitle,
                color = MareaText.copy(alpha = 0.75f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp)
                .size(54.dp)
                .pressScale(0.88f)
                .glow(MareaCyan, spread = 8.dp, alpha = 0.4f)
                .clip(CircleShape)
                .background(MareaText, CircleShape)
                .clickable(onClick = item.onPlay),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = "Reproducir", tint = MareaAccentDeep, modifier = Modifier.size(30.dp))
        }
    }
}

/** Vinilo: la portada al centro de un disco con surcos; gira si es lo que suena. */
@Composable
private fun VinylItem(track: TrackItem, spinning: Boolean, highlighted: Boolean, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "vinyl")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(6_000, easing = LinearEasing)),
        label = "vinylAngle"
    )
    Column(
        modifier = Modifier
            .width(124.dp)
            .pressScale()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(118.dp)
                .then(if (highlighted) Modifier.glow(MareaAccent, spread = 10.dp, alpha = 0.4f) else Modifier)
                .graphicsLayer { rotationZ = if (spinning) angle else 0f }
                .clip(CircleShape)
                .background(androidx.compose.ui.graphics.Color(0xFF050A0E))
                .drawBehind {
                    // Surcos del disco.
                    val c = center
                    for (i in 0 until 7) {
                        drawCircle(
                            color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.06f),
                            radius = size.minDimension / 2f - (4 + i * 5).dp.toPx(),
                            center = c,
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx())
                        )
                    }
                    // Reflejo.
                    drawCircle(
                        brush = androidx.compose.ui.graphics.Brush.sweepGradient(
                            listOf(
                                androidx.compose.ui.graphics.Color.Transparent,
                                androidx.compose.ui.graphics.Color.White.copy(alpha = 0.10f),
                                androidx.compose.ui.graphics.Color.Transparent,
                                androidx.compose.ui.graphics.Color.White.copy(alpha = 0.08f),
                                androidx.compose.ui.graphics.Color.Transparent
                            ),
                            center = c
                        ),
                        radius = size.minDimension / 2f
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            CoverArt(
                url = track.bestCoverUrl,
                shape = CircleShape,
                requestSize = 200,
                modifier = Modifier.size(58.dp)
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(MareaBg)
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            track.cleanTitle.ifBlank { track.title },
            color = if (highlighted) MareaCyan else MareaText,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            track.artist,
            color = MareaTextSecondary,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
