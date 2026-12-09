package com.marea.music.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.marea.music.ui.glass.LiquidBottomTab
import com.marea.music.ui.glass.LiquidBottomTabs
import com.marea.music.ui.glass.SquareBottomBar
import com.marea.music.ui.glass.backdrop.Backdrop
import com.marea.music.ui.theme.MareaAccent
import com.marea.music.ui.theme.MareaCyan
import com.marea.music.ui.theme.MareaText

/** Una pestaña de la barra. */
data class BarDestination(val label: String, val icon: ImageVector)

/** Película azul noche sobre el vidrio (Square usa una casi neutra; aquí es la de Marea). */
private val MareaGlassFilm = Color(0xFF0B1720).copy(alpha = 0.42f)
private val MareaPuck = Color(0xFF1E90F0).copy(alpha = 0.22f)

/**
 * La barra de abajo de Square, en azul:
 * - pestañas de vidrio líquido que refractan lo que pasa por detrás, con una píldora que se
 *   arrastra entre pestañas y se estira como gota;
 * - al bajar por una lista se pliega con [fold] (0 abierta, 1 plegada): queda el círculo de la
 *   pestaña actual, el mini reproductor en medio y el círculo de buscar.
 *
 * Piezas de Square (https://github.com/Lelonio/Square, `ui/glass`), GPL-3.0; vidrio de
 * Kyant0/backdrop, Apache-2.0.
 */
@Composable
fun MareaLiquidBar(
    destinations: List<BarDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onSearch: () -> Unit,
    fold: State<Float>,
    backdrop: Backdrop,
    accessoryVisible: Boolean,
    modifier: Modifier = Modifier,
    /** false en pantallas que no son una pestaña (Buscar): la píldora se esconde. */
    indicatorVisible: Boolean = true,
    accessory: @Composable () -> Unit
) {
    val selectedState = rememberUpdatedState(selected)
    val readSelected = remember { { selectedState.value } }
    SquareBottomBar(
        fold = fold,
        selectedIndex = selected,
        accessoryVisible = accessoryVisible,
        modifier = modifier,
        openHeight = 61.dp,
        foldedHeight = 58.dp,
        accessoryHeight = 60.dp,
        hasStandalone = false,
        capsule = { readFold ->
            Box(modifier = Modifier.fillMaxSize()) {
                // Sin vidrio líquido la cápsula de Square es transparente (no hay fondo copiado):
                // debajo va una cápsula azul sólida para que la lista no se lea a través.
                if (!com.marea.music.ui.glass.morph.LiquidGlassRenderer.userEnabled) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = (1f - readFold() * 2f).coerceIn(0f, 1f) }
                            .background(Glass.fillStrong, CircleShape)
                            .border(1.dp, Glass.border, CircleShape)
                    )
                }
                // Abierta: las pestañas de vidrio. Se desvanecen en la primera mitad del plegado.
                LiquidBottomTabs(
                    selectedTabIndex = readSelected,
                    onTabSelected = onSelect,
                    backdrop = backdrop,
                    tabsCount = destinations.size,
                    accentColor = MareaCyan,
                    // Sin vidrio líquido no hay fondo copiado: película casi opaca para que el
                    // contenido de atrás no se lea a través de la barra.
                    containerColor = if (com.marea.music.ui.glass.morph.LiquidGlassRenderer.userEnabled) MareaGlassFilm
                        else androidx.compose.ui.graphics.Color(0xF20E1C27),
                    indicatorColor = MareaPuck,
                    height = 61.dp,
                    lensDepth = 20.dp,
                    indicatorVisible = indicatorVisible,
                    modifier = Modifier.graphicsLayer { alpha = (1f - readFold() * 2f).coerceIn(0f, 1f) }
                ) {
                    destinations.forEachIndexed { index, dest ->
                        LiquidBottomTab(onClick = { onSelect(index) }) {
                            Icon(
                                dest.icon,
                                contentDescription = dest.label,
                                tint = if (index == selected && indicatorVisible) MareaCyan else MareaText,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                dest.label,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (index == selected && indicatorVisible) MareaCyan else MareaText
                            )
                        }
                    }
                }
                // Plegada: el círculo de la pestaña actual (tocarlo vuelve a abrir la barra).
                // Solo existe mientras la barra está plegada: antes, transparente pero encima de
                // todo, se quedaba con cada toque de las pestañas y ninguna respondía.
                val foldedNow by remember { derivedStateOf { readFold() > 0.5f } }
                if (foldedNow) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = (readFold() * 2f - 1f).coerceIn(0f, 1f) }
                            .frosted(CircleShape, tint = Glass.frostTint, fallback = Glass.fillStrong)
                            .border(1.dp, Glass.border, CircleShape)
                            .clickable { onSelect(selected) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            destinations[selected].icon,
                            contentDescription = destinations[selected].label,
                            tint = MareaCyan,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            }
        },
        standalone = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pressScale()
                    .frosted(CircleShape, tint = Glass.frostTint, fallback = Glass.fillStrong)
                    .background(MareaAccent.copy(alpha = 0.06f), CircleShape)
                    .border(1.dp, Glass.border, CircleShape)
                    .clickable(onClick = onSearch),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Search, contentDescription = "Buscar", tint = MareaText, modifier = Modifier.size(24.dp))
            }
        },
        accessory = accessory
    )
}
