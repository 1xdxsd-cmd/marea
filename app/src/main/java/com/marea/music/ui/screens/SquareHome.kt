package com.marea.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marea.music.domain.model.TrackItem
import com.marea.music.ui.components.CoverArt
import com.marea.music.ui.components.GlassChip
import com.marea.music.ui.components.LiquidFill
import com.marea.music.ui.components.LiquidRim
import com.marea.music.ui.components.NowPlayingBars
import com.marea.music.ui.components.glow
import com.marea.music.ui.components.pressScale
import com.marea.music.ui.theme.BricolageGrotesque
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaAccentDeep
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary

/*
 * Piezas del Inicio y la Biblioteca con el diseño de Square (https://github.com/Lelonio/Square,
 * `ui/home/HomeScreen.kt`, `ui/library/LibraryScreen.kt`), GPL-3.0, en el azul de Marea.
 */

/** Sombra suave bajo una portada (Square la usa en todas sus tarjetas). */
internal fun Modifier.softShadow(shape: Shape, elevation: Dp = 16.dp): Modifier =
    this.shadow(elevation = elevation, shape = shape, ambientColor = Color.Black, spotColor = Color.Black.copy(alpha = 0.6f))

/** Cabecera: saludo pequeño, el nombre de la app grande y el avatar a la derecha. */
@Composable
internal fun SquareHomeHeader(greeting: String, initial: String, onAvatar: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 20.dp, top = 16.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(greeting, style = MaterialTheme.typography.labelLarge, color = MareaTextSecondary, maxLines = 1)
            com.marea.music.ui.components.KineticText(
                text = "Marea",
                style = MaterialTheme.typography.displaySmall.copy(
                    fontFamily = BricolageGrotesque,
                    fontWeight = FontWeight.Black,
                    fontSize = 44.sp,
                    lineHeight = 48.sp
                ),
                color = MareaText,
                stepMs = 45L
            )
        }
        Box(
            modifier = Modifier
                .size(44.dp)
                .pressScale()
                .glow(MareaAccent, spread = 6.dp, alpha = 0.35f)
                .clip(CircleShape)
                .background(com.marea.music.ui.components.Glass.accent, CircleShape)
                .clickable(onClick = onAvatar),
            contentAlignment = Alignment.Center
        ) {
            Text(initial, color = Color(0xFF0A1821), fontWeight = FontWeight.Black, fontSize = 18.sp)
        }
    }
}

/** Ánimos y géneros como chips de cristal: cada uno pone una mezcla. */
private val MOODS = listOf(
    "Fiesta" to "música para fiesta",
    "Triste" to "canciones tristes en español",
    "Relajarse" to "música relajante",
    "Entrenar" to "música para entrenar",
    "Romántica" to "baladas románticas",
    "Cumbia" to "cumbias",
    "Regional" to "regional mexicano",
    "Reguetón" to "reggaeton éxitos",
    "Rock" to "rock en español",
    "Concentrarse" to "música para concentrarse"
)

@Composable
internal fun MoodChips(onMood: (label: String, query: String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        MOODS.forEach { (label, query) ->
            GlassChip(text = label, selected = false, onClick = { onMood(label, query) })
        }
    }
}

/** Encabezado de sección: línea pequeña en mayúsculas arriba y el título grande. */
@Composable
internal fun SquareHeading(text: String, strapline: String? = null) {
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 30.dp)) {
        strapline?.takeIf { it.isNotBlank() }?.let {
            Text(
                it.uppercase(),
                style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.2.sp),
                color = MareaTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 2.dp)
            )
        }
        Text(
            text,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 28.sp
            ),
            color = MareaText
        )
    }
}

/** Botón circular de reproducir, a la derecha de un encabezado. */
@Composable
internal fun SquarePlayButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .size(44.dp)
            .pressScale()
            .glow(MareaAccent, spread = 6.dp, alpha = 0.35f)
            .clip(CircleShape)
            .background(MareaText, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = "Reproducir", tint = MareaAccentDeep, modifier = Modifier.size(26.dp))
    }
}

/**
 * Canciones como líneas, 4 por columna, y las columnas se deslizan de una en una: la forma que
 * Square (y YouTube Music) da a sus estantes más largos.
 */
@Composable
internal fun QuickPicks(tracks: List<TrackItem>, currentTrackId: String?, onPlay: (Int) -> Unit) {
    if (tracks.isEmpty()) return
    val columns = tracks.chunked(4)
    val width = (LocalConfiguration.current.screenWidthDp.dp - 44.dp).coerceAtMost(400.dp)
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        flingBehavior = rememberSnapFlingBehavior(state),
        modifier = Modifier.padding(top = 14.dp)
    ) {
        itemsIndexed(columns, key = { i, c -> "qp_${i}_${c.first().id}" }) { columnIndex, column ->
            Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                column.forEachIndexed { rowIndex, track ->
                    QuickPickRow(track, playing = track.id == currentTrackId) { onPlay(columnIndex * 4 + rowIndex) }
                }
            }
        }
    }
}

@Composable
private fun QuickPickRow(track: TrackItem, playing: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .pressScale(0.98f)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverArt(
            url = track.bestCoverUrl,
            shape = RoundedCornerShape(10.dp),
            requestSize = 160,
            modifier = Modifier.size(52.dp).softShadow(RoundedCornerShape(10.dp), 8.dp)
        )
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(
                track.cleanTitle.ifBlank { track.title },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (playing) MareaCyan else MareaText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                track.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MareaTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (playing) NowPlayingBars(height = 12.dp, barWidth = 2.dp, modifier = Modifier.padding(end = 6.dp))
    }
}

/** Fila horizontal de tarjetas. */
@Composable
internal fun <T> SquareCarousel(items: List<T>, content: @Composable (T) -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.padding(top = 14.dp)
    ) {
        itemsIndexed(items) { _, item -> content(item) }
    }
}

/** Canción: portada cuadrada con sombra suave y el título debajo. */
@Composable
internal fun SquareTrackTile(track: TrackItem, playing: Boolean, onClick: () -> Unit) {
    Column(Modifier.width(132.dp).pressScale().clickable(onClick = onClick)) {
        Box {
            CoverArt(
                url = track.bestCoverUrl,
                shape = RoundedCornerShape(18.dp),
                requestSize = 400,
                modifier = Modifier.size(132.dp).softShadow(RoundedCornerShape(18.dp), 14.dp)
            )
            if (playing) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(LiquidFill, CircleShape)
                        .border(1.dp, LiquidRim, CircleShape)
                        .padding(8.dp)
                ) { NowPlayingBars(height = 12.dp, barWidth = 2.dp) }
            }
        }
        Text(
            track.cleanTitle.ifBlank { track.title },
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (playing) MareaCyan else MareaText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp)
        )
        Text(
            track.artist,
            style = MaterialTheme.typography.bodySmall,
            color = MareaTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}

/** Playlist: portada de 152 dp con sombra, nombre y una línea debajo. */
@Composable
internal fun SquarePlaylistTile(name: String, subtitle: String?, cover: String, onClick: () -> Unit) {
    Column(Modifier.width(152.dp).pressScale().clickable(onClick = onClick)) {
        CoverArt(
            url = cover,
            shape = RoundedCornerShape(20.dp),
            requestSize = 460,
            modifier = Modifier.size(152.dp).softShadow(RoundedCornerShape(20.dp), 18.dp)
        )
        Text(
            name,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MareaText,
            maxLines = if (subtitle == null) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp)
        )
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MareaTextSecondary, maxLines = 1, modifier = Modifier.padding(horizontal = 2.dp))
        }
    }
}

/** Artista: retrato redondo (la forma distinta que hace que una fila de personas se lea así). */
@Composable
internal fun SquareArtistTile(name: String, photo: String, subtitle: String?, onClick: () -> Unit) {
    Column(
        Modifier.width(140.dp).pressScale().clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CoverArt(
            url = photo,
            shape = CircleShape,
            requestSize = 420,
            fallback = androidx.compose.material.icons.Icons.Rounded.PlayArrow,
            modifier = Modifier.size(132.dp).softShadow(CircleShape, 16.dp)
        )
        Spacer(Modifier.size(10.dp))
        Text(
            name,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MareaText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MareaTextSecondary, maxLines = 1)
        }
    }
}
