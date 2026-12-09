package dev.lelonio.square.marea

import androidx.compose.runtime.mutableStateOf

/** Lo que el botón de descarga del reproductor necesita de la canción que suena. */
data class MareaDownloadAction(
    /** Ya está en el teléfono (o pedida para descargarse). */
    val kept: Boolean,
    val toggle: () -> Unit
)

/** La canción que suena, para el botón de descarga del reproductor (lo pone SquareApp). */
object MareaNowPlaying {
    val download = mutableStateOf<MareaDownloadAction?>(null)
}
