package dev.lelonio.square.marea

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import dev.lelonio.square.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/*
 * Compartir versos como imagen (traído de la Marea anterior): eliges hasta 5 versos manteniendo
 * presionada la letra y se arma una tarjeta vertical 1080×1920, lista para estados e historias,
 * con la portada, la canción, los versos y el logo de Marea.
 */

private val MareaBlue = Color(0xFF1E90F0)
private val MareaCyan = Color(0xFF5CD6FF)
private val MareaViolet = Color(0xFF5B4BDB)
private val MareaNavy = Color(0xFF0B1720)

/** Estilos de la imagen. */
enum class LyricsCardStyle(val label: String) {
    MAREA("Marea"),
    PORTADA("Portada"),
    NOCHE("Noche"),
}

/** Lo máximo que se puede elegir para una tarjeta. */
const val MAX_SHARED_LINES = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareLyricsSheet(
    title: String,
    artist: String,
    coverUrl: String?,
    lines: List<String>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var style by remember { mutableStateOf(LyricsCardStyle.MAREA) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var coverLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(coverUrl) {
        cover = loadCover(context, coverUrl)
        coverLoaded = true
    }
    LaunchedEffect(style, coverLoaded) {
        if (!coverLoaded) return@LaunchedEffect
        image = null
        image = withContext(Dispatchers.Default) { renderLyricsCard(context, title, artist, lines, cover, style) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0E1C27),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                "Compartir letra",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.62f)
                    .aspectRatio(CARD_W.toFloat() / CARD_H)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = image
                if (bmp == null) {
                    CircularProgressIndicator(color = MareaCyan, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                } else {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Vista previa",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LyricsCardStyle.entries.forEach { option ->
                    val selected = style == option
                    Text(
                        option.label,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(if (selected) Color(0xFF2B5578) else Color(0xFF16304A))
                            .clickable { style = option }
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(50))
                    .background(if (image != null) MareaBlue else MareaBlue.copy(alpha = 0.4f))
                    .clickable(enabled = image != null) {
                        image?.let { shareImage(context, it, title, artist) }
                        onDismiss()
                    }
                    .padding(vertical = 15.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Compartir imagen", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private suspend fun loadCover(context: Context, url: String?): Bitmap? {
    if (url.isNullOrBlank()) return null
    return withContext(Dispatchers.IO) {
        runCatching {
            val request = ImageRequest.Builder(context).data(url).size(720).allowHardware(false).build()
            val drawable = (context.imageLoader.execute(request) as? SuccessResult)?.drawable ?: return@runCatching null
            (drawable as? BitmapDrawable)?.bitmap ?: drawable.toBitmap()
        }.getOrNull()
    }
}

private const val CARD_W = 1080
private const val CARD_H = 1920

/** El tono con más presencia de la portada; las portadas grises caen en el azul de Marea. */
private fun dominantColor(bitmap: Bitmap): Color? {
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
        val wgt = s * (1f - abs(v - 0.65f))
        val b = ((hsv[0] / 360f) * buckets).toInt().coerceIn(0, buckets - 1)
        weight[b] += wgt
        sumR[b] += ((p shr 16) and 0xFF) * wgt
        sumG[b] += ((p shr 8) and 0xFF) * wgt
        sumB[b] += (p and 0xFF) * wgt
    }
    val best = weight.indices.maxByOrNull { weight[it] } ?: return null
    if (weight[best] < pixels.size * 0.02f) return null
    return Color(
        (sumR[best] / weight[best]).toInt(),
        (sumG[best] / weight[best]).toInt(),
        (sumB[best] / weight[best]).toInt(),
    )
}

/** Dibuja la tarjeta 1080×1920 con los versos. */
private fun renderLyricsCard(
    context: Context,
    title: String,
    artist: String,
    lines: List<String>,
    cover: Bitmap?,
    style: LyricsCardStyle,
): Bitmap {
    val bmp = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val w = CARD_W.toFloat()
    val h = CARD_H.toFloat()
    val tint = cover?.let { dominantColor(Bitmap.createScaledBitmap(it, 48, 48, true)) } ?: MareaBlue
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    when (style) {
        LyricsCardStyle.MAREA -> {
            canvas.drawColor(MareaNavy.toArgb())
            drawOrb(canvas, w * 0.1f, h * 0.05f, w * 1.0f, tint.copy(alpha = 0.55f).toArgb())
            drawOrb(canvas, w * 1.0f, h * 0.55f, w * 0.8f, MareaCyan.copy(alpha = 0.18f).toArgb())
            drawOrb(canvas, w * 0.2f, h * 0.98f, w * 0.9f, MareaViolet.copy(alpha = 0.30f).toArgb())
        }
        LyricsCardStyle.PORTADA -> {
            canvas.drawColor(MareaNavy.toArgb())
            if (cover != null) {
                // Portada muy reducida y vuelta a ampliar: queda difuminada sin librerías extra.
                val tiny = Bitmap.createScaledBitmap(cover, 12, 12, true)
                val blurred = Bitmap.createScaledBitmap(tiny, CARD_W / 4, CARD_H / 4, true)
                canvas.drawBitmap(blurred, null, RectF(0f, 0f, w, h), paint)
            }
            paint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0x55000000, 0x99000000.toInt(), 0xE6000000.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
        }
        LyricsCardStyle.NOCHE -> {
            canvas.drawColor(0xFF05090D.toInt())
            drawOrb(canvas, w * 0.5f, h * 0.45f, w * 0.9f, tint.copy(alpha = 0.22f).toArgb())
        }
    }

    val margin = 96f
    val font = ResourcesCompat.getFont(context, R.font.inter) ?: Typeface.DEFAULT
    val bold = Typeface.create(font, Typeface.BOLD)

    val versePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        typeface = bold
        textSize = if (lines.joinToString(" ").length > 160) 64f else 76f
    }
    val verseText = lines.joinToString("\n")
    val verseLayout = StaticLayout.Builder
        .obtain(verseText, 0, verseText.length, versePaint, (w - margin * 2).toInt())
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(14f, 1f)
        .build()

    val coverSize = 168f
    val blockHeight = coverSize + 64f + verseLayout.height
    var top = ((h - blockHeight) / 2f).coerceAtLeast(220f)

    val coverRect = RectF(margin, top, margin + coverSize, top + coverSize)
    if (cover != null) {
        val shader = BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = coverSize / minOf(cover.width, cover.height)
        val matrix = android.graphics.Matrix().apply {
            setScale(scale, scale)
            postTranslate(
                coverRect.left - (cover.width * scale - coverSize) / 2f,
                coverRect.top - (cover.height * scale - coverSize) / 2f,
            )
        }
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        canvas.drawRoundRect(coverRect, 28f, 28f, paint)
        paint.shader = null
    } else {
        paint.color = MareaBlue.toArgb()
        canvas.drawRoundRect(coverRect, 28f, 28f, paint)
    }

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        typeface = bold
        textSize = 46f
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MareaCyan.toArgb()
        typeface = font
        textSize = 38f
    }
    val textLeft = coverRect.right + 32f
    val textWidth = w - margin - textLeft
    val shownTitle = TextUtils.ellipsize(title, titlePaint, textWidth, TextUtils.TruncateAt.END)
    val shownArtist = TextUtils.ellipsize(artist, artistPaint, textWidth, TextUtils.TruncateAt.END)
    canvas.drawText(shownTitle.toString(), textLeft, coverRect.centerY() - 8f, titlePaint)
    canvas.drawText(shownArtist.toString(), textLeft, coverRect.centerY() + 44f, artistPaint)

    top = coverRect.bottom + 64f
    // Barra de acento a la izquierda de los versos.
    paint.shader = LinearGradient(0f, top, 0f, top + verseLayout.height, MareaCyan.toArgb(), MareaBlue.toArgb(), Shader.TileMode.CLAMP)
    canvas.drawRoundRect(RectF(margin - 40f, top + 6f, margin - 30f, top + verseLayout.height - 6f), 5f, 5f, paint)
    paint.shader = null
    canvas.save()
    canvas.translate(margin, top)
    verseLayout.draw(canvas)
    canvas.restore()

    // Pie: logo y nombre de Marea.
    val logo = BitmapFactory.decodeResource(context.resources, R.drawable.marea_logo)
    val logoSize = 72f
    val footerY = h - 150f
    if (logo != null) {
        canvas.drawBitmap(logo, null, RectF(margin, footerY - logoSize / 2f, margin + logoSize, footerY + logoSize / 2f), paint)
    }
    val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        typeface = bold
        textSize = 44f
    }
    canvas.drawText("Marea", margin + logoSize + 22f, footerY + 15f, brandPaint)
    return bmp
}

private fun drawOrb(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(cx, cy, radius, color, android.graphics.Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    canvas.drawCircle(cx, cy, radius, paint)
}

private fun shareImage(context: Context, bitmap: Bitmap, title: String, artist: String) {
    runCatching {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, "marea_letra.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // El mismo proveedor de archivos que los reportes de Square (ver report_paths.xml).
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "$title — $artist · en Marea")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Compartir letra").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
