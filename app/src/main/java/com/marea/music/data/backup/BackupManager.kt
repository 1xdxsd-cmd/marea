package com.marea.music.data.backup

import android.content.Context
import android.net.Uri
import com.marea.music.data.history.ListeningHistory
import com.marea.music.data.local.MareaDao
import com.marea.music.data.local.PlaylistEntity
import com.marea.music.data.local.PlaylistTrackCrossRef
import com.marea.music.data.local.TrackEntity
import com.marea.music.domain.model.DownloadStatus
import com.marea.music.domain.model.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Cuánto entró al importar un respaldo. */
data class BackupSummary(val playlists: Int, val tracks: Int, val historyEntries: Int)

/**
 * Respaldo de Marea en un archivo JSON que el usuario guarda donde quiera (Drive, Descargas…):
 * playlists con sus canciones, historial de escucha y ajustes de efectos y letras. Sirve para no
 * perder nada al reinstalar o al cambiar de teléfono. Las canciones descargadas no van en el
 * respaldo (son archivos grandes); al importar quedan listas para volver a descargarse.
 *
 * Idea tomada de Apolo Music (respaldo con historial y ecualizador).
 */
class BackupManager(
    private val context: Context,
    private val dao: MareaDao,
    private val history: ListeningHistory
) {
    suspend fun export(uri: Uri) = withContext(Dispatchers.IO) {
        val root = JSONObject()
            .put("app", "Marea")
            .put("version", 1)
            .put("createdAt", System.currentTimeMillis())

        val playlists = JSONArray()
        dao.observePlaylistsWithTracks().first().forEach { pwt ->
            val tracks = JSONArray()
            pwt.tracks.forEach { tracks.put(trackJson(it.toDomain())) }
            playlists.put(
                JSONObject()
                    .put("name", pwt.playlist.name)
                    .put("cover", pwt.playlist.coverUrl)
                    .put("source", pwt.playlist.sourceUrl ?: "")
                    .put("createdAt", pwt.playlist.createdAt)
                    .put("tracks", tracks)
            )
        }
        root.put("playlists", playlists)
        root.put("history", history.exportJson())
        root.put("prefs", JSONObject().apply {
            PREF_FILES.forEach { name -> put(name, prefsJson(name)) }
        })

        context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(root.toString().toByteArray(Charsets.UTF_8))
        } ?: error("No se pudo escribir el archivo")
    }

    suspend fun import(uri: Uri): BackupSummary = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("No se pudo leer el archivo")
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?.takeIf { it.optString("app") == "Marea" }
            ?: error("Este archivo no es un respaldo de Marea")

        // Playlists: se agregan las que no existan con el mismo nombre.
        val existingNames = dao.observePlaylistsWithTracks().first().map { it.playlist.name.lowercase() }.toSet()
        var playlistCount = 0
        var trackCount = 0
        val playlists = root.optJSONArray("playlists") ?: JSONArray()
        for (i in 0 until playlists.length()) {
            val p = playlists.optJSONObject(i) ?: continue
            val name = p.optString("name").trim()
            if (name.isBlank() || name.lowercase() in existingNames) continue
            val playlistId = dao.insertPlaylist(
                PlaylistEntity(
                    name = name,
                    coverUrl = p.optString("cover"),
                    sourceUrl = p.optString("source").ifBlank { null },
                    createdAt = p.optLong("createdAt", System.currentTimeMillis())
                )
            )
            val tracks = p.optJSONArray("tracks") ?: JSONArray()
            val refs = mutableListOf<PlaylistTrackCrossRef>()
            for (t in 0 until tracks.length()) {
                val track = trackFromJson(tracks.optJSONObject(t) ?: continue) ?: continue
                dao.insertTrackIgnore(TrackEntity.fromDomain(track))
                refs += PlaylistTrackCrossRef(playlistId = playlistId, trackId = track.id, position = t)
                trackCount++
            }
            if (refs.isNotEmpty()) dao.insertPlaylistRefs(refs)
            playlistCount++
        }

        val historyEntries = root.optJSONArray("history")?.let { ListeningHistory.decode(it) }.orEmpty()
        history.importEntries(historyEntries)

        root.optJSONObject("prefs")?.let { prefs ->
            PREF_FILES.forEach { name -> prefs.optJSONObject(name)?.let { restorePrefs(name, it) } }
        }
        BackupSummary(playlistCount, trackCount, historyEntries.size)
    }

    private fun trackJson(track: TrackItem): JSONObject = JSONObject()
        .put("id", track.id)
        .put("title", track.title)
        .put("cleanTitle", track.cleanTitle)
        .put("artist", track.artist)
        .put("album", track.album)
        .put("year", track.year)
        .put("duration", track.durationSeconds)
        .put("thumb", track.thumbnailUrl)
        .put("cover", track.hdCoverUrl)
        .put("source", track.sourceUrl)

    private fun trackFromJson(o: JSONObject): TrackItem? {
        val id = o.optString("id")
        if (id.isBlank()) return null
        return TrackItem(
            id = id,
            title = o.optString("title"),
            cleanTitle = o.optString("cleanTitle"),
            artist = o.optString("artist"),
            album = o.optString("album"),
            year = o.optString("year"),
            durationSeconds = o.optLong("duration"),
            thumbnailUrl = o.optString("thumb"),
            hdCoverUrl = o.optString("cover"),
            sourceUrl = o.optString("source"),
            downloadStatus = DownloadStatus.NONE
        )
    }

    private fun prefsJson(name: String): JSONObject {
        val json = JSONObject()
        context.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (key, value) ->
            when (value) {
                is Boolean, is Int, is Long, is Float, is String -> json.put(key, JSONObject().put("t", typeOf(value)).put("v", value))
            }
        }
        return json
    }

    private fun restorePrefs(name: String, json: JSONObject) {
        val editor = context.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
        json.keys().forEach { key ->
            val entry = json.optJSONObject(key) ?: return@forEach
            when (entry.optString("t")) {
                "b" -> editor.putBoolean(key, entry.optBoolean("v"))
                "i" -> editor.putInt(key, entry.optInt("v"))
                "l" -> editor.putLong(key, entry.optLong("v"))
                "f" -> editor.putFloat(key, entry.optDouble("v").toFloat())
                "s" -> editor.putString(key, entry.optString("v"))
            }
        }
        editor.apply()
    }

    private fun typeOf(value: Any): String = when (value) {
        is Boolean -> "b"
        is Int -> "i"
        is Long -> "l"
        is Float -> "f"
        else -> "s"
    }

    private companion object {
        /** Ajustes que viajan en el respaldo: ecualizador, efectos y sincronía de letras. */
        val PREF_FILES = listOf("marea_equalizer", "marea_effects", "marea_lyrics")
    }
}
