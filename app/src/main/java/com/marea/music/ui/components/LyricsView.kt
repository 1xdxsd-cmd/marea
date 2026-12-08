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
    val onShareLines: (List<String>) -> Unit = {}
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
        while (true) {
            withFrameNanos { now -> state.longValue = base + ((now - startNanos) / 1_000_000L * speed).toLong() }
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
    onSeekTo: (Long) -> Unit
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
    val listState = rememberLazyListState()
    var selected by remember(lyrics) { mutableStateOf<List<Int>>(emptyList()) }
    val selecting = selected.isNotEmpty()

    LaunchedEffect(active, synced, selecting) {
        if (synced.isNotEmpty() && !selecting) listState.animateScrollToItem((active - 1).coerceAtLeast(0))
    }

    val translation = controls.translation.takeIf { controls.showTranslation }

    GlassCard(shape = RoundedCornerShape(28.dp), contentPadding = 20.dp) {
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
                if (synced.isNotEmpty()) NeonTag(if (synced.any { it.words.isNotEmpty() }) "Palabra a palabra" else "En vivo")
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

            synced.isNotEmpty() -> LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .fadingEdges(top = 0.08f, bottom = 0.22f),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(synced) { index, line ->
                    SyncedLine(
                        line = line,
                        index = index,
                        active = active,
                        lines = synced,
                        lyricPosition = lyricPosition,
                        translation = translation?.getOrNull(index),
                        isSelected = index in selected,
                        selecting = selecting,
                        modifier = Modifier.combinedClickable(
                            onClick = {
                                if (selecting) onLineSelectTap(index)
                                else onSeekTo((line.timeMs - controls.offsetMs).coerceAtLeast(0L))
                            },
                            onLongClick = { onLineLongPress(index) }
                        )
                    )
                }
                item { Spacer(Modifier.height(120.dp)) }
            }

            plainLines.any { it.isNotBlank() } -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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

        lyrics?.source?.let { source ->
            if (!isLoading) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Letra: $source",
                    color = MareaTextSecondary.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@Composable
private fun SyncedLine(
    line: LyricLine,
    index: Int,
    active: Int,
    lines: List<LyricLine>,
    lyricPosition: State<Long>,
    translation: String?,
    isSelected: Boolean,
    selecting: Boolean,
    modifier: Modifier
) {
    val isActive = index == active
    val distance = abs(index - active)
    val scale by animateFloatAsState(if (isActive) 1f else 0.94f, label = "lyricScale")
    val blurRadius = if (selecting || isActive || Build.VERSION.SDK_INT < 31) 0.dp else (distance.coerceAtMost(3) * 1.1f).dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) MareaCyan.copy(alpha = 0.14f) else Color.Transparent)
            .then(modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
            .then(if (blurRadius > 0.dp) Modifier.blur(blurRadius) else Modifier)
            .padding(vertical = 2.dp, horizontal = 4.dp)
    ) {
        if (line.text.isBlank()) {
            // Pausa instrumental: tres puntos que respiran mientras no hay voz.
            InstrumentalDots(active = isActive)
        } else if (isActive) {
            // Solo la línea activa lee la posición a 60 fps.
            val progress = LrcParser.lineProgress(lines, index, lyricPosition.value)
            KaraokeText(text = line.text, progress = progress)
        } else {
            Text(
                text = line.text,
                style = lyricStyle(bold = false),
                color = if (index < active) MareaTextSecondary.copy(alpha = 0.40f) else MareaTextSecondary.copy(alpha = 0.72f)
            )
        }
        if (!translation.isNullOrBlank() && line.text.isNotBlank()) {
            Text(
                translation,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MareaCyan.copy(alpha = if (isActive) 0.95f else 0.55f),
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

@Composable
private fun lyricStyle(bold: Boolean) = MaterialTheme.typography.titleLarge.copy(
    fontWeight = if (bold) FontWeight.ExtraBold else FontWeight.Bold,
    fontSize = 22.sp,
    lineHeight = 28.sp
)

/** La línea que suena: lo ya cantado en blanco brillante y lo que falta más tenue. */
@Composable
private fun KaraokeText(text: String, progress: Float) {
    val sungChars = (text.length * progress).toInt().coerceIn(0, text.length)
    val annotated = buildAnnotatedString {
        withStyle(SpanStyle(color = MareaText)) { append(text.substring(0, sungChars)) }
        withStyle(SpanStyle(color = MareaText.copy(alpha = 0.45f))) { append(text.substring(sungChars)) }
    }
    Text(text = annotated, style = lyricStyle(bold = true))
}

@Composable
private fun InstrumentalDots(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "instrumental")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_200), RepeatMode.Restart),
        label = "dotsPhase"
    )
    Row(
        modifier = Modifier.height(28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        repeat(3) { i ->
            val local = ((phase * 3f) - i).let { if (it < 0f) it + 3f else it }
            val lit = active && local in 0f..1f
            Box(
                modifier = Modifier
                    .size(if (lit) 10.dp else 8.dp)
                    .clip(CircleShape)
                    .background(if (active) MareaText.copy(alpha = if (lit) 1f else 0.45f) else MareaTextSecondary.copy(alpha = 0.4f))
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
