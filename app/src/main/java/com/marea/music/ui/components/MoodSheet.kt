package com.marea.music.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marea.music.domain.model.TrackItem
import com.marea.music.ui.theme.BricolageGrotesque
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary

/**
 * Las canciones de un ánimo (Fiesta, Triste…): primero las ves y eliges una, o pones todas
 * en orden o en aleatorio.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoodSheet(
    label: String,
    loading: Boolean,
    tracks: List<TrackItem>,
    currentTrackId: String?,
    onDismiss: () -> Unit,
    onPlay: (TrackItem, List<TrackItem>) -> Unit,
    onDownload: (TrackItem) -> Unit,
    onArtistClick: (String) -> Unit,
    onAddToPlaylist: (TrackItem) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0B1720)
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text(
                    "MEZCLA",
                    style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
                    color = MareaTextSecondary
                )
                Text(
                    label,
                    color = MareaText,
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.Black,
                    fontSize = 34.sp
                )
                Text(
                    if (loading) "Buscando canciones…" else "${tracks.size} canciones · toca una para empezar",
                    color = MareaTextSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            if (!loading && tracks.isNotEmpty()) {
                Row(
                    Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GlowButton(
                        text = "Reproducir",
                        icon = Icons.Rounded.PlayArrow,
                        onClick = { onPlay(tracks.first(), tracks); onDismiss() },
                        modifier = Modifier.weight(1f)
                    )
                    GlowButton(
                        text = "Aleatorio",
                        icon = Icons.Rounded.Shuffle,
                        onClick = {
                            val shuffled = tracks.shuffled()
                            onPlay(shuffled.first(), shuffled)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            when {
                loading -> Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MareaCyan)
                }
                tracks.isEmpty() -> Text(
                    "No encontramos canciones para esta mezcla. Intenta otra.",
                    color = MareaTextSecondary,
                    modifier = Modifier.padding(24.dp)
                )
                else -> LazyColumn(
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(tracks, key = { it.id }) { track ->
                        TrackRow(
                            track = track,
                            isPlaying = track.id == currentTrackId,
                            onClick = { onPlay(track, tracks) },
                            onDownloadClick = { onDownload(track) },
                            onArtistClick = onArtistClick,
                            onAddToPlaylist = { onAddToPlaylist(track) }
                        )
                    }
                }
            }
        }
    }
}
