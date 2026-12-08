package com.marea.music.player

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.marea.music.AppContainer
import com.marea.music.domain.model.TrackItem
import kotlinx.coroutines.flow.first

/**
 * Lo que se ve de Marea en Android Auto: Escuchado recientemente, Tu top, Descargas y tus
 * playlists. Cada canción lleva en su id la lista de la que viene, para que al tocarla esa lista
 * sea la cola.
 */
class AutoLibrary(private val container: AppContainer) {

    fun root(): MediaItem = folder(ROOT, "Marea")

    suspend fun children(parentId: String): List<MediaItem> = when {
        parentId == ROOT -> listOf(
            folder(RECENT, "Escuchado recientemente"),
            folder(TOP, "Tu top"),
            folder(DOWNLOADS, "Descargas"),
            folder(PLAYLISTS, "Playlists")
        )
        parentId == PLAYLISTS -> container.database.mareaDao().observePlaylistsWithTracks().first().map { p ->
            folder("$PLAYLIST_PREFIX${p.playlist.id}", p.playlist.name, p.playlist.coverUrl)
        }
        else -> tracksOf(parentId).map { playable(parentId, it) }
    }

    /** Canciones de una lista del árbol (también sirve para armar la cola al tocar una). */
    suspend fun tracksOf(parentId: String): List<TrackItem> = when {
        parentId == RECENT -> container.listeningHistory.entries.value
            .sortedByDescending { it.lastPlayed }.take(LIMIT).map { it.track }
        parentId == TOP -> container.listeningHistory.topTracks(LIMIT).map { it.track }
        parentId == DOWNLOADS -> container.database.mareaDao().observeDownloadedTracks().first()
            .take(LIMIT).map { it.toDomain() }
        parentId.startsWith(PLAYLIST_PREFIX) -> {
            val id = parentId.removePrefix(PLAYLIST_PREFIX).toLongOrNull()
            container.database.mareaDao().observePlaylistsWithTracks().first()
                .firstOrNull { it.playlist.id == id }
                ?.toDomain()?.tracks.orEmpty()
        }
        else -> emptyList()
    }

    /** "track|<lista>|<id>" → la canción y su lista; null si no es una canción del árbol. */
    suspend fun resolve(mediaId: String): Pair<TrackItem, List<TrackItem>>? {
        val parts = mediaId.split(SEP)
        if (parts.size != 3 || parts[0] != TRACK) return null
        val queue = tracksOf(parts[1])
        val track = queue.firstOrNull { it.id == parts[2] } ?: return null
        return track to queue
    }

    private fun folder(id: String, title: String, artwork: String = ""): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setArtworkUri(artwork.takeIf { it.isNotBlank() }?.let(Uri::parse))
                    .build()
            )
            .build()

    private fun playable(parentId: String, track: TrackItem): MediaItem =
        MediaItem.Builder()
            .setMediaId(listOf(TRACK, parentId, track.id).joinToString(SEP))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.cleanTitle.ifBlank { track.title })
                    .setArtist(track.artist)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setArtworkUri(track.bestCoverUrl.takeIf { it.isNotBlank() }?.let(Uri::parse))
                    .build()
            )
            .build()

    companion object {
        const val ROOT = "root"
        const val RECENT = "recent"
        const val TOP = "top"
        const val DOWNLOADS = "downloads"
        const val PLAYLISTS = "playlists"
        const val PLAYLIST_PREFIX = "playlist_"
        const val TRACK = "track"
        const val SEP = "|"
        const val LIMIT = 50
    }
}
