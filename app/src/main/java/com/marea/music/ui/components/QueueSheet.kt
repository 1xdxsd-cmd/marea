package com.marea.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marea.music.player.PlaybackUiState
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaOnAccent
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary

/**
 * La cola: lo que suena, lo que sigue (tocar para saltar, ✕ para quitar) y el interruptor de
 * radio infinita, que al acabar la cola sigue con música parecida.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    playbackState: PlaybackUiState,
    onJump: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onAutoRadioChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val queue = playbackState.queue
    val currentIndex = queue.indexOfFirst { it.id == playbackState.currentTrack?.id }
    val listState = rememberLazyListState()
    LaunchedEffect(Unit) {
        if (currentIndex > 0) listState.scrollToItem(currentIndex)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0E1C27),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                Modifier
                    .padding(vertical = 10.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .background(Glass.accentHorizontal, RoundedCornerShape(2.dp))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = MareaCyan)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Cola",
                    color = MareaText,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "${queue.size} canciones",
                    color = MareaTextSecondary,
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Spacer(Modifier.height(12.dp))

            // Radio infinita (Sonora / AURA Music).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .glass(RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.Radio, contentDescription = null, tint = MareaCyan, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Radio infinita",
                        color = MareaText,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                    Text(
                        if (playbackState.isExtendingRadio) "Buscando canciones parecidas…"
                        else "Al acabar la cola sigue con música parecida",
                        color = MareaTextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (playbackState.isExtendingRadio) {
                    CircularProgressIndicator(color = MareaCyan, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                }
                Switch(
                    checked = playbackState.autoRadio,
                    onCheckedChange = onAutoRadioChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MareaOnAccent,
                        checkedTrackColor = MareaAccent,
                        uncheckedTrackColor = Color.White.copy(alpha = 0.08f),
                        uncheckedBorderColor = Color.White.copy(alpha = 0.2f)
                    )
                )
            }
            Spacer(Modifier.height(10.dp))

            LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f)) {
                itemsIndexed(queue, key = { index, t -> "${index}_${t.id}" }) { index, track ->
                    val isCurrent = index == currentIndex
                    val isPast = currentIndex >= 0 && index < currentIndex
                    if (index == currentIndex + 1) {
                        Text(
                            "A continuación",
                            color = MareaTextSecondary,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(top = 12.dp, bottom = 6.dp, start = 4.dp)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (isCurrent) Glass.selected else androidx.compose.ui.graphics.SolidColor(Color.Transparent))
                            .clickable(enabled = !isCurrent) { onJump(index) }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .alpha(if (isPast) 0.45f else 1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CoverArt(
                            url = track.bestCoverUrl,
                            modifier = Modifier.size(46.dp),
                            shape = RoundedCornerShape(12.dp),
                            requestSize = 140
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                track.cleanTitle.ifBlank { track.title },
                                color = if (isCurrent) MareaCyan else MareaText,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                track.artist,
                                color = MareaTextSecondary,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isCurrent) {
                            NowPlayingBars(animate = playbackState.isPlaying, height = 14.dp, barWidth = 3.dp)
                        } else {
                            IconButton(onClick = { onRemove(index) }) {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = "Quitar de la cola",
                                    tint = MareaTextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
