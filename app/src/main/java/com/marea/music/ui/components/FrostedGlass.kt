package com.marea.music.ui.components

import android.os.Build
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Vidrio esmerilado de verdad (como iOS): el contenido que pasa por detrás de la barra y del mini
 * reproductor se ve difuminado. El contenido se graba en una capa ([frostSource]) y las piezas de
 * cristal la dibujan desplazada y desenfocada debajo de su tinte ([frosted]).
 *
 * En Android 12+ el desenfoque es real; en versiones anteriores queda solo el tinte de cristal.
 * Misma técnica que la librería Haze de Chris Banes (Apache-2.0).
 */
class FrostSource {
    internal var layer: GraphicsLayer? = null
    internal var origin by mutableStateOf(Offset.Zero)
}

/** Espacio libre al final de las listas para que lo último no quede debajo de la barra flotante. */
val LocalBottomInset = compositionLocalOf { 120.dp }

/** La fuente de vidrio de la pantalla (la pone MainActivity alrededor del contenido). */
val LocalFrostSource = compositionLocalOf<FrostSource?> { null }

/** Graba lo que dibuja este elemento para que el cristal lo pueda mostrar difuminado. */
fun Modifier.frostSource(source: FrostSource): Modifier = composed {
    val layer = rememberGraphicsLayer()
    source.layer = layer
    this
        .onGloballyPositioned { source.origin = it.positionInRoot() }
        .drawWithContent {
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }
}

/**
 * Fondo de cristal esmerilado con [shape]: contenido de atrás desenfocado + [tint] encima.
 * Sin fuente (o en Android < 12) dibuja [fallback], un cristal más opaco.
 */
fun Modifier.frosted(
    shape: Shape,
    tint: Brush,
    fallback: Brush,
    blur: Dp = 26.dp
): Modifier = composed {
    val source = LocalFrostSource.current
    val blurLayer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    this
        .onGloballyPositioned { origin = it.positionInRoot() }
        .clip(shape)
        .drawBehind {
            val src = source
            val content = src?.layer
            // Sin vidrio líquido: cristal opaco barato (desenfocar la pantalla entera en cada
            // cuadro hacía que la app fuera a 40 ms por cuadro en teléfonos de gama media).
            if (com.marea.music.ui.glass.morph.LiquidGlassRenderer.userEnabled &&
                src != null && content != null && Build.VERSION.SDK_INT >= 31
            ) {
                val radius = blur.toPx()
                blurLayer.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                val dx = src.origin.x - origin.x
                val dy = src.origin.y - origin.y
                blurLayer.record {
                    translate(dx, dy) { drawLayer(content) }
                }
                drawLayer(blurLayer)
                drawRect(tint)
            } else {
                drawRect(fallback)
            }
        }
}
