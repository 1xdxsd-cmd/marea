package com.marea.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.marea.music.ui.theme.MareaText
import com.marea.music.ui.theme.MareaTextSecondary

/** Una tarjeta de ajustes: ícono en un cuadro de color, título y descripción. */
data class GlassTile(
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val color: Color,
    /** Marca la tarjeta como activa (por ejemplo, Premium o efectos encendidos). */
    val active: Boolean = false,
    val onClick: () -> Unit
)

/**
 * Cuadrícula de dos columnas de tarjetas de vidrio, como los Ajustes de Square
 * (https://github.com/Lelonio/Square). Cada tarjeta se hunde un poco al tocarla.
 */
@Composable
fun GlassTileGrid(tiles: List<GlassTile>, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        tiles.chunked(2).forEachIndexed { row, pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pair.forEachIndexed { col, tile ->
                    GlassTileCard(
                        tile = tile,
                        modifier = Modifier
                            .weight(1f)
                            .enterOnce(row * 2 + col)
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun GlassTileCard(tile: GlassTile, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(26.dp)
    Column(
        modifier = modifier
            .heightIn(min = 132.dp)
            .pressScale()
            .clip(shape)
            .background(LiquidFill, shape)
            .then(
                if (tile.active) Modifier.background(
                    Brush.linearGradient(listOf(tile.color.copy(alpha = 0.22f), Color.Transparent)),
                    shape
                ) else Modifier
            )
            .border(1.dp, LiquidRim, shape)
            .clickable(onClick = tile.onClick)
            .padding(16.dp)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(tile.color.copy(alpha = 0.18f), RoundedCornerShape(14.dp))
                .border(1.dp, tile.color.copy(alpha = 0.35f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(tile.icon, contentDescription = null, tint = tile.color, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(
            tile.title,
            color = MareaText,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            tile.subtitle,
            color = MareaTextSecondary,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
