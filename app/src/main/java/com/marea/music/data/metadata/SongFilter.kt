package com.marea.music.data.metadata

import com.marea.music.domain.model.TrackItem

/**
 * Deja pasar solo canciones: fuera podcasts, entrevistas, mixes de una hora, álbumes completos,
 * tutoriales, noticias, audiolibros, ASMR, prédicas, tráileres y audios demasiado cortos o largos.
 * Se usa en radios, recomendaciones, artistas similares y búsquedas de canciones.
 */
object SongFilter {

    /** Una canción dura entre 45 s y 12 min (si no se sabe la duración, se deja pasar). */
    private const val MIN_SECONDS = 45L
    private const val MAX_SECONDS = 12 * 60L

    private val notSongWords = listOf(
        "podcast", "episodio", "episode", "entrevista", "interview", "noticias",
        "full album", "album completo", "álbum completo", "disco completo", "full ep",
        "megamix", "mega mix", "enganchado", "enganchados", "mixtape completo",
        "1 hour", "1 hora", "2 horas", "10 hours", "horas de", "hour loop",
        "compilation", "compilacion", "compilación", "recopilatorio", "lo mejor de", "grandes exitos", "grandes éxitos",
        "playlist", "top 10", "top 20", "top 50", "top 100",
        "tutorial", "como tocar", "cómo tocar", "how to play", "lesson", "leccion", "lección",
        "audiolibro", "audiobook", "asmr", "meditacion", "meditación", "sleep sounds", "white noise", "ruido blanco",
        "predica", "prédica", "sermon", "sermón", "homilia", "homilía",
        "trailer", "tráiler", "teaser", "gameplay", "unboxing", "review", "reseña",
        "reaction", "reaccion", "reacción", "react ", "behind the scenes", "detras de camaras", "detrás de cámaras",
        "making of", "documental", "documentary", "shorts", "#shorts", "tiktok compilation",
        "letra explicada", "explicacion", "explicación", "analisis", "análisis",
        "ringtone", "tono de llamada", "sound effect", "efecto de sonido"
    )

    fun isSong(track: TrackItem): Boolean {
        val seconds = track.durationSeconds
        if (seconds in 1 until MIN_SECONDS || seconds > MAX_SECONDS) return false
        val text = " " + "${track.title} ${track.cleanTitle} ${track.artist}".lowercase() + " "
        return notSongWords.none { text.contains(it) }
    }

    fun songsOnly(tracks: List<TrackItem>): List<TrackItem> = tracks.filter(::isSong)
}
