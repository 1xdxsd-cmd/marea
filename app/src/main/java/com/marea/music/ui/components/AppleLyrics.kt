package com.marea.music.ui.components

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.marea.music.data.metadata.LrcParser
import com.marea.music.data.metadata.LyricLine
import com.marea.music.data.metadata.LyricWord
import com.marea.music.ui.theme.BricolageGrotesque
import com.marea.music.ui.theme.MareaCyan
import kotlin.math.abs

/**
 * Letra sincronizada al estilo Apple Music:
 * - la línea que suena queda al centro con un desplazamiento suave;
 * - con letras palabra por palabra, cada palabra se ilumina con un barrido y brilla mientras se
 *   canta; con letras por línea ("En vivo"), la línea entera se enciende;
 * - las líneas se acercan/alejan con resortes y las lejanas se desenfocan (Android 12+);
 * - los silencios largos muestran tres puntos que respiran.
 *
 * La posición se lee en la fase de dibujo, así el barrido corre a 60 fps sin recomponer la lista.
 * Técnica de animación inspirada en Square (https://github.com/Lelonio/Square), GPL-3.0.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppleLyricsList(
    lines: List<LyricLine>,
    lyricPosition: State<Long>,
    active: Int,
    modifier: Modifier = Modifier,
    translation: List<String>? = null,
    selected: List<Int> = emptyList(),
    big: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(vertical = 36.dp),
    onLineClick: (Int) -> Unit,
    onLineLongClick: (Int) -> Unit = {}
) {
    val listState = rememberLazyListState()
    val selecting = selected.isNotEmpty()

    // La línea que suena se lleva al centro (un poco arriba) con una curva suave.
    LaunchedEffect(active, selecting) {
        if (active < 0 || selecting) return@LaunchedEffect
        val info = listState.layoutInfo
        val viewport = info.viewportEndOffset - info.viewportStartOffset
        if (viewport <= 0) {
            listState.scrollToItem(active)
            return@LaunchedEffect
        }
        val target = (viewport * 0.38f).toInt()
        val visible = info.visibleItemsInfo.firstOrNull { it.index == active }
        if (visible == null) {
            listState.animateScrollToItem(active, -target)
        } else {
            val delta = visible.offset - target
            if (abs(delta) > 4) {
                listState.animateScrollBy(delta.toFloat(), tween(durationMillis = 520, easing = FastOutSlowInEasing))
            }
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(if (big) 6.dp else 2.dp),
        modifier = modifier
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                // Bordes que se desvanecen arriba y abajo.
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.12f to Color.Black,
                        0.80f to Color.Black,
                        1f to Color.Transparent
                    ),
                    blendMode = BlendMode.DstIn
                )
            }
    ) {
        itemsIndexed(lines, key = { index, _ -> index }) { index, line ->
            val distance = if (active < 0) 0 else abs(index - active)
            val clickModifier = Modifier.combinedClickable(
                onClick = { onLineClick(index) },
                onLongClick = { onLineLongClick(index) }
            )
            if (line.text.isBlank()) {
                InterludeDots(active = index == active, big = big, modifier = clickModifier)
            } else {
                AppleLyricLine(
                    lines = lines,
                    index = index,
                    isActive = index == active,
                    isPast = active >= 0 && index < active,
                    distance = distance,
                    lyricPosition = lyricPosition,
                    translation = translation?.getOrNull(index),
                    isSelected = index in selected,
                    selecting = selecting,
                    big = big,
                    modifier = clickModifier
                )
            }
        }
    }
}

@Composable
private fun AppleLyricLine(
    lines: List<LyricLine>,
    index: Int,
    isActive: Boolean,
    isPast: Boolean,
    distance: Int,
    lyricPosition: State<Long>,
    translation: String?,
    isSelected: Boolean,
    selecting: Boolean,
    big: Boolean,
    modifier: Modifier
) {
    val line = lines[index]
    val springSpec = spring<Float>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)
    val targetAlpha = when {
        selecting -> 1f
        isActive -> 1f
        else -> (0.55f - distance * 0.10f).coerceAtLeast(0.22f)
    }
    val alpha by animateFloatAsState(targetAlpha, springSpec, label = "lyricAlpha")
    val scale by animateFloatAsState(if (isActive) 1f else 0.93f, springSpec, label = "lyricScale")
    val blurTarget = if (isActive || selecting || Build.VERSION.SDK_INT < 31) 0f else (distance.coerceAtMost(4) * 2.2f)
    val blur by animateFloatAsState(blurTarget, springSpec, label = "lyricBlur")

    val fontSize: TextUnit = if (big) 30.sp else 24.sp
    val style = MaterialTheme.typography.headlineSmall.copy(
        fontFamily = BricolageGrotesque,
        fontWeight = FontWeight.ExtraBold,
        fontSize = fontSize,
        lineHeight = if (big) 38.sp else 31.sp
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isSelected) MareaCyan.copy(alpha = 0.16f) else Color.Transparent)
            .then(modifier)
            .padding(horizontal = if (big) 24.dp else 6.dp, vertical = if (big) 12.dp else 8.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                this.alpha = alpha
                transformOrigin = TransformOrigin(0f, 0.5f)
                if (Build.VERSION.SDK_INT >= 31 && blur > 0.4f) {
                    renderEffect = RenderEffect
                        .createBlurEffect(blur, blur, Shader.TileMode.DECAL)
                        .asComposeRenderEffect()
                }
            }
            .zIndex(if (isActive) 10f else 1f)
    ) {
        if (isActive && line.words.isNotEmpty()) {
            // Solo las fuentes con tiempo por palabra se iluminan palabra por palabra.
            SungWords(words = line.words, style = style, lyricPosition = lyricPosition)
        } else if (isActive) {
            // Letra "En vivo" (por línea): la línea entera se enciende con brillo.
            Text(
                text = line.text,
                color = Color.White,
                style = style.copy(
                    shadow = Shadow(color = Color.White.copy(alpha = 0.45f), offset = Offset.Zero, blurRadius = 22f)
                )
            )
        } else {
            Text(
                text = line.text,
                style = style,
                color = Color.White.copy(alpha = if (isPast) 0.75f else 0.9f)
            )
        }
        if (!translation.isNullOrBlank()) {
            Text(
                translation,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White.copy(alpha = if (isActive) 0.78f else 0.5f),
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

/**
 * Las palabras de la línea que suena. Cada una tiene un barrido de luz de izquierda a derecha,
 * sube un poquito y brilla mientras se canta. Todo se calcula al dibujar (sin recomponer).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SungWords(words: List<LyricWord>, style: TextStyle, lyricPosition: State<Long>) {
    FlowRow(horizontalArrangement = Arrangement.Start) {
        words.forEachIndexed { i, word ->
            val text = if (i < words.lastIndex) word.text + " " else word.text
            Box {
                // Brillo detrás de la palabra mientras se canta.
                Text(
                    text = text,
                    color = Color.Transparent,
                    style = style.copy(
                        shadow = Shadow(color = Color.White.copy(alpha = 0.55f), offset = Offset.Zero, blurRadius = 18f)
                    ),
                    modifier = Modifier.graphicsLayer {
                        val p = wordProgress(word, lyricPosition.value)
                        // Brilla al cantarse y se apaga suave después.
                        alpha = when {
                            p <= 0f -> 0f
                            p < 1f -> 0.6f + 0.4f * p
                            else -> (1f - ((lyricPosition.value - word.endMs) / 600f)).coerceIn(0f, 1f)
                        }
                        translationY = -liftPx(p, density)
                    }
                )
                Text(
                    text = text,
                    color = Color.White,
                    style = style,
                    modifier = Modifier
                        .graphicsLayer {
                            translationY = -liftPx(wordProgress(word, lyricPosition.value), density)
                            compositingStrategy = CompositingStrategy.Offscreen
                        }
                        .drawWithContent {
                            drawContent()
                            val p = wordProgress(word, lyricPosition.value)
                            val w = size.width
                            // Lo cantado en blanco pleno, lo que falta tenue, con borde suave.
                            val edge = w * 0.25f
                            val x = -edge + (w + edge * 2) * p
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Black,
                                    1f to Color.Black.copy(alpha = 0.38f),
                                    startX = x - edge,
                                    endX = x + edge
                                ),
                                blendMode = BlendMode.DstIn
                            )
                        }
                )
            }
        }
    }
}

private fun wordProgress(word: LyricWord, pos: Long): Float = when {
    pos <= word.startMs -> 0f
    pos >= word.endMs -> 1f
    else -> (pos - word.startMs).toFloat() / (word.endMs - word.startMs).coerceAtLeast(1L)
}

/** Cuánto sube la palabra: un salto corto mientras se canta que se asienta al terminar. */
private fun liftPx(progress: Float, density: Float): Float {
    val lift = when {
        progress <= 0f -> 0f
        progress < 1f -> kotlin.math.sin(progress * Math.PI.toFloat() * 0.5f)
        else -> 1f
    }
    return lift * 2.5f * density
}

/** Pausa instrumental: tres puntos que se encienden por turnos y respiran. */
@Composable
private fun InterludeDots(active: Boolean, big: Boolean, modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "interlude")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_500), RepeatMode.Restart),
        label = "interludePhase"
    )
    val breathe by animateFloatAsState(
        if (active) 1f else 0.7f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "interludeScale"
    )
    val dot: Dp = if (big) 12.dp else 10.dp
    Row(
        modifier = Modifier
            .then(modifier)
            .padding(horizontal = if (big) 24.dp else 6.dp)
            .height(if (big) 48.dp else 40.dp)
            .graphicsLayer {
                scaleX = breathe
                scaleY = breathe
                transformOrigin = TransformOrigin(0f, 0.5f)
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(3) { i ->
            val local = ((phase * 3f) - i).let { if (it < 0f) it + 3f else it }
            val lit = active && local in 0f..1f
            Box(
                modifier = Modifier
                    .size(dot)
                    .graphicsLayer {
                        val s = if (lit) 1.25f else 1f
                        scaleX = s
                        scaleY = s
                    }
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (!active) 0.3f else if (lit) 1f else 0.5f))
            )
        }
    }
}
