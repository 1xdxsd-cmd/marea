package com.marea.music.ui.components

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marea.music.domain.model.TrackItem
import com.marea.music.ui.ArtistUiState
import com.marea.music.ui.theme.MareaBg
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaTextSecondary
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import com.marea.music.ui.theme.MareaOnAccent

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistSheet(
    state: ArtistUiState,
    similarArtists: List<com.marea.music.data.history.TopArtist> = emptyList(),
    onPlayRadio: () -> Unit = {},
    onOpenArtist: (String) -> Unit = {},
    /** Foto oficial del artista (nítida); si no hay, se usa la portada de una canción. */
    artistPhoto: String? = null,
    currentTrackId: String?,
    onDismiss: () -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onPlayShuffled: (List<TrackItem>) -> Unit,
    onDownloadTrack: (TrackItem) -> Unit,
    onAddToPlaylist: (TrackItem) -> Unit,
    onDeleteTrack: (TrackItem) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val allArtistTracks = state.downloadedTracks + state.recommendedTracks

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MareaBg,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        val heroCover = artistPhoto?.takeIf { it.isNotBlank() }
            ?: allArtistTracks.firstOrNull { it.bestCoverUrl.isNotBlank() }?.bestCoverUrl.orEmpty()
        Box(modifier = Modifier.fillMaxSize()) {
        MareaBackdrop {}
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(380.dp)
            ) {
                // Foto a sangre del artista que se funde hacia abajo (estilo Square).
                CoverArt(
                    url = heroCover,
                    modifier = Modifier.fillMaxSize(),
                    shape = androidx.compose.ui.graphics.RectangleShape,
                    requestSize = 1000,
                    fallback = Icons.Rounded.Person
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                0f to Color.Black.copy(alpha = 0.35f),
                                0.45f to Color.Transparent,
                                1f to MareaBg
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(18.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Spacer(Modifier.weight(1f))
                        GlassIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Cerrar",
                            onClick = onDismiss,
                            size = 40.dp,
                            iconSize = 20.dp
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    // Kinetic type: el nombre gigante entra letra por letra.
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        KineticText(
                            text = state.artistName.uppercase(),
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontFamily = com.marea.music.ui.theme.BricolageGrotesque,
                                fontWeight = FontWeight.Black,
                                fontSize = 44.sp,
                                lineHeight = 46.sp
                            ),
                            color = MareaText,
                            stepMs = 35L
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GlassIconButton(
                            icon = Icons.Rounded.Radio,
                            contentDescription = "Radio de ${state.artistName}",
                            onClick = onPlayRadio,
                            size = 54.dp
                        )
                        Box(
                            modifier = Modifier
                                .size(78.dp)
                                .pressScale()
                                .glow(MareaAccent, spread = 12.dp, alpha = 0.4f)
                                .clip(CircleShape)
                                .background(MareaText, CircleShape)
                                .clickable(enabled = allArtistTracks.isNotEmpty()) {
                                    onPlayTrack(allArtistTracks.first(), allArtistTracks)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.PlayArrow,
                                contentDescription = "Reproducir",
                                tint = com.marea.music.ui.theme.MareaAccentDeep,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        GlassIconButton(
                            icon = Icons.Rounded.Shuffle,
                            contentDescription = "Aleatorio",
                            onClick = { if (allArtistTracks.isNotEmpty()) onPlayShuffled(allArtistTracks) },
                            size = 54.dp
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 80.dp)
            ) {
                if (similarArtists.isNotEmpty()) {
                    item(contentType = "similar") {
                        Column {
                            GlassSectionTitle(
                                title = "Artistas similares",
                                subtitle = "Toca para ver, o escucha su radio",
                                modifier = Modifier.padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)
                            )
                            androidx.compose.foundation.lazy.LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(similarArtists, key = { "sim_${it.name}" }) { artist ->
                                    Column(
                                        modifier = Modifier
                                            .width(84.dp)
                                            .pressScale()
                                            .clip(RoundedCornerShape(12.dp))
                                            .clickable { onOpenArtist(artist.name) },
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        CoverArt(
                                            url = artist.coverUrl,
                                            modifier = Modifier
                                                .size(76.dp)
                                                .border(2.dp, Glass.accent, CircleShape),
                                            shape = CircleShape,
                                            requestSize = 240,
                                            fallback = Icons.Rounded.Person
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            artist.name,
                                            color = MareaText,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(contentType = "header") {
                    GlassSectionTitle(
                        title = "Descargadas",
                        subtitle = if (state.downloadedTracks.size == 1) "1 canción" else "${state.downloadedTracks.size} canciones",
                        modifier = Modifier.padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 6.dp)
                    )
                }

                if (state.downloadedTracks.isEmpty()) {
                    item(contentType = "empty_downloaded") {
                        Text(
                            text = "Sin canciones descargadas",
                            color = MareaTextSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                } else {
                    items(state.downloadedTracks, key = { "dl_${it.id}" }, contentType = { "track" }) { track ->
                        TrackRow(
                            track = track,
                            isPlaying = track.id == currentTrackId,
                            onClick = { onPlayTrack(track, state.downloadedTracks) },
                            onDownloadClick = { onDownloadTrack(track) },
                            onAddToPlaylist = { onAddToPlaylist(track) },
                            onDeleteTrack = { onDeleteTrack(track) }
                        )
                    }
                }

                item(contentType = "header_recs") {
                    Spacer(modifier = Modifier.height(12.dp))
                    GlassSectionTitle(
                        title = "Más de ${state.artistName}",
                        modifier = Modifier.padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 6.dp)
                    )
                }

                when {
                    state.isLoadingRecommendations -> {
                        item(contentType = "loading_recs") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(color = MareaCyan, strokeWidth = 2.5.dp)
                            }
                        }
                    }

                    state.recommendedTracks.isEmpty() -> {
                        item(contentType = "empty_recs") {
                            Text(
                                text = "Sin resultados disponibles",
                                color = MareaTextSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    }

                    else -> {
                        items(state.recommendedTracks, key = { "rec_${it.id}" }, contentType = { "track" }) { track ->
                            TrackRow(
                                track = track,
                                isPlaying = track.id == currentTrackId,
                                onClick = { onPlayTrack(track, state.recommendedTracks) },
                                onDownloadClick = { onDownloadTrack(track) },
                                onAddToPlaylist = { onAddToPlaylist(track) }
                            )
                        }
                    }
                }
            }
        }
        }
    }
}
