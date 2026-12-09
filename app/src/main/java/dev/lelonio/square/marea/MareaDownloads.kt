package dev.lelonio.square.marea

import androidx.compose.runtime.mutableStateOf

/** Lo que el botón de descarga del reproductor necesita de la canción que suena. */
data class MareaDownloadAction(
    /** Pedida para guardarse (descargando o ya descargada). */
    val kept: Boolean,
    /** Ya está completa en el teléfono. */
    val done: Boolean,
    /** Avance de 0 a 1 mientras se descarga; null si no se está descargando. */
    val progress: Float?,
    val toggle: () -> Unit
)

/** La canción que suena, para el botón de descarga del reproductor (lo pone SquareApp). */
object MareaNowPlaying {
    val download = mutableStateOf<MareaDownloadAction?>(null)
}
