package dev.lelonio.square.backend.youtube

import dev.lelonio.square.data.CatalogTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Marea: playlists propias guardadas en el teléfono, sin cuenta de Google.
 *
 * Square solo tiene playlists con una cuenta de YouTube Music; Marea no usa esa cuenta, así que
 * cuando no hay sesión de YouTube la biblioteca vive aquí: "Me gusta" (el id de YouTube "LM") y
 * las playlists que crea la persona. Cada canción guarda sus datos (título, artista, portada) para
 * verse sin internet; las que falten se piden a YouTube Music al abrir la playlist.
 */
object MareaLocalPlaylists {

    @Serializable
    data class Entry(
        val id: String,
        val name: String,
        val createdAt: Long,
        val tracks: List<String> = emptyList(),
    )

    @Serializable
    private data class Library(
        val playlists: List<Entry> = emptyList(),
        val meta: Map<String, CatalogTrack> = emptyMap(),
    )

    /** "Me gusta": el mismo id que YouTube da a las canciones que te gustan. */
    const val LIKED_ID = "LM"
    const val LIKED_NAME = "Me gusta"
    private const val LOCAL_PREFIX = "MAREA"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var file: File? = null
    private var library = Library()

    private val _version = MutableStateFlow(0)
    /** Sube cada vez que algo cambia (para refrescar la biblioteca y el respaldo). */
    val version: StateFlow<Int> = _version.asStateFlow()

    @Synchronized
    fun init(dir: File) {
        if (file != null) return
        val f = File(dir, "marea_playlists.json")
        file = f
        library = runCatching { json.decodeFromString(Library.serializer(), f.readText()) }.getOrDefault(Library())
    }

    fun isLocal(id: String): Boolean = id == LIKED_ID || id.startsWith(LOCAL_PREFIX)

    /** Todas, con "Me gusta" primero aunque esté vacía. */
    @Synchronized
    fun playlists(): List<Entry> {
        val liked = library.playlists.firstOrNull { it.id == LIKED_ID } ?: Entry(LIKED_ID, LIKED_NAME, 0L)
        return listOf(liked) + library.playlists.filter { it.id != LIKED_ID }.sortedByDescending { it.createdAt }
    }

    @Synchronized
    fun tracks(id: String): List<String> = library.playlists.firstOrNull { it.id == id }?.tracks.orEmpty()

    @Synchronized
    fun meta(uri: String): CatalogTrack? = library.meta[uri]

    @Synchronized
    fun create(name: String): Entry {
        val entry = Entry(
            id = LOCAL_PREFIX + System.currentTimeMillis().toString(36),
            name = name.trim().ifBlank { "Mi playlist" },
            createdAt = System.currentTimeMillis(),
        )
        library = library.copy(playlists = library.playlists + entry)
        save()
        return entry
    }

    @Synchronized
    fun rename(id: String, name: String) = update(id) { it.copy(name = name.trim().ifBlank { it.name }) }

    @Synchronized
    fun delete(id: String) {
        if (id == LIKED_ID) return
        library = library.copy(playlists = library.playlists.filter { it.id != id })
        save()
    }

    /** Agrega una canción (en "Me gusta", al principio, como las apps de música). */
    @Synchronized
    fun add(id: String, trackUri: String, known: CatalogTrack? = null) {
        if (known != null) rememberTracks(listOf(known), persist = false)
        update(id) { entry ->
            if (trackUri in entry.tracks) entry
            else entry.copy(tracks = if (id == LIKED_ID) listOf(trackUri) + entry.tracks else entry.tracks + trackUri)
        }
    }

    @Synchronized
    fun remove(id: String, trackUri: String) = update(id) { it.copy(tracks = it.tracks - trackUri) }

    @Synchronized
    fun contains(id: String, trackUri: String): Boolean = trackUri in tracks(id)

    /** Guarda los datos de canciones vistas (título, portada…) para mostrarlas sin internet. */
    @Synchronized
    fun rememberTracks(tracks: List<CatalogTrack>, persist: Boolean = true) {
        if (tracks.isEmpty()) return
        library = library.copy(meta = library.meta + tracks.associateBy { it.uri })
        if (persist) save()
    }

    private fun update(id: String, change: (Entry) -> Entry) {
        val existing = library.playlists.firstOrNull { it.id == id }
            ?: if (id == LIKED_ID) Entry(LIKED_ID, LIKED_NAME, 0L) else return
        val updated = change(existing)
        library = library.copy(playlists = library.playlists.filter { it.id != id } + updated)
        save()
    }

    /** Todo como JSON (para el respaldo de la cuenta). */
    @Synchronized
    fun exportJson(): String = json.encodeToString(Library.serializer(), library)

    /** Junta un respaldo con lo local sin borrar nada. */
    @Synchronized
    fun importJson(text: String) {
        val incoming = runCatching { json.decodeFromString(Library.serializer(), text) }.getOrNull() ?: return
        val byId = library.playlists.associateBy { it.id }.toMutableMap()
        incoming.playlists.forEach { p ->
            val mine = byId[p.id]
            byId[p.id] = if (mine == null) p else mine.copy(tracks = mine.tracks + (p.tracks - mine.tracks.toSet()))
        }
        library = Library(byId.values.toList(), incoming.meta + library.meta)
        save()
    }

    private fun save() {
        val f = file ?: return
        runCatching {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(json.encodeToString(Library.serializer(), library))
            tmp.renameTo(f)
        }
        _version.value++
    }
}
