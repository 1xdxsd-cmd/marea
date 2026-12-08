package com.marea.music.data.history

import android.content.Context
import com.marea.music.data.metadata.TitleCleaner
import com.marea.music.domain.model.TrackItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Una canción escuchada y cuántas veces. */
data class PlayedTrack(
    val track: TrackItem,
    val plays: Int,
    val lastPlayed: Long,
    /** Mes de las reproducciones de [monthPlays], como 202612. */
    val monthKey: Int = 0,
    val monthPlays: Int = 0,
    /** Semana de las reproducciones de [weekPlays], como 202650 (año + semana). */
    val weekKey: Int = 0,
    val weekPlays: Int = 0
)

/** Semana actual como número AAAASS. */
fun currentWeekKey(now: Long = System.currentTimeMillis()): Int {
    val c = java.util.Calendar.getInstance().apply {
        firstDayOfWeek = java.util.Calendar.MONDAY
        timeInMillis = now
    }
    return c.get(java.util.Calendar.YEAR) * 100 + c.get(java.util.Calendar.WEEK_OF_YEAR)
}

/** Mes actual como número AAAAMM. */
fun currentMonthKey(now: Long = System.currentTimeMillis()): Int {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = now }
    return c.get(java.util.Calendar.YEAR) * 100 + (c.get(java.util.Calendar.MONTH) + 1)
}

/** Un artista escuchado, con la portada de su canción más escuchada. */
data class TopArtist(
    val name: String,
    val coverUrl: String,
    val plays: Int
)

/**
 * Historial de escucha guardado en el teléfono (archivo JSON), base de "Tu top" y de las
 * canciones de los artistas que más escuchas.
 */
class ListeningHistory(context: Context) {
    private val file = File(context.filesDir, "listening_history.json")
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _entries = MutableStateFlow<List<PlayedTrack>>(emptyList())
    val entries: StateFlow<List<PlayedTrack>> = _entries.asStateFlow()

    init {
        io.launch { _entries.value = load() }
    }

    fun record(track: TrackItem) {
        if (track.id.isBlank() || track.cleanTitle.isBlank() && track.title.isBlank()) return
        val now = System.currentTimeMillis()
        val month = currentMonthKey(now)
        val week = currentWeekKey(now)
        _entries.update { list ->
            val existing = list.firstOrNull { it.track.id == track.id }
            val updated = if (existing != null) {
                existing.copy(
                    track = track,
                    plays = existing.plays + 1,
                    lastPlayed = now,
                    monthKey = month,
                    monthPlays = if (existing.monthKey == month) existing.monthPlays + 1 else 1,
                    weekKey = week,
                    weekPlays = if (existing.weekKey == week) existing.weekPlays + 1 else 1
                )
            } else {
                PlayedTrack(
                    track = track, plays = 1, lastPlayed = now,
                    monthKey = month, monthPlays = 1, weekKey = week, weekPlays = 1
                )
            }
            (listOf(updated) + list.filter { it.track.id != track.id }).take(MAX_ENTRIES)
        }
        val snapshot = _entries.value
        io.launch { save(snapshot) }
    }

    /** Las canciones más escuchadas (empate: la más reciente primero). */
    fun topTracks(limit: Int = 10): List<PlayedTrack> =
        _entries.value.sortedWith(compareByDescending<PlayedTrack> { it.plays }.thenByDescending { it.lastPlayed })
            .take(limit)

    fun topArtists(limit: Int = 10): List<TopArtist> =
        topArtistsOf(_entries.value, limit)

    /**
     * Une un historial importado de un respaldo con el actual: por canción se queda con más
     * reproducciones y la fecha más reciente.
     */
    fun importEntries(imported: List<PlayedTrack>) {
        if (imported.isEmpty()) return
        _entries.update { list ->
            val byId = LinkedHashMap<String, PlayedTrack>()
            (list + imported).forEach { e ->
                val prev = byId[e.track.id]
                byId[e.track.id] = if (prev == null) e else prev.copy(
                    plays = maxOf(prev.plays, e.plays),
                    lastPlayed = maxOf(prev.lastPlayed, e.lastPlayed),
                    monthKey = maxOf(prev.monthKey, e.monthKey),
                    monthPlays = if (prev.monthKey >= e.monthKey) prev.monthPlays else e.monthPlays,
                    weekKey = maxOf(prev.weekKey, e.weekKey),
                    weekPlays = if (prev.weekKey >= e.weekKey) prev.weekPlays else e.weekPlays
                )
            }
            byId.values.sortedByDescending { it.lastPlayed }.take(MAX_ENTRIES)
        }
        val snapshot = _entries.value
        io.launch { save(snapshot) }
    }

    private fun load(): List<PlayedTrack> = runCatching {
        if (!file.exists()) return emptyList()
        decode(JSONArray(file.readText()))
    }.getOrDefault(emptyList())

    private fun save(list: List<PlayedTrack>) {
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(encode(list).toString())
            tmp.renameTo(file)
        }
    }

    /** El historial como JSON, para el respaldo. */
    fun exportJson(): JSONArray = encode(_entries.value)

    companion object {
        private const val MAX_ENTRIES = 400

        fun decode(arr: JSONArray): List<PlayedTrack> = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            if (id.isBlank()) return@mapNotNull null
            PlayedTrack(
                track = TrackItem(
                    id = id,
                    title = o.optString("title"),
                    cleanTitle = o.optString("cleanTitle"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    durationSeconds = o.optLong("duration"),
                    thumbnailUrl = o.optString("thumb"),
                    hdCoverUrl = o.optString("cover"),
                    sourceUrl = o.optString("source")
                ),
                plays = o.optInt("plays", 1),
                lastPlayed = o.optLong("last"),
                monthKey = o.optInt("month", 0),
                monthPlays = o.optInt("monthPlays", 0),
                weekKey = o.optInt("week", 0),
                weekPlays = o.optInt("weekPlays", 0)
            )
        }

        fun encode(list: List<PlayedTrack>): JSONArray {
            val arr = JSONArray()
            list.forEach { p ->
                arr.put(
                    JSONObject()
                        .put("id", p.track.id)
                        .put("title", p.track.title)
                        .put("cleanTitle", p.track.cleanTitle)
                        .put("artist", p.track.artist)
                        .put("album", p.track.album)
                        .put("duration", p.track.durationSeconds)
                        .put("thumb", p.track.thumbnailUrl)
                        .put("cover", p.track.hdCoverUrl)
                        .put("source", p.track.sourceUrl)
                        .put("plays", p.plays)
                        .put("last", p.lastPlayed)
                        .put("month", p.monthKey)
                        .put("monthPlays", p.monthPlays)
                        .put("week", p.weekKey)
                        .put("weekPlays", p.weekPlays)
                )
            }
            return arr
        }

        fun topArtistsOf(entries: List<PlayedTrack>, limit: Int = 10): List<TopArtist> =
            entries
                .filter { it.track.artist.isNotBlank() }
                .groupBy { TitleCleaner.extractPrimaryArtist(it.track.artist).ifBlank { it.track.artist } }
                .map { (name, plays) ->
                    TopArtist(
                        name = name,
                        coverUrl = plays.maxByOrNull { it.plays }?.track?.bestCoverUrl.orEmpty(),
                        plays = plays.sumOf { it.plays }
                    )
                }
                .filter { !it.name.equals("Artista desconocido", ignoreCase = true) }
                .sortedByDescending { it.plays }
                .take(limit)
    }
}
