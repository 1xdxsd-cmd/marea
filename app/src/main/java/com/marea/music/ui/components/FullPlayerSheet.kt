package com.marea.music.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marea.music.domain.model.LyricsResult
import com.marea.music.domain.model.TrackItem
import com.marea.music.player.AudioEffectsManager
import com.marea.music.player.VolumeBoostManager
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.TextButton
import com.marea.music.player.PlaybackUiState
import androidx.compose.runtime.derivedStateOf
import com.marea.music.player.RepeatMode
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaBg
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaOnAccent
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerSheet(
    playbackState: PlaybackUiState,
    syncedTrack: TrackItem?,
    lyrics: LyricsResult?,
    isLoadingLyrics: Boolean,
    onDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeatMode: () -> Unit,
    onDownloadClick: (TrackItem) -> Unit,
    onAddToPlaylist: (TrackItem) -> Unit,
    onArtistClick: (String) -> Unit,
    onOpenEqualizer: () -> Unit = {},
    onOpenSleepTimer: () -> Unit = {},
    onSwipeNext: () -> Boolean = { false },
    onSwipePrevious: () -> Boolean = { false },
    lyricsControls: LyricsControls = LyricsControls(),
    onOpenEffects: () -> Unit = {},
    isLiked: Boolean = false,
    onToggleLike: (TrackItem) -> Unit = {},
    onOpenQueue: () -> Unit = {}
) {
    val track = syncedTrack ?: playbackState.currentTrack ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coverTint = rememberCoverTint(if (playbackState.isAd) "" else track.bestCoverUrl)
    val (previousTrack, nextTrack) = playbackState.neighbors()
    var linesToShare by remember { mutableStateOf<List<String>?>(null) }
    var showVolumeBoost by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MareaBg,
        dragHandle = null,
        shape = RoundedCornerShape(0.dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            ArtworkBackdrop(url = track.bestCoverUrl, tint = coverTint)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
                    .navigationBarsPadding()
            ) {
                Spacer(Modifier.height(8.dp))
                PlayerTopBar(
                    label = when {
                        playbackState.isAd -> "Anuncio"
                        track.isPodcast -> "Podcast"
                        track.isDownloaded -> "Sin conexión"
                        else -> "En streaming"
                    },
                    playbackState = playbackState,
                    onDismiss = onDismiss,
                    onOpenEqualizer = onOpenEqualizer,
                    onOpenSleepTimer = onOpenSleepTimer
                )

                Spacer(Modifier.height(26.dp))

                // Portada flotante con halo: se encoge un poco en pausa.
                val coverScale by animateFloatAsState(
                    targetValue = if (playbackState.isPlaying || playbackState.isBuffering) 1f else 0.9f,
                    animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
                    label = "coverScale"
                )
                // Desliza la portada: izquierda = siguiente, derecha = anterior.
                SwipeableCover(
                    track = track,
                    previous = previousTrack,
                    next = nextTrack,
                    enabled = !playbackState.isAd,
                    onSwipeNext = onSwipeNext,
                    onSwipePrevious = onSwipePrevious
                ) { swipeModifier ->
                    Box(
                        modifier = swipeModifier
                            .fillMaxWidth(0.84f)
                            .aspectRatio(1f)
                            .graphicsLayer { scaleX = coverScale; scaleY = coverScale }
                            .coverAura(coverTint, playing = playbackState.isPlaying)
                    ) {
                        CoverArt(
                            url = track.bestCoverUrl,
                            modifier = Modifier
                                .fillMaxSize()
                                .border(1.dp, Glass.border, RoundedCornerShape(30.dp)),
                            shape = RoundedCornerShape(30.dp),
                            requestSize = 900
                        )
                        // Reflejo de cristal en la parte de arriba de la portada.
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(0.45f)
                                .clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                                .background(
                                    androidx.compose.ui.graphics.Brush.verticalGradient(
                                        listOf(Color.White.copy(alpha = 0.16f), Color.Transparent)
                                    )
                                )
                        )
                    }
                }

                Spacer(Modifier.height(30.dp))

                // Título, artista y acciones
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    AnimatedContent(
                        targetState = track,
                        contentKey = { it.id },
                        transitionSpec = {
                            (fadeIn(tween(320)) + slideInVertically(tween(320)) { it / 4 }) togetherWith
                                fadeOut(tween(180))
                        },
                        modifier = Modifier.weight(1f),
                        label = "trackTitle"
                    ) { shownTrack ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = shownTrack.cleanTitle.ifBlank { shownTrack.title },
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 24.sp
                            ),
                            color = MareaText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = shownTrack.artist,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MareaCyan,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = shownTrack.artist.isNotBlank() && !playbackState.isAd && !shownTrack.isPodcast) {
                                    onArtistClick(shownTrack.artist)
                                }
                                .padding(vertical = 2.dp)
                        )
                    }
                    }
                    if (!playbackState.isAd && !track.isPodcast) {
                        Spacer(Modifier.width(8.dp))
                        // Me gusta: el corazón late al marcarlo.
                        val heartScale by animateFloatAsState(
                            targetValue = if (isLiked) 1f else 0.92f,
                            animationSpec = spring(dampingRatio = 0.35f, stiffness = 500f),
                            label = "heart"
                        )
                        GlassIconButton(
                            icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = if (isLiked) "Quitar de Me gusta" else "Me gusta",
                            onClick = { onToggleLike(track) },
                            active = isLiked,
                            tint = if (isLiked) MareaCyan else MareaText,
                            modifier = Modifier.graphicsLayer { scaleX = heartScale; scaleY = heartScale }
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Glass.fill, CircleShape)
                                .border(1.dp, Glass.border, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            OneClickDownloadButton(
                                status = track.downloadStatus,
                                progress = track.downloadProgress,
                                onClick = { onDownloadClick(track) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(18.dp))

                PositionedSeekBar(
                    durationMs = playbackState.durationMs,
                    seed = track.id,
                    onSeek = onSeekTo,
                    enabled = !playbackState.isAd,
                    isPlaying = playbackState.isPlaying
                )

                Spacer(Modifier.height(14.dp))

                PlayerControls(
                    playbackState = playbackState,
                    onTogglePlayPause = onTogglePlayPause,
                    onNext = onNext,
                    onPrevious = onPrevious,
                    onToggleShuffle = onToggleShuffle,
                    onCycleRepeatMode = onCycleRepeatMode
                )

                if (!playbackState.isAd) {
                    Spacer(Modifier.height(20.dp))
                    val effects by AudioEffectsManager.state.collectAsState()
                    val upcoming = playbackState.queue.size -
                        (playbackState.queue.indexOfFirst { it.id == track.id } + 1).coerceAtLeast(0)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        PlayerPill(
                            icon = Icons.AutoMirrored.Rounded.QueueMusic,
                            label = if (upcoming > 0) "Cola · $upcoming" else "Cola",
                            onClick = onOpenQueue,
                            modifier = Modifier.weight(1f)
                        )
                        PlayerPill(
                            icon = Icons.Rounded.AutoAwesome,
                            label = "Efectos",
                            onClick = onOpenEffects,
                            active = effects.premium && effects.anyActive,
                            modifier = Modifier.weight(1f)
                        )
                        PlayerPill(
                            icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                            label = "Agregar",
                            onClick = { onAddToPlaylist(track) },
                            modifier = Modifier.weight(1f)
                        )
                        val boostDb by VolumeBoostManager.boostDb.collectAsState()
                        PlayerPill(
                            icon = Icons.AutoMirrored.Rounded.VolumeUp,
                            label = if (boostDb > 0) "+$boostDb dB" else "Volumen",
                            onClick = { showVolumeBoost = true },
                            active = boostDb > 0,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (showVolumeBoost) {
                        val boostNow by VolumeBoostManager.boostDb.collectAsState()
                        VolumeBoostDialog(current = boostNow, onDismiss = { showVolumeBoost = false })
                    }
                }

                Spacer(Modifier.height(28.dp))

                if (track.isPodcast) {
                    // Los episodios no tienen letra.
                } else if (!playbackState.isAd) {
                    LyricsPanel(
                        lyrics = lyrics,
                        isLoading = isLoadingLyrics,
                        isPlaying = playbackState.isPlaying,
                        controls = lyricsControls.copy(onShareLines = { linesToShare = it }),
                        onSeekTo = onSeekTo
                    )
                } else {
                    GlassCard {
                        Text(
                            "Escuchas un anuncio porque estás en el plan gratis.",
                            color = MareaText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Con Premium no hay anuncios, saltas sin límite, descargas y tienes ecualizador.",
                            color = MareaTextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    linesToShare?.let { lines ->
        ShareLyricsSheet(
            track = track,
            lines = lines,
            onDismiss = { linesToShare = null }
        )
    }
}

@Composable
private fun PlayerTopBar(
    label: String,
    playbackState: PlaybackUiState,
    onDismiss: () -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenSleepTimer: () -> Unit
) {
    val isPlaying = playbackState.isPlaying
    // Los dos lados miden lo mismo para que el título quede centrado.
    val sideWidth = 96.dp
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(modifier = Modifier.width(sideWidth)) {
            GlassIconButton(
                icon = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Cerrar",
                onClick = onDismiss,
                iconSize = 26.dp
            )
        }
        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                NowPlayingBars(animate = isPlaying, height = 10.dp, barWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "REPRODUCIENDO",
                    color = MareaTextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                label,
                color = MareaText,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            )
            SleepCountdownLabel(playbackState, modifier = Modifier.padding(top = 2.dp))
        }
        Row(
            modifier = Modifier.width(sideWidth),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SleepTimerButton(playbackState = playbackState, onClick = onOpenSleepTimer)
            GlassIconButton(
                icon = Icons.Rounded.GraphicEq,
                contentDescription = "Ecualizador",
                onClick = onOpenEqualizer,
                tint = MareaCyan
            )
        }
    }
}

@Composable
private fun PlayerControls(
    playbackState: PlaybackUiState,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeatMode: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ToggleControl(
            icon = Icons.Rounded.Shuffle,
            description = "Aleatorio",
            active = playbackState.shuffleEnabled,
            onClick = onToggleShuffle
        )
        GlassIconButton(
            icon = Icons.Rounded.SkipPrevious,
            contentDescription = "Anterior",
            onClick = onPrevious,
            size = 58.dp,
            iconSize = 32.dp
        )

        // Botón principal: degradado azul con halo que respira al sonar.
        val pulse by animateFloatAsState(
            targetValue = if (playbackState.isPlaying) 0.55f else 0.3f,
            label = "playGlow"
        )
        Box(
            modifier = Modifier
                .size(82.dp)
                .pressScale(0.9f)
                .glow(MareaAccent, spread = 22.dp, alpha = pulse)
                .clip(CircleShape)
                .background(Glass.accent, CircleShape)
                .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                .clickable(onClick = onTogglePlayPause),
            contentAlignment = Alignment.Center
        ) {
            if (playbackState.isBuffering) {
                CircularProgressIndicator(
                    modifier = Modifier.size(30.dp),
                    color = MareaOnAccent,
                    strokeWidth = 3.dp
                )
            } else {
                // Play ⇄ pausa con un giro y escala suaves.
                androidx.compose.animation.AnimatedContent(
                    targetState = playbackState.isPlaying,
                    transitionSpec = {
                        (androidx.compose.animation.scaleIn(spring(dampingRatio = 0.5f, stiffness = 500f), initialScale = 0.6f) +
                            androidx.compose.animation.fadeIn(tween(120))) togetherWith
                            (androidx.compose.animation.scaleOut(tween(120), targetScale = 0.6f) +
                                androidx.compose.animation.fadeOut(tween(100)))
                    },
                    label = "playIcon"
                ) { playing ->
                    Icon(
                        imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playing) "Pausar" else "Reproducir",
                        tint = MareaOnAccent,
                        modifier = Modifier.size(42.dp)
                    )
                }
            }
        }

        GlassIconButton(
            icon = Icons.Rounded.SkipNext,
            contentDescription = "Siguiente",
            onClick = onNext,
            size = 58.dp,
            iconSize = 32.dp
        )
        ToggleControl(
            icon = if (playbackState.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            description = "Repetir",
            active = playbackState.repeatMode != RepeatMode.OFF,
            onClick = onCycleRepeatMode
        )
    }
}

/** Aleatorio / repetir: ícono con un punto luminoso debajo cuando está activo. */
@Composable
private fun ToggleControl(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (active) MareaCyan else MareaTextSecondary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .size(4.dp)
                .then(if (active) Modifier.glow(MareaCyan, spread = 4.dp, alpha = 0.8f) else Modifier)
                .clip(CircleShape)
                .background(if (active) MareaCyan else Color.Transparent)
        )
    }
}

/** Botón de cristal con ícono y texto, en la fila bajo los controles (Cola, Efectos, Agregar). */
@Composable
private fun PlayerPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = modifier
            .pressScale(0.93f)
            .clip(shape)
            .background(if (active) Glass.selected else Glass.fill, shape)
            .border(1.dp, Glass.border, shape)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = null, tint = if (active) MareaCyan else MareaText, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            color = if (active) MareaCyan else MareaText,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1
        )
    }
}

/** Barra de progreso que lee la posición por su cuenta (no recompone todo el reproductor). */
@Composable
private fun PositionedSeekBar(
    durationMs: Long,
    seed: String,
    onSeek: (Long) -> Unit,
    enabled: Boolean,
    isPlaying: Boolean
) {
    val position by LocalPlaybackPosition.current.collectAsState()
    WaveSeekBar(
        positionMs = position,
        durationMs = durationMs,
        seed = seed,
        onSeek = onSeek,
        enabled = enabled,
        isPlaying = isPlaying
    )
}

/** Sube el volumen por encima del máximo del teléfono para canciones que suenan bajito. */
@Composable
private fun VolumeBoostDialog(current: Int, onDismiss: () -> Unit) {
    GlassDialog(onDismiss = onDismiss) {
        Text(
            "Subir volumen",
            color = MareaText,
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold)
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Para canciones que se escuchan muy bajito. Se aplica a todas las canciones hasta que lo regreses a Normal.",
            color = MareaTextSecondary,
            style = MaterialTheme.typography.bodySmall
        )
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VolumeBoostManager.LEVELS_DB.forEach { db ->
                GlassChip(
                    text = if (db == 0) "Normal" else "+$db dB",
                    selected = current == db,
                    onClick = { VolumeBoostManager.setBoost(db) }
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "En niveles altos algunas canciones pueden distorsionar.",
            color = MareaTextSecondary,
            style = MaterialTheme.typography.labelSmall
        )
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("Listo", color = MareaCyan, fontWeight = FontWeight.Bold) }
        }
    }
}
