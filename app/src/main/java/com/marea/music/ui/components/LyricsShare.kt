package com.marea.music.ui.components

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.IosShare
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
import com.marea.music.R
import com.marea.music.domain.model.TrackItem
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaBg
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary
import com.marea.music.ui.theme.MareaViolet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** Estilos de la imagen para compartir versos. */
enum class LyricsCardStyle(val label: String) {
    MAREA("Marea"),
    PORTADA("Portada"),
    NOCHE("Noche")
}

/**
 * Comparte versos como imagen vertical (lista para estados e historias), con la portada, el nombre
 * de la canción y el logo de Marea. Idea tomada de Apolo Music.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareLyricsSheet(track: TrackItem, lines: List<String>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var style by remember { mutableStateOf(LyricsCardStyle.MAREA) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var coverLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(track.bestCoverUrl) {
        cover = loadCover(context, track.bestCoverUrl)
        coverLoaded = true
    }
    LaunchedEffect(style, coverLoaded) {
        if (!coverLoaded) return@LaunchedEffect
        image = withContext(Dispatchers.Default) {
            renderLyricsCard(context, track, lines, cover, style)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0E1C27),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                "Compartir letra",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold),
                color = MareaText,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.62f)
                    .aspectRatio(CARD_W.toFloat() / CARD_H)
                    .clip(RoundedCornerShape(18.dp))
                    .glass(RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center
            ) {
                val bmp = image
                if (bmp == null) {
                    CircularProgressIndicator(color = MareaCyan, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                } else {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Vista previa",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LyricsCardStyle.entries.forEach { option ->
                    GlassChip(text = option.label, selected = style == option, onClick = { style = option })
                }
            }
            Spacer(Modifier.height(18.dp))
            GlowButton(
                text = "Compartir imagen",
                icon = Icons.Rounded.IosShare,
                enabled = image != null,
                onClick = {
                    image?.let { shareImage(context, it, track) }
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Elige hasta 5 versos manteniendo presionada la letra.",
                color = MareaTextSecondary,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

private suspend fun loadCover(context: Context, url: String): Bitmap? {
    if (url.isBlank()) return null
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

/** Dibuja la tarjeta 1080×1920 con los versos. */
private fun renderLyricsCard(
    context: Context,
    track: TrackItem,
    lines: List<String>,
    cover: Bitmap?,
    style: LyricsCardStyle
): Bitmap {
    val bmp = Bitmap.createBitmap(CARD_W, CARD_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val w = CARD_W.toFloat()
    val h = CARD_H.toFloat()
    val tint = cover?.let { dominantColor(Bitmap.createScaledBitmap(it, 48, 48, true)) } ?: MareaAccent
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // ---- Fondo ----
    when (style) {
        LyricsCardStyle.MAREA -> {
            canvas.drawColor(MareaBg.toArgb())
            drawOrb(canvas, w * 0.1f, h * 0.05f, w * 1.0f, tint.copy(alpha = 0.55f).toArgb())
            drawOrb(canvas, w * 1.0f, h * 0.55f, w * 0.8f, MareaCyan.copy(alpha = 0.18f).toArgb())
            drawOrb(canvas, w * 0.2f, h * 0.98f, w * 0.9f, MareaViolet.copy(alpha = 0.30f).toArgb())
        }
        LyricsCardStyle.PORTADA -> {
            canvas.drawColor(MareaBg.toArgb())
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
                Shader.TileMode.CLAMP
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
    val bold = ResourcesCompat.getFont(context, R.font.bricolage_grotesque_800) ?: Typeface.DEFAULT_BOLD
    val medium = ResourcesCompat.getFont(context, R.font.figtree_600) ?: Typeface.DEFAULT

    // ---- Versos ----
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

    // ---- Encabezado: portada + título + artista ----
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
                coverRect.top - (cover.height * scale - coverSize) / 2f
            )
        }
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        canvas.drawRoundRect(coverRect, 28f, 28f, paint)
        paint.shader = null
    } else {
        paint.color = MareaAccent.toArgb()
        canvas.drawRoundRect(coverRect, 28f, 28f, paint)
    }

    val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        typeface = bold
        textSize = 46f
    }
    val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MareaCyan.toArgb()
        typeface = medium
        textSize = 38f
    }
    val textLeft = coverRect.right + 32f
    val textWidth = w - margin - textLeft
    val title = TextUtils.ellipsize(track.cleanTitle.ifBlank { track.title }, titlePaint, textWidth, TextUtils.TruncateAt.END)
    val artist = TextUtils.ellipsize(track.artist, artistPaint, textWidth, TextUtils.TruncateAt.END)
    canvas.drawText(title.toString(), textLeft, coverRect.centerY() - 8f, titlePaint)
    canvas.drawText(artist.toString(), textLeft, coverRect.centerY() + 44f, artistPaint)

    top = coverRect.bottom + 64f
    // Barra de acento a la izquierda de los versos, como los títulos de la app.
    paint.shader = LinearGradient(0f, top, 0f, top + verseLayout.height, MareaCyan.toArgb(), MareaAccent.toArgb(), Shader.TileMode.CLAMP)
    canvas.drawRoundRect(RectF(margin - 40f, top + 6f, margin - 30f, top + verseLayout.height - 6f), 5f, 5f, paint)
    paint.shader = null
    canvas.save()
    canvas.translate(margin, top)
    verseLayout.draw(canvas)
    canvas.restore()

    // ---- Pie: logo y nombre de Marea ----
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

private fun shareImage(context: Context, bitmap: Bitmap, track: TrackItem) {
    runCatching {
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, "marea_letra.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "${track.cleanTitle.ifBlank { track.title }} — ${track.artist} · en Marea")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, "Compartir letra").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
