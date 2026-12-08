package com.marea.music.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/*
 * Piezas del tema que espera el vidrio líquido traído de Square
 * (https://github.com/Lelonio/Square, `ui/theme`), GPL-3.0. Marea es siempre oscura.
 */

/** Fuerza el color de texto/íconos sobre una superficie (null = el de Marea). */
val LocalInkOverride = compositionLocalOf<Color?> { null }

/** Marea usa tema oscuro siempre. */
val LocalLightTheme = staticCompositionLocalOf { false }

/** Color de texto e íconos. */
val Ink: Color
    @Composable get() = LocalInkOverride.current ?: MareaText

/** Brillo del borde del vidrio en barras. */
const val BarHighlightAlpha = 0.3f
