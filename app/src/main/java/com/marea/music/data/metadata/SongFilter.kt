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

    // ---------- Repetidas ----------

    private val brackets = Regex("""[\(\[\{][^\)\]\}]*[\)\]\}]""")
    private val versionWords = Regex(
        """\b(video oficial|official video|official music video|video musical|audio oficial|official audio|""" +
            """lyric video|lyrics?|letra|con letra|album version|albun version|version album|versión álbum|""" +
            """version original|versión original|original mix|radio edit|remaster(ed)?( \d{4})?|""" +
            """hd|hq|4k|visualizer|visualiser|en vivo|live|explicit|clean|single version|""" +
            """official|oficial|videoclip|clip oficial|estreno|audio)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Llave de "la misma canción": artista principal + título sin paréntesis ni "(Video Oficial)",
     * "(Album Version)", "Letra", "En vivo"… Así "La Machaca", "La Machaca (Album Version)" y
     * "La Machaca (Video Oficial)" cuentan como una sola.
     */
    fun baseKey(track: TrackItem): String {
        val (artist, title) = TitleCleaner.extractArtistAndTrack(track.cleanTitle.ifBlank { track.title }, track.artist)
        val base = title
            .replace(brackets, " ")
            .replace(versionWords, " ")
            .replace(Regex("""\s+[-|/]\s*$"""), " ")
        val primary = TitleCleaner.extractPrimaryArtist(artist.ifBlank { track.artist })
        return TitleCleaner.normalizeForMatching(primary) + "|" + TitleCleaner.normalizeForMatching(base)
    }

    /** Quita versiones repetidas de la misma canción (se queda con la primera). */
    fun distinctSongs(tracks: List<TrackItem>): List<TrackItem> = tracks.distinctBy(::baseKey)
}
