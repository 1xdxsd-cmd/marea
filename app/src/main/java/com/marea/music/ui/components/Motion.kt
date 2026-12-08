package com.marea.music.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material.icons.rounded.Search
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary

/**
 * Se hunde un poco al tocar y regresa con un resorte, como los botones de iPhone. No quita el
 * toque a nadie: se puede poner antes de cualquier `clickable`.
 */
fun Modifier.pressScale(pressedScale: Float = 0.97f): Modifier = composed {
    var pressed by remember { mutableStateOf(false) }
    // Sutil (0.95–0.98): bajada rápida con curva fuerte de salida, regreso con resorte casi sin
    // rebote. Principios de diseño de Emil Kowalski.
    val target = pressedScale.coerceIn(0.95f, 0.98f)
    val scale by animateFloatAsState(
        targetValue = if (pressed) target else 1f,
        animationSpec = if (pressed) androidx.compose.animation.core.tween(120, easing = MareaEasing.Out)
        else spring(dampingRatio = 0.8f, stiffness = 600f),
        label = "pressScale"
    )
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                pressed = true
                waitForUpOrCancellation()
                pressed = false
            }
        }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
}

/** Curvas propias: las de serie se sienten flojas. */
object MareaEasing {
    /** Salida fuerte: arranca rápido, ideal para entradas y respuestas a un toque. */
    val Out = androidx.compose.animation.core.CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
    /** Para mover algo de un lugar a otro en pantalla. */
    val InOut = androidx.compose.animation.core.CubicBezierEasing(0.77f, 0f, 0.175f, 1f)
    /** Cajón tipo iOS. */
    val Drawer = androidx.compose.animation.core.CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
}

/** El teléfono tiene las animaciones apagadas (accesibilidad): nada de movimiento decorativo. */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }
}

/**
 * Entrada escalonada: aparece subiendo 8 dp con opacidad, [index] × 40 ms después de los
 * anteriores. Solo la primera vez (no se repite al volver a desplazar la lista).
 */
fun Modifier.enterOnce(index: Int): Modifier = composed {
    var shown by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val progress = remember { androidx.compose.animation.core.Animatable(if (shown) 1f else 0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (!shown) {
            kotlinx.coroutines.delay(index.coerceAtMost(8) * 40L)
            progress.animateTo(1f, androidx.compose.animation.core.tween(320, easing = MareaEasing.Out))
            shown = true
        }
    }
    this.graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * 8.dp.toPx()
    }
}

data class LiquidTab(val label: String, val icon: ImageVector)

/**
 * Barra de pestañas flotante de cristal: una píldora de luz se desliza con resorte a la pestaña
 * elegida y el ícono da un pequeño salto. Idea tomada de la barra líquida de Square
 * (https://github.com/Lelonio/Square), GPL-3.0.
 */
@Composable
fun LiquidTabBar(tabs: List<LiquidTab>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(30.dp)
    val haptic = LocalHapticFeedback.current
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .frosted(shape, tint = Glass.frostTint, fallback = Glass.fillStrong)
            .border(1.dp, Glass.border, shape)
            .padding(6.dp)
    ) {
        val itemWidth = maxWidth / tabs.size
        val indicatorX by animateDpAsState(
            targetValue = itemWidth * selected,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = 500f),
            label = "tabIndicator"
        )
        // La píldora que se desliza.
        Box(
            modifier = Modifier
                .offset(x = indicatorX)
                .width(itemWidth)
                .height(56.dp)
                .padding(horizontal = 2.dp)
                .glow(MareaAccent, spread = 4.dp, alpha = 0.18f)
                .clip(RoundedCornerShape(24.dp))
                .background(Glass.selected, RoundedCornerShape(24.dp))
                .border(1.dp, Glass.border, RoundedCornerShape(24.dp))
        )
        Row(modifier = Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { index, tab ->
                val isSelected = index == selected
                val iconScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.06f else 1f,
                    animationSpec = androidx.compose.animation.core.tween(180, easing = MareaEasing.Out),
                    label = "tabIcon"
                )
                Column(
                    modifier = Modifier
                        .width(itemWidth)
                        .height(56.dp)
                        .pressScale(0.9f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            if (!isSelected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(index)
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = if (isSelected) MareaCyan else MareaTextSecondary,
                        modifier = Modifier
                            .size(24.dp)
                            .graphicsLayer {
                                scaleX = iconScale
                                scaleY = iconScale
                            }
                            .then(if (isSelected) Modifier.glow(MareaAccent, spread = 8.dp, alpha = 0.45f) else Modifier)
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = tab.label,
                        color = if (isSelected) MareaText else MareaTextSecondary,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * Aura de luz detrás de la portada con los colores de la canción (mezclados con el azul de
 * Marea) que gira despacio mientras suena. Inspirada en el CoverAura de Square.
 */
fun Modifier.coverAura(tint: androidx.compose.ui.graphics.Color, playing: Boolean): Modifier = composed {
    val reduced = rememberReducedMotion()
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "aura")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(14_000, easing = androidx.compose.animation.core.LinearEasing)
        ),
        label = "auraAngle"
    )
    val strength by animateFloatAsState(if (playing) 0.55f else 0.28f, spring(stiffness = Spring.StiffnessVeryLow), label = "auraStrength")
    this.drawBehind {
        val radius = size.maxDimension * 0.62f + 40.dp.toPx()
        val r = size.minDimension * 0.18f
        val rad = Math.toRadians(if (reduced) 0.0 else angle.toDouble())
        fun blob(color: androidx.compose.ui.graphics.Color, phase: Double, alpha: Float) {
            val c = androidx.compose.ui.geometry.Offset(
                center.x + (kotlin.math.cos(rad + phase) * r).toFloat(),
                center.y + (kotlin.math.sin(rad + phase) * r).toFloat()
            )
            drawCircle(
                brush = androidx.compose.ui.graphics.Brush.radialGradient(
                    listOf(color.copy(alpha = alpha), color.copy(alpha = alpha * 0.3f), androidx.compose.ui.graphics.Color.Transparent),
                    center = c,
                    radius = radius
                ),
                radius = radius,
                center = c
            )
        }
        blob(tint, 0.0, strength)
        blob(MareaAccent, Math.PI * 2 / 3, strength * 0.8f)
        blob(MareaCyan, Math.PI * 4 / 3, strength * 0.55f)
    }
}

/**
 * Barra encogida (estilo Square): un círculo de cristal con la pestaña actual, el mini reproductor
 * al centro y un círculo para buscar. Tocar la pestaña vuelve a mostrar la barra completa.
 */
@Composable
fun CompactDock(
    tabIcon: ImageVector,
    tabLabel: String,
    onTab: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    player: @Composable () -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DockCircle(icon = tabIcon, label = tabLabel, onClick = onTab, selected = true)
        Box(modifier = Modifier.weight(1f)) { player() }
        DockCircle(icon = androidx.compose.material.icons.Icons.Rounded.Search, label = "Buscar", onClick = onSearch)
    }
}

@Composable
private fun DockCircle(icon: ImageVector, label: String, onClick: () -> Unit, selected: Boolean = false) {
    val shape = androidx.compose.foundation.shape.CircleShape
    Box(
        modifier = Modifier
            .size(58.dp)
            .pressScale()
            .frosted(shape, tint = Glass.frostTint, fallback = Glass.fillStrong)
            .border(1.dp, Glass.border, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (selected) MareaCyan else MareaText,
            modifier = Modifier.size(24.dp)
        )
    }
}
