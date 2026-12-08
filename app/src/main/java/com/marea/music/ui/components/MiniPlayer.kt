package com.marea.music.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.launch
import kotlin.math.abs
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.ImageRequest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** Reproductor flotante de cristal sobre la barra de navegación. */
@Composable
fun MiniPlayer(
    playbackState: PlaybackUiState,
    onTogglePlayPause: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    onSwipeNext: () -> Boolean = { false },
    onSwipePrevious: () -> Boolean = { false },
    /** Sin margen exterior (dentro de la barra plegable, que ya lo pone). */
    edgeToEdge: Boolean = false,
    /** Esquinas de cápsula, como el mini reproductor de Square. */
    capsule: Boolean = false
) {
    val track = playbackState.currentTrack ?: return
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val swipeNext by rememberUpdatedState(onSwipeNext)
    val swipePrevious by rememberUpdatedState(onSwipePrevious)
    var widthPx by remember { mutableFloatStateOf(1f) }
    val position = LocalPlaybackPosition.current.collectAsState()
    val durationMs = playbackState.durationMs
    val context = LocalContext.current
    // Deja lista la portada grande para que el reproductor abra sin esperar la imagen.
    LaunchedEffect(track.bestCoverUrl) {
        if (track.bestCoverUrl.isNotBlank()) {
            context.imageLoader.enqueue(
                ImageRequest.Builder(context).data(track.bestCoverUrl).size(900).build()
            )
        }
    }
    val shape = if (capsule) RoundedCornerShape(50) else RoundedCornerShape(22.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (edgeToEdge) Modifier else Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            .frosted(shape, tint = Glass.frostTint, fallback = Glass.fillStrong)
            .background(Glass.selected, shape)
            .border(1.dp, Glass.border, shape)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .clickable(onClick = onExpand)
            // Desliza a la izquierda para la siguiente y a la derecha para la anterior.
            .pointerInput(playbackState.isAd) {
                if (playbackState.isAd) return@pointerInput
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = { tracker.resetTracking() },
                    onDragEnd = {
                        val velocity = tracker.calculateVelocity().x
                        scope.launch {
                            val value = offset.value
                            val threshold = widthPx * 0.3f
                            val flick = abs(velocity) > 1_100f && kotlin.math.sign(velocity) == kotlin.math.sign(value)
                            if (abs(value) > threshold || (flick && value != 0f)) {
                                val toNext = value < 0
                                offset.animateTo(if (toNext) -widthPx else widthPx, tween(180, easing = MareaEasing.Out))
                                val moved = if (toNext) swipeNext() else swipePrevious()
                                if (moved) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    // La nueva canción entra por el lado contrario.
                                    offset.snapTo(if (toNext) widthPx * 0.6f else -widthPx * 0.6f)
                                }
                            }
                            offset.animateTo(0f, spring(dampingRatio = 0.75f, stiffness = 420f))
                        }
                    },
                    onDragCancel = { scope.launch { offset.animateTo(0f, spring()) } },
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        scope.launch { offset.snapTo(offset.value + amount) }
                    }
                )
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = offset.value
                    alpha = 1f - (abs(offset.value) / widthPx).coerceIn(0f, 0.8f)
                }
                .padding(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CoverArt(
                url = track.bestCoverUrl,
                modifier = Modifier
                    .size(46.dp)
                    .glow(MareaAccent, spread = 6.dp, alpha = if (playbackState.isPlaying) 0.45f else 0.15f),
                shape = RoundedCornerShape(14.dp),
                requestSize = 160
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.cleanTitle.ifBlank { track.title },
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = MareaText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (playbackState.isPlaying) {
                        NowPlayingBars(height = 9.dp, barWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = if (playbackState.isAd) "Anuncio" else track.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (playbackState.isAd) MareaCyan else MareaTextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(42.dp)
                    .pressScale(0.88f)
                    .glow(MareaAccent, spread = 6.dp, alpha = 0.35f)
                    .clip(CircleShape)
                    .background(Glass.accent, CircleShape)
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center
            ) {
                if (playbackState.isBuffering) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = MareaOnAccent,
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playbackState.isPlaying) "Pausar" else "Reproducir",
                        tint = MareaOnAccent
                    )
                }
            }
        }

        // Progreso: línea luminosa en el borde inferior.
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .height(2.dp)
                .clip(RoundedCornerShape(1.dp))
                .background(Color.White.copy(alpha = 0.10f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth()
                    .graphicsLayer {
                        val p = if (durationMs > 0) (position.value.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                        scaleX = p
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .background(Glass.accentHorizontal)
            )
        }
    }
}
