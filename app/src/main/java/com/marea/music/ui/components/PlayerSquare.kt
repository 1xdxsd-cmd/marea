package com.marea.music.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marea.music.domain.model.DownloadStatus
import com.marea.music.domain.model.TrackItem
import com.marea.music.player.PlaybackUiState
import com.marea.music.ui.theme.BricolageGrotesque
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary

/** Vidrio líquido: relleno translúcido con un borde de luz más fuerte arriba (como Square/iOS). */
internal val LiquidFill = Brush.verticalGradient(
    listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.06f))
)
internal val LiquidRim = Brush.verticalGradient(
    listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f), MareaAccent.copy(alpha = 0.35f))
)

/**
 * Cápsula de vidrio con el título y el artista (cambian con una animación), el botón de radio del
 * artista y el corazón de Me gusta. Diseño tomado del reproductor de Square.
 */
@Composable
internal fun TitleCapsule(
    track: TrackItem,
    playbackState: PlaybackUiState,
    isLiked: Boolean,
    onToggleLike: () -> Unit,
    onArtistClick: (String) -> Unit,
    onPlayArtistRadio: () -> Unit
) {
    val shape = RoundedCornerShape(30.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(LiquidFill, shape)
            .border(1.dp, LiquidRim, shape)
            .padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AnimatedContent(
            targetState = track,
            contentKey = { it.id },
            transitionSpec = {
                (fadeIn(tween(240, easing = MareaEasing.Out)) +
                    slideInVertically(tween(240, easing = MareaEasing.Out)) { it / 4 }) togetherWith fadeOut(tween(120))
            },
            modifier = Modifier.weight(1f),
            label = "capsuleTitle"
        ) { shown ->
            Column {
                Text(
                    text = shown.cleanTitle.ifBlank { shown.title },
                    color = MareaText,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = BricolageGrotesque,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 21.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (playbackState.isAd) "Tu música sigue en unos segundos" else shown.artist,
                    color = MareaText.copy(alpha = 0.7f),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = !playbackState.isAd && !shown.isPodcast && shown.artist.isNotBlank()) {
                            onArtistClick(shown.artist)
                        }
                )
            }
        }
        if (!playbackState.isAd && !track.isPodcast) {
            CapsuleButton(icon = Icons.Rounded.Radio, description = "Radio del artista", onClick = onPlayArtistRadio)
            Spacer(Modifier.width(6.dp))
            val heartScale by animateFloatAsState(
                targetValue = if (isLiked) 1.08f else 1f,
                animationSpec = spring(dampingRatio = 0.45f, stiffness = 500f),
                label = "heart"
            )
            CapsuleButton(
                icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                description = if (isLiked) "Quitar de Me gusta" else "Me gusta",
                onClick = onToggleLike,
                tint = if (isLiked) MareaCyan else MareaText,
                modifier = Modifier.graphicsLayer { scaleX = heartScale; scaleY = heartScale }
            )
        }
    }
}

@Composable
private fun CapsuleButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MareaText
) {
    Box(
        modifier = modifier
            .size(46.dp)
            .pressScale(0.88f)
            .clip(CircleShape)
            .background(LiquidFill, CircleShape)
            .border(1.dp, LiquidRim, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/**
 * Barra de modos del reproductor (vidrio): Portada y Letra cambian lo que se ve arriba, con una
 * píldora que se desliza; Cola, Efectos y Más abren su panel.
 */
@Composable
internal fun PlayerModeBar(
    mode: Int,
    lyricsAvailable: Boolean,
    effectsActive: Boolean,
    onCover: () -> Unit,
    onLyrics: () -> Unit,
    onQueue: () -> Unit,
    onEffects: () -> Unit,
    onMore: () -> Unit
) {
    val shape = RoundedCornerShape(30.dp)
    val items = listOf(
        Triple(Icons.Rounded.Album, "Portada", onCover),
        Triple(Icons.Rounded.Lyrics, "Letra", onLyrics),
        Triple(Icons.AutoMirrored.Rounded.QueueMusic, "Cola", onQueue),
        Triple(Icons.Rounded.AutoAwesome, "Efectos", onEffects),
        Triple(Icons.Rounded.MoreHoriz, "Más", onMore)
    )
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .clip(shape)
            .background(LiquidFill, shape)
            .border(1.dp, LiquidRim, shape)
            .padding(5.dp)
    ) {
        val slot = maxWidth / items.size
        val x by animateDpAsState(slot * mode, spring(dampingRatio = 0.85f, stiffness = 500f), label = "modePill")
        Box(
            modifier = Modifier
                .offset(x = x)
                .width(slot)
                .height(44.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.30f), Color.White.copy(alpha = 0.14f))))
        )
        Row {
            items.forEachIndexed { index, (icon, label, action) ->
                val selected = index == mode
                val enabled = index != 1 || lyricsAvailable
                val active = selected || (index == 3 && effectsActive)
                Box(
                    modifier = Modifier
                        .width(slot)
                        .height(44.dp)
                        .pressScale(0.86f)
                        .clickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = action
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        icon,
                        contentDescription = label,
                        tint = when {
                            !enabled -> MareaTextSecondary.copy(alpha = 0.35f)
                            active -> if (index == 3 && !selected) MareaCyan else MareaText
                            else -> MareaText.copy(alpha = 0.7f)
                        },
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

/** "Más": todo lo que no cabe en la pantalla principal del reproductor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerMoreSheet(
    track: TrackItem,
    onDismiss: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit,
    onVolume: () -> Unit,
    onSleepTimer: () -> Unit,
    onEqualizer: () -> Unit,
    onArtist: () -> Unit,
    onArtistRadio: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverArt(url = track.bestCoverUrl, modifier = Modifier.size(52.dp), shape = RoundedCornerShape(12.dp), requestSize = 200)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        track.cleanTitle.ifBlank { track.title },
                        color = MareaText,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(track.artist, color = MareaTextSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                }
            }
            Spacer(Modifier.height(14.dp))
            val downloadLabel = when (track.downloadStatus) {
                DownloadStatus.COMPLETED -> "Descargada"
                DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.TAGGING -> "Descargando…"
                else -> "Descargar"
            }
            val rows = listOfNotNull(
                Triple(Icons.AutoMirrored.Rounded.PlaylistAdd, "Agregar a playlist", onAddToPlaylist),
                if (!track.isPodcast) Triple(Icons.Rounded.Download, downloadLabel, onDownload) else null,
                if (!track.isPodcast) Triple(Icons.Rounded.Radio, "Radio del artista", onArtistRadio) else null,
                if (!track.isPodcast) Triple(Icons.Rounded.Person, "Ver artista", onArtist) else null,
                Triple(Icons.AutoMirrored.Rounded.VolumeUp, "Subir volumen", onVolume),
                Triple(Icons.Rounded.Bedtime, "Temporizador para dormir", onSleepTimer),
                Triple(Icons.Rounded.GraphicEq, "Ecualizador", onEqualizer)
            )
            val shape = RoundedCornerShape(20.dp)
            Column(modifier = Modifier.glass(shape)) {
                rows.forEach { (icon, label, action) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onDismiss()
                                action()
                            }
                            .padding(horizontal = 18.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(icon, contentDescription = null, tint = MareaCyan, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(14.dp))
                        Text(
                            label,
                            color = MareaText,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                }
            }
        }
    }
}
