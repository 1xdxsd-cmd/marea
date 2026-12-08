package com.marea.music.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.marea.music.data.metadata.LyricLine
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaOnAccent
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Letra a pantalla completa, como en Apple Music: portada difuminada con el color de la canción
 * de fondo, letra grande palabra por palabra y controles mínimos. Entra subiendo con un resorte.
 */
@Composable
fun LyricsFullScreen(
    lines: List<LyricLine>,
    lyricPosition: State<Long>,
    active: Int,
    translation: List<String>?,
    controls: LyricsControls,
    isPlaying: Boolean,
    onSeekTo: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { visible = true }
    val close: () -> Unit = {
        visible = false
        scope.launch {
            delay(260L)
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)) { it / 3 } +
                fadeIn(tween(220)) +
                scaleIn(spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.94f),
            exit = slideOutVertically(tween(240)) { it / 4 } + fadeOut(tween(200))
        ) {
            val tint = rememberCoverTint(controls.coverUrl)
            Box(modifier = Modifier.fillMaxSize()) {
                ArtworkBackdrop(url = controls.coverUrl, tint = tint)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    // Encabezado: portada, canción y cerrar.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CoverArt(
                            url = controls.coverUrl,
                            modifier = Modifier.size(52.dp),
                            shape = RoundedCornerShape(12.dp),
                            requestSize = 200
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                controls.title,
                                color = MareaText,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                controls.artist,
                                color = MareaTextSecondary,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        GlassIconButton(
                            icon = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Cerrar letra",
                            onClick = close,
                            iconSize = 26.dp
                        )
                    }

                    AppleLyricsList(
                        lines = lines,
                        lyricPosition = lyricPosition,
                        active = active,
                        translation = translation,
                        big = true,
                        contentPadding = PaddingValues(top = 80.dp, bottom = 260.dp),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        onLineClick = { index ->
                            onSeekTo((lines[index].timeMs - controls.offsetMs).coerceAtLeast(0L))
                        }
                    )

                    // Controles mínimos abajo.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        GlassChip(
                            text = if (controls.isTranslating) "Traduciendo…" else "Traducir",
                            selected = controls.showTranslation,
                            onClick = controls.onToggleTranslation,
                            icon = Icons.Rounded.Translate
                        )
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .glow(MareaAccent, spread = 14.dp, alpha = if (isPlaying) 0.5f else 0.3f)
                                .pressScale()
                                .background(Glass.accent, CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.3f), CircleShape)
                                .clickable(onClick = controls.onTogglePlayPause),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pausar" else "Reproducir",
                                tint = MareaOnAccent,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(Modifier.width(100.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }
}
