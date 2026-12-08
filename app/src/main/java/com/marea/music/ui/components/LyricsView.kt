package com.marea.music.ui.components

import android.os.Build
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marea.music.data.metadata.LrcParser
import com.marea.music.data.metadata.LyricLine
import com.marea.music.domain.model.LyricsResult
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary
import kotlin.math.abs

/** Lo que necesita el panel de letra además de la letra misma. */
data class LyricsControls(
    val offsetMs: Long = 0L,
    val translation: List<String>? = null,
    val showTranslation: Boolean = false,
    val isTranslating: Boolean = false,
    val onAdjustOffset: (Long) -> Unit = {},
    val onResetOffset: () -> Unit = {},
    val onToggleTranslation: () -> Unit = {},
    val onShareLines: (List<String>) -> Unit = {},
    val title: String = "",
    val artist: String = "",
    val coverUrl: String = "",
    val onTogglePlayPause: () -> Unit = {}
)

/**
 * Posición de la canción a 60 fps: el reproductor avisa cada 250 ms y entre avisos se avanza con
 * el reloj, así el barrido de la letra no va a saltos. Pequeños atrasos del aviso no hacen
 * retroceder la letra.
 */
@Composable
fun rememberSmoothPosition(positionMs: Long, isPlaying: Boolean, speed: Float = 1f): State<Long> {
    val state = remember { mutableLongStateOf(positionMs) }
    LaunchedEffect(positionMs, isPlaying, speed) {
        val current = state.longValue
        val base = if (isPlaying && abs(positionMs - current) < 400L && current > positionMs) current else positionMs
        state.longValue = base
        if (!isPlaying) return@LaunchedEffect
        val startNanos = withFrameNanos { it }
        var elapsed = 0L
        while (elapsed < 400L) {
            withFrameNanos { now ->
                elapsed = ((now - startNanos) / 1_000_000L).coerceAtMost(400L)
                state.longValue = base + (elapsed * speed).toLong()
            }
        }
    }
    return state
}

/**
 * Letra debajo del reproductor:
 * - la línea que suena se ilumina palabra por palabra (exacto si la fuente marca palabras);
 * - las demás se desenfocan según qué tan lejos están (Android 12+);
 * - ajuste de sincronía ±0.1 s, traducción bajo cada línea y pausa instrumental animada;
 * - mantener presionada una línea para elegir hasta 5 y compartirlas como imagen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LyricsPanel(
    lyrics: LyricsResult?,
    isLoading: Boolean,
    isPlaying: Boolean,
    controls: LyricsControls,
    onSeekTo: (Long) -> Unit,
    /** Ocupa todo el espacio (modo Letra del reproductor) en vez de una tarjeta de 360 dp. */
    fill: Boolean = false
) {
    val synced = remember(lyrics) { lyrics?.lines.orEmpty() }
    val plainLines = remember(lyrics) {
        lyrics?.plainLyrics.orEmpty().lines().map { it.trim() }
    }
    val effects by com.marea.music.player.AudioEffectsManager.state.collectAsState()
    // La posición se lee aquí (no en todo el reproductor) para no recomponer la pantalla entera.
    val positionMs by LocalPlaybackPosition.current.collectAsState()
    val smooth = rememberSmoothPosition(positionMs, isPlaying, if (effects.premium) effects.speed else 1f)
    val lyricPosition = remember(controls.offsetMs) {
        derivedStateOf { smooth.value + controls.offsetMs + 150L }
    }
    val active by remember(synced, lyricPosition) {
        derivedStateOf { LrcParser.activeIndex(synced, lyricPosition.value) }
    }
    var selected by remember(lyrics) { mutableStateOf<List<Int>>(emptyList()) }
    val selecting = selected.isNotEmpty()
    var fullScreen by remember { mutableStateOf(false) }

    val translation = controls.translation.takeIf { controls.showTranslation }

    GlassCard(
        shape = RoundedCornerShape(28.dp),
        contentPadding = 20.dp,
        modifier = if (fill) Modifier.fillMaxSize() else Modifier
    ) {
        if (selecting) {
            SelectionHeader(
                count = selected.size,
                onCancel = { selected = emptyList() },
                onShare = {
                    val texts = selected.sorted().mapNotNull { i ->
                        (if (synced.isNotEmpty()) synced.getOrNull(i)?.text else plainLines.getOrNull(i))
                            ?.takeIf { it.isNotBlank() }
                    }
                    if (texts.isNotEmpty()) controls.onShareLines(texts)
                    selected = emptyList()
                }
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = MareaCyan, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Letra",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                    color = MareaText,
                    modifier = Modifier.weight(1f)
                )
                if (synced.isNotEmpty()) {
                    NeonTag(if (synced.any { it.words.isNotEmpty() }) "Palabra a palabra" else "En vivo")
                    Spacer(Modifier.width(8.dp))
                    GlassIconButton(
                        icon = Icons.Rounded.OpenInFull,
                        contentDescription = "Letra en pantalla completa",
                        onClick = { fullScreen = true },
                        size = 34.dp,
                        iconSize = 16.dp
                    )
                }
            }
            val hasText = synced.isNotEmpty() || plainLines.any { it.isNotBlank() }
            if (hasText && !isLoading) {
                Spacer(Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GlassChip(
                        text = if (controls.isTranslating) "Traduciendo…" else "Traducir",
                        selected = controls.showTranslation,
                        onClick = controls.onToggleTranslation,
                        icon = Icons.Rounded.Translate
                    )
                    if (synced.isNotEmpty()) {
                        SyncAdjuster(
                            offsetMs = controls.offsetMs,
                            onAdjust = controls.onAdjustOffset,
                            onReset = controls.onResetOffset
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    GlassIconButton(
                        icon = Icons.Rounded.IosShare,
                        contentDescription = "Compartir letra",
                        onClick = {
                            val first = if (synced.isNotEmpty()) active.coerceAtLeast(0)
                            else plainLines.indexOfFirst { it.isNotBlank() }.coerceAtLeast(0)
                            selected = listOf(first)
                        },
                        size = 38.dp,
                        iconSize = 18.dp
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        val onLineLongPress: (Int) -> Unit = { index -> if (!selecting) selected = listOf(index) }
        val onLineSelectTap: (Int) -> Unit = { index ->
            selected = when {
                index in selected -> selected - index
                selected.size >= MAX_SHARE_LINES -> selected
                else -> selected + index
            }
        }

        when {
            isLoading -> Box(
                modifier = Modifier.fillMaxWidth().height(90.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = MareaCyan, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
            }

            synced.isNotEmpty() -> AppleLyricsList(
                lines = synced,
                lyricPosition = lyricPosition,
                active = active,
                translation = translation,
                selected = selected,
                modifier = if (fill) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().height(360.dp),
                onLineClick = { index ->
                    if (selecting) onLineSelectTap(index)
                    else onSeekTo((synced[index].timeMs - controls.offsetMs).coerceAtLeast(0L))
                },
                onLineLongClick = { index -> onLineLongPress(index) }
            )

            // Letra sin tiempos: se desliza con el dedo (ocupa el espacio libre o hasta 360 dp).
            plainLines.any { it.isNotBlank() } -> Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = (if (fill) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().heightIn(max = 360.dp))
                    .verticalScroll(rememberScrollState())
            ) {
                plainLines.forEachIndexed { index, text ->
                    if (text.isBlank()) {
                        Spacer(Modifier.height(10.dp))
                    } else {
                    val isSelected = index in selected
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) MareaCyan.copy(alpha = 0.14f) else Color.Transparent)
                            .combinedClickable(
                                onClick = { if (selecting) onLineSelectTap(index) },
                                onLongClick = { onLineLongPress(index) }
                            )
                            .padding(vertical = 2.dp, horizontal = 4.dp)
                    ) {
                        Text(text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp), color = MareaText)
                        translation?.getOrNull(index)?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MareaCyan.copy(alpha = 0.8f))
                        }
                    }
                    }
                }
            }

            else -> Text(
                text = "No encontramos la letra de esta canción",
                color = MareaTextSecondary,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        if (fullScreen && synced.isNotEmpty()) {
            LyricsFullScreen(
                lines = synced,
                lyricPosition = lyricPosition,
                active = active,
                translation = translation,
                controls = controls,
                isPlaying = isPlaying,
                onSeekTo = onSeekTo,
                onDismiss = { fullScreen = false }
            )
        }

    }
}

/** "− +0.3 s +": mueve la letra 0.1 s por toque; tocar el número la regresa a 0. */
@Composable
private fun SyncAdjuster(offsetMs: Long, onAdjust: (Long) -> Unit, onReset: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (offsetMs != 0L) Glass.selected else Glass.fill, shape)
            .border(1.dp, Glass.border, shape),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "−",
            color = MareaText,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clickable { onAdjust(-100L) }
                .padding(horizontal = 12.dp, vertical = 7.dp)
        )
        Text(
            text = if (offsetMs == 0L) "Sync" else "%+.1f s".format(offsetMs / 1000f),
            color = if (offsetMs == 0L) MareaTextSecondary else MareaCyan,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier
                .clickable(enabled = offsetMs != 0L, onClick = onReset)
                .padding(vertical = 7.dp)
        )
        Text(
            "+",
            color = MareaText,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clickable { onAdjust(100L) }
                .padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun SelectionHeader(count: Int, onCancel: () -> Unit, onShare: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(
            icon = Icons.Rounded.Close,
            contentDescription = "Cancelar",
            onClick = onCancel,
            size = 38.dp,
            iconSize = 18.dp
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "$count de $MAX_SHARE_LINES versos",
                color = MareaText,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            Text("Toca otros versos para agregarlos", color = MareaTextSecondary, style = MaterialTheme.typography.bodySmall)
        }
        GlowButton(text = "Compartir", onClick = onShare, icon = Icons.Rounded.IosShare)
    }
}

private const val MAX_SHARE_LINES = 5
