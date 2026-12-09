package com.marea.music.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaAccentDeep
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaViolet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// =============================================================================================
// Gradient Mesh: varios focos de color que se mueven despacio y se mezclan como una malla.
// =============================================================================================

/**
 * Fondo de malla de degradado animada. [accent] (el color de lo que suena) se mezcla con el azul,
 * cian y violeta de Marea. Cada foco sigue su propia órbita lenta.
 */
@Composable
fun MeshGradientBackground(accent: Color, modifier: Modifier = Modifier, intensity: Float = 1f) {
    val colors = listOf(
        accent,
        MareaAccent,
        lerp(accent, MareaViolet, 0.5f),
        MareaCyan,
        MareaAccentDeep
    )
    Box(
        modifier = modifier.drawBehind {
            if (size.minDimension <= 1f) return@drawBehind
            // Fija: animarla obligaba a redibujar el vidrio de la barra en cada cuadro.
            val phase = 0.6f
            colors.forEachIndexed { i, color ->
                val speed = 1f + i * 0.37f
                val cx = size.width * (0.5f + 0.38f * cos(phase * speed + i * 1.7f))
                val cy = size.height * (0.45f + 0.36f * sin(phase * (speed * 0.8f) + i * 2.3f))
                val radius = (size.maxDimension * (0.55f + 0.1f * sin(phase + i))).coerceAtLeast(1f)
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(color.copy(alpha = 0.38f * intensity), color.copy(alpha = 0.12f * intensity), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = radius
                    ),
                    radius = radius,
                    center = Offset(cx, cy)
                )
            }
        }
    )
}

// =============================================================================================
// Partículas: polvo de luz que sube despacio; más rápido mientras suena la música.
// =============================================================================================

private class Particle(var x: Float, var y: Float, val r: Float, val speed: Float, val drift: Float, val alpha: Float)

@Composable
fun ParticleField(playing: Boolean, tint: Color, modifier: Modifier = Modifier, count: Int = 26) {
    val still = rememberReducedMotion()
    val particles = remember {
        val random = java.util.Random(7)
        List(count) {
            Particle(
                x = random.nextFloat(),
                y = random.nextFloat(),
                r = 0.6f + random.nextFloat() * 2.2f,
                // Fracción de la pantalla por segundo: cruzan de abajo arriba en 6–14 s.
                speed = 0.07f + random.nextFloat() * 0.09f,
                drift = (random.nextFloat() - 0.5f) * 0.05f,
                alpha = 0.15f + random.nextFloat() * 0.45f
            )
        }
    }
    val energy by animateFloatAsState(if (playing) 1f else 0.25f, tween(900), label = "particleEnergy")
    var frame by remember { mutableStateOf(0L) }
    LaunchedEffect(still) {
        if (still) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                val dt = ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = now
                particles.forEach { p ->
                    p.y -= p.speed * dt * (0.35f + energy * 0.65f)
                    // Vaivén lateral suave mientras suben.
                    p.x += (p.drift + kotlin.math.sin((now / 1_000_000_000.0 + p.r * 3.0)).toFloat() * 0.012f) * dt
                    if (p.y < -0.02f) { p.y = 1.02f; p.x = (p.x + 0.37f) % 1f }
                    if (p.x < 0f) p.x += 1f
                    if (p.x > 1f) p.x -= 1f
                }
                frame = now
            }
        }
    }
    Canvas(modifier = modifier) {
        frame // se vuelve a dibujar en cada cuadro
        particles.forEach { p ->
            val c = Offset(p.x * size.width, p.y * size.height)
            val r = p.r.dp.toPx()
            drawCircle(
                brush = Brush.radialGradient(listOf(tint.copy(alpha = p.alpha * (0.5f + energy * 0.5f)), Color.Transparent), c, r * 3f),
                radius = r * 3f,
                center = c
            )
            drawCircle(color = Color.White.copy(alpha = p.alpha * 0.7f), radius = r * 0.6f, center = c)
        }
    }
}

// =============================================================================================
// Kinetic Type: el texto aparece letra por letra, subiendo con un resorte.
// =============================================================================================

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun KineticText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    stepMs: Long = 28L
) {
    val still = rememberReducedMotion()
    val letters = remember(text) { text.map { Animatable(if (still) 1f else 0f) } }
    LaunchedEffect(text) {
        if (still) return@LaunchedEffect
        letters.forEachIndexed { i, anim ->
            launch {
                delay(i * stepMs)
                anim.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 380f))
            }
        }
    }
    // FlowRow mantiene los saltos de línea naturales por palabra.
    androidx.compose.foundation.layout.FlowRow(modifier = modifier) {
        val words = text.split(' ')
        var index = 0
        words.forEachIndexed { w, word ->
            Row {
                (word + if (w < words.lastIndex) " " else "").forEach { ch ->
                    val anim = letters.getOrNull(index)
                    index++
                    Text(
                        text = ch.toString(),
                        style = style,
                        color = color,
                        modifier = Modifier.graphicsLayer {
                            val p = anim?.value ?: 1f
                            alpha = p.coerceIn(0f, 1f)
                            translationY = (1f - p) * 18.dp.toPx()
                            rotationX = (1f - p) * 50f
                        }
                    )
                }
            }
        }
    }
}

// =============================================================================================
// Isometric: portadas apiladas en perspectiva isométrica (como cajas sobre una mesa).
// =============================================================================================

@Composable
fun IsometricStack(covers: List<String>, modifier: Modifier = Modifier) {
    val float by rememberInfiniteTransition(label = "iso").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3_600), RepeatMode.Reverse),
        label = "isoFloat"
    )
    val still = rememberReducedMotion()
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        covers.take(4).forEachIndexed { i, url ->
            val lift = (if (still) 0.5f else float) * (i + 1) * 3f
            CoverArt(
                url = url,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                requestSize = 300,
                modifier = Modifier
                    .size(96.dp)
                    .graphicsLayer {
                        // Rotación isométrica: 60° sobre X y 45° sobre Z, apiladas en altura.
                        rotationX = 58f
                        rotationZ = -45f
                        cameraDistance = 30f * density
                        translationY = -(i * 22f + lift).dp.toPx()
                        translationX = (i * 6f).dp.toPx()
                        shadowElevation = 18.dp.toPx()
                        alpha = 1f - i * 0.08f
                    }
            )
        }
    }
}

// =============================================================================================
// Blueprint: cuadrícula de plano técnico (líneas finas cian y marcas de medida).
// =============================================================================================

fun Modifier.blueprintGrid(color: Color = MareaCyan): Modifier = this.drawBehind {
    val minor = 12.dp.toPx()
    val major = minor * 5
    var x = 0f
    while (x <= size.width) {
        val isMajor = (x / minor).toInt() % 5 == 0
        drawLine(color.copy(alpha = if (isMajor) 0.16f else 0.06f), Offset(x, 0f), Offset(x, size.height), strokeWidth = if (isMajor) 1.2f else 0.7f)
        x += minor
    }
    var y = 0f
    while (y <= size.height) {
        val isMajor = (y / minor).toInt() % 5 == 0
        drawLine(color.copy(alpha = if (isMajor) 0.16f else 0.06f), Offset(0f, y), Offset(size.width, y), strokeWidth = if (isMajor) 1.2f else 0.7f)
        y += minor
    }
    // Marcas de esquina como en un plano.
    val m = major * 0.5f
    val stroke = Stroke(width = 1.5f)
    listOf(Offset(0f, 0f), Offset(size.width, 0f), Offset(0f, size.height), Offset(size.width, size.height)).forEach { corner ->
        val path = Path().apply {
            val sx = if (corner.x == 0f) 1f else -1f
            val sy = if (corner.y == 0f) 1f else -1f
            moveTo(corner.x + sx * 8f, corner.y + sy * (8f + m))
            lineTo(corner.x + sx * 8f, corner.y + sy * 8f)
            lineTo(corner.x + sx * (8f + m), corner.y + sy * 8f)
        }
        drawPath(path, color.copy(alpha = 0.45f), style = stroke)
    }
}

// =============================================================================================
// ASCII Art: la portada dibujada con caracteres según el brillo de cada zona.
// =============================================================================================

private const val ASCII_RAMP = " .:-=+*#%@"

@Composable
fun AsciiCover(url: String, modifier: Modifier = Modifier, columns: Int = 56, tint: Color = MareaCyan) {
    val context = LocalContext.current
    var rows by remember(url) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(url) {
        rows = withContext(Dispatchers.Default) {
            runCatching {
                val request = ImageRequest.Builder(context).data(url).size(columns * 2).allowHardware(false).build()
                val drawable = (context.imageLoader.execute(request) as? SuccessResult)?.drawable ?: return@runCatching emptyList()
                val bmp: Bitmap = (drawable as? BitmapDrawable)?.bitmap ?: drawable.toBitmap()
                // Los caracteres son más altos que anchos: menos filas que columnas.
                val rowsCount = (columns * bmp.height / bmp.width.toFloat() * 0.5f).toInt().coerceAtLeast(8)
                val scaled = Bitmap.createScaledBitmap(bmp, columns, rowsCount, true)
                List(rowsCount) { y ->
                    buildString {
                        for (x in 0 until columns) {
                            val p = scaled.getPixel(x, y)
                            val lum = (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)) / 255f
                            append(ASCII_RAMP[(lum * (ASCII_RAMP.length - 1)).toInt().coerceIn(0, ASCII_RAMP.lastIndex)])
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
    // Barrido de luz que recorre las filas, como un monitor antiguo.
    val scan by rememberInfiniteTransition(label = "asciiScan").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2_400, easing = LinearEasing)), label = "scan"
    )
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        if (rows.isNotEmpty()) {
            val charWidth = maxWidth / (columns * 0.62f)
            val fontSize = with(androidx.compose.ui.platform.LocalDensity.current) { charWidth.toSp() }
            androidx.compose.foundation.layout.Column {
                rows.forEachIndexed { i, row ->
                    val glow = 1f - kotlin.math.abs(i / rows.size.toFloat() - scan) * 4f
                    Text(
                        row,
                        style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = fontSize, lineHeight = fontSize * 1.05f),
                        color = lerp(tint.copy(alpha = 0.75f), Color.White, glow.coerceIn(0f, 1f)),
                        softWrap = false,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

// =============================================================================================
// Liquid Morph: forma que pasa de círculo (pausa) a "squircle" (sonando) como líquido.
// =============================================================================================

/** Esquinas que fluyen entre círculo y cuadrado redondeado con un resorte suave. */
@Composable
fun rememberMorphShape(playing: Boolean): androidx.compose.ui.graphics.Shape {
    val corner by animateFloatAsState(
        targetValue = if (playing) 34f else 50f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 260f),
        label = "morph"
    )
    return androidx.compose.foundation.shape.RoundedCornerShape(percent = corner.toInt().coerceIn(20, 50))
}
