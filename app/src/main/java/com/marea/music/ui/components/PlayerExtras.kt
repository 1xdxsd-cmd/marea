package com.marea.music.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.marea.music.domain.model.TrackItem
import com.marea.music.player.PlaybackUiState
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

// ---------------------------------------------------------------------------------------------
// Color de la portada
// ---------------------------------------------------------------------------------------------

/**
 * Color principal de la portada, suavizado hacia el azul de Marea para que el reproductor siga
 * viéndose como Marea. Cambia poco a poco entre canciones.
 */
@Composable
fun rememberCoverTint(url: String): Color {
    val context = LocalContext.current
    var target by remember { mutableStateOf(MareaAccent) }
    LaunchedEffect(url) {
        if (url.isBlank()) {
            target = MareaAccent
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(url)
                    .size(48)
                    .allowHardware(false)
                    .build()
                val drawable = (context.imageLoader.execute(request) as? SuccessResult)?.drawable
                    ?: return@runCatching null
                val bitmap = (drawable as? BitmapDrawable)?.bitmap ?: drawable.toBitmap(48, 48)
                dominantColor(bitmap)
            }.getOrNull()
        }
        target = extracted?.let { lerp(it, MareaAccent, 0.25f) } ?: MareaAccent
    }
    val animated by animateColorAsState(target, animationSpec = tween(900), label = "coverTint")
    return animated
}

/** Busca el tono con más presencia (y color) en la imagen; las portadas grises caen en el azul. */
internal fun dominantColor(bitmap: Bitmap): Color? {
    val w = bitmap.width
    val h = bitmap.height
    if (w == 0 || h == 0) return null
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

    val buckets = 12
    val weight = FloatArray(buckets)
    val sumR = FloatArray(buckets)
    val sumG = FloatArray(buckets)
    val sumB = FloatArray(buckets)
    val hsv = FloatArray(3)
    for (p in pixels) {
        if ((p ushr 24) < 128) continue
        android.graphics.Color.colorToHSV(p, hsv)
        val s = hsv[1]
        val v = hsv[2]
        if (v < 0.12f || s < 0.18f) continue
        // Colores vivos y ni muy oscuros ni quemados pesan más.
        val wgt = s * (1f - abs(v - 0.65f))
        val b = ((hsv[0] / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
        weight[b] += wgt
        sumR[b] += ((p shr 16) and 0xFF) * wgt
        sumG[b] += ((p shr 8) and 0xFF) * wgt
        sumB[b] += (p and 0xFF) * wgt
    }
    val best = weight.indices.maxByOrNull { weight[it] } ?: return null
    if (weight[best] < pixels.size * 0.02f) return null
    val r = (sumR[best] / weight[best]).toInt()
    val g = (sumG[best] / weight[best]).toInt()
    val bl = (sumB[best] / weight[best]).toInt()

    // Brillo y saturación acotados para que el texto blanco siempre se lea.
    android.graphics.Color.RGBToHSV(r, g, bl, hsv)
    hsv[1] = hsv[1].coerceIn(0.35f, 0.80f)
    hsv[2] = hsv[2].coerceIn(0.55f, 0.85f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

// ---------------------------------------------------------------------------------------------
// Portada deslizable
// ---------------------------------------------------------------------------------------------

/**
 * Portada del reproductor que se desliza con el dedo: a la izquierda pasa a la siguiente canción y
 * a la derecha a la anterior. Mientras arrastras se asoma la portada que sigue; al soltar cambia
 * con un resorte y una vibración corta. Si no se puede cambiar (fin de la cola, anuncio o sin
 * saltos en el plan gratis) la portada regresa a su lugar.
 */
@Composable
fun SwipeableCover(
    track: TrackItem,
    previous: TrackItem?,
    next: TrackItem?,
    enabled: Boolean,
    onSwipeNext: () -> Boolean,
    onSwipePrevious: () -> Boolean,
    modifier: Modifier = Modifier,
    coverFraction: Float = 0.84f,
    cover: @Composable (Modifier) -> Unit
) {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentNext by rememberUpdatedState(next)
    val currentPrevious by rememberUpdatedState(previous)
    val swipeNext by rememberUpdatedState(onSwipeNext)
    val swipePrevious by rememberUpdatedState(onSwipePrevious)

    BoxWithConstraints(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val coverWidthPx = constraints.maxWidth * coverFraction
        val shift = coverWidthPx + with(density) { 28.dp.toPx() }

        val gesture = Modifier.pointerInput(enabled, shift) {
            if (!enabled) return@pointerInput
            // Con impulso: un movimiento rápido del dedo basta, aunque no se arrastre lejos.
            val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
            detectHorizontalDragGestures(
                onDragStart = { tracker.resetTracking() },
                onDragEnd = {
                    val velocity = tracker.calculateVelocity().x
                    scope.launch {
                        val value = offset.value
                        val threshold = coverWidthPx * 0.28f
                        val flick = 1_100f
                        val goNext = (value < -threshold || (velocity < -flick && value < 0)) && currentNext != null
                        val goPrevious = (value > threshold || (velocity > flick && value > 0)) && currentPrevious != null
                        if (goNext || goPrevious) {
                            val target = if (goNext) -shift else shift
                            offset.animateTo(target, tween(durationMillis = 200, easing = MareaEasing.Out))
                            val moved = if (goNext) swipeNext() else swipePrevious()
                            if (moved) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                offset.snapTo(0f)
                            } else {
                                offset.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 380f))
                            }
                        } else {
                            offset.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 380f))
                        }
                    }
                },
                onDragCancel = {
                    scope.launch { offset.animateTo(0f, spring(dampingRatio = 0.7f, stiffness = 380f)) }
                },
                onHorizontalDrag = { change, amount ->
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    scope.launch {
                        val raw = offset.value + amount
                        // Sin canción de ese lado se siente como una liga: cuesta arrastrar.
                        val blocked = (raw < 0 && currentNext == null) || (raw > 0 && currentPrevious == null)
                        offset.snapTo(if (blocked) offset.value + amount * 0.3f else raw)
                    }
                }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .then(gesture),
            contentAlignment = Alignment.Center
        ) {
            // Portadas vecinas: solo aparecen mientras arrastras.
            previous?.let { prev ->
                CoverArt(
                    url = prev.bestCoverUrl,
                    shape = RoundedCornerShape(30.dp),
                    requestSize = 600,
                    modifier = Modifier
                        .fillMaxWidth(coverFraction)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            translationX = offset.value - shift
                            alpha = (offset.value / shift).coerceIn(0f, 1f)
                        }
                )
            }
            next?.let { nxt ->
                CoverArt(
                    url = nxt.bestCoverUrl,
                    shape = RoundedCornerShape(30.dp),
                    requestSize = 600,
                    modifier = Modifier
                        .fillMaxWidth(coverFraction)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            translationX = offset.value + shift
                            alpha = (-offset.value / shift).coerceIn(0f, 1f)
                        }
                )
            }
            cover(
                Modifier.graphicsLayer {
                    translationX = offset.value
                    rotationZ = (offset.value / shift) * 4f
                }
            )
        }
    }
}

/** Canción anterior y siguiente de la cola, para asomarlas al deslizar. */
fun PlaybackUiState.neighbors(): Pair<TrackItem?, TrackItem?> {
    val current = currentTrack ?: return null to null
    val index = queue.indexOfFirst { it.id == current.id }
    if (index < 0) return null to null
    val wrap = repeatMode == com.marea.music.player.RepeatMode.ALL && queue.size > 1
    val prev = queue.getOrNull(index - 1) ?: if (wrap) queue.lastOrNull() else null
    val next = queue.getOrNull(index + 1) ?: if (wrap) queue.firstOrNull() else null
    return prev to next
}

// ---------------------------------------------------------------------------------------------
// Temporizador para dormir
// ---------------------------------------------------------------------------------------------

/** Tiempo que falta del temporizador en mm:ss (se actualiza cada segundo), o null si no hay. */
@Composable
fun rememberSleepCountdown(state: PlaybackUiState): String? {
    val endsAt = state.sleepEndsAtMs
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAt) {
        while (endsAt != null) {
            now = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    return when {
        endsAt != null -> {
            val totalSec = ((endsAt - now).coerceAtLeast(0L) + 999L) / 1_000L
            "%d:%02d".format(totalSec / 60, totalSec % 60)
        }
        state.sleepAtTrackEnd -> "Al final"
        else -> null
    }
}

private val SLEEP_OPTIONS = listOf(5, 15, 30, 45, 60, 90)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimerSheet(
    playbackState: PlaybackUiState,
    onSelectMinutes: (Int) -> Unit,
    onSelectTrackEnd: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val countdown = rememberSleepCountdown(playbackState)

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
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = MareaCyan, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Temporizador para dormir",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = MareaText
                    )
                    Text(
                        text = when {
                            playbackState.sleepEndsAtMs != null -> "La música se detiene en $countdown"
                            playbackState.sleepAtTrackEnd -> "La música se detiene al terminar esta canción"
                            else -> "El volumen baja poco a poco antes de detenerse"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MareaTextSecondary
                    )
                }
            }
            Spacer(Modifier.height(18.dp))

            val shape = RoundedCornerShape(18.dp)
            Column(modifier = Modifier.glass(shape)) {
                SLEEP_OPTIONS.forEach { minutes ->
                    SleepOptionRow(
                        label = if (minutes < 60) "$minutes minutos" else if (minutes == 60) "1 hora" else "1 h 30 min",
                        onClick = {
                            onSelectMinutes(minutes)
                            onDismiss()
                        }
                    )
                }
                SleepOptionRow(
                    label = "Al terminar la canción",
                    selected = playbackState.sleepAtTrackEnd,
                    onClick = {
                        onSelectTrackEnd()
                        onDismiss()
                    }
                )
            }

            if (playbackState.sleepTimerActive) {
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .glass(RoundedCornerShape(18.dp))
                        .clickable {
                            onCancel()
                            onDismiss()
                        }
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.TimerOff, contentDescription = null, tint = MareaTextSecondary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Apagar temporizador",
                        color = MareaText,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        }
    }
}

@Composable
private fun SleepOptionRow(label: String, onClick: () -> Unit, selected: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = MareaText,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(Icons.Rounded.Check, contentDescription = "Activo", tint = MareaCyan, modifier = Modifier.size(20.dp))
        }
    }
}

/** Botón de la luna en el reproductor; se ilumina mientras el temporizador está activo. */
@Composable
fun SleepTimerButton(playbackState: PlaybackUiState, onClick: () -> Unit) {
    GlassIconButton(
        icon = Icons.Rounded.Bedtime,
        contentDescription = "Temporizador para dormir",
        onClick = onClick,
        active = playbackState.sleepTimerActive,
        tint = if (playbackState.sleepTimerActive) MareaCyan else MareaText
    )
}

/** Cuenta regresiva pequeña con la luna, para mostrar debajo del título del reproductor. */
@Composable
fun SleepCountdownLabel(playbackState: PlaybackUiState, modifier: Modifier = Modifier) {
    val countdown = rememberSleepCountdown(playbackState) ?: return
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = MareaCyan, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            countdown,
            color = MareaCyan,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
        )
    }
}
