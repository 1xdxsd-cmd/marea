package com.marea.music.domain.model

enum class DownloadStatus {
    NONE,
    QUEUED,
    DOWNLOADING,
    TAGGING,
    COMPLETED,
    FAILED
}

data class TrackItem(
    val id: String,
    val title: String,
    val cleanTitle: String,
    val artist: String,
    val album: String = "",
    val year: String = "",
    val durationSeconds: Long = 0L,
    val thumbnailUrl: String = "",
    val hdCoverUrl: String = "",
    val sourceUrl: String,
    val localFilePath: String? = null,
    val localUri: String? = null,
    val downloadStatus: DownloadStatus = DownloadStatus.NONE,
    val downloadProgress: Int = 0
) {
    val bestCoverUrl: String
        get() = hdCoverUrl.ifBlank { thumbnailUrl }

    val isDownloaded: Boolean
        get() = downloadStatus == DownloadStatus.COMPLETED && (!localUri.isNullOrBlank() || !localFilePath.isNullOrBlank())

    /** Episodio de podcast: el audio sale directo del RSS (no de YouTube). */
    val isPodcast: Boolean
        get() = id.startsWith("podcast:")
}

data class PlaylistPreview(
    val id: String,
    val title: String,
    val author: String,
    val thumbnailUrl: String,
    val sourceUrl: String,
    val tracks: List<TrackItem>
)

/** Una playlist de YouTube que aparece al buscar. */
data class PlaylistResult(
    val title: String,
    val author: String,
    val url: String,
    val thumbnailUrl: String,
    val trackCount: Long
)

data class LocalPlaylist(
    val id: Long,
    val name: String,
    val coverUrl: String,
    val sourceUrl: String?,
    val createdAt: Long,
    val tracks: List<TrackItem> = emptyList()
)

data class EnrichedMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val year: String,
    val coverUrl: String
)

data class LyricsResult(
    val plainLyrics: String?,
    val syncedLyrics: String?,
    /** Líneas ya leídas con tiempos por palabra (TTML), cuando la fuente los tiene. */
    val timedLines: List<com.marea.music.data.metadata.LyricLine>? = null,
    /** De dónde salió la letra, para el crédito bajo el panel. */
    val source: String? = null,
    /** El TTML original, para guardarlo en el teléfono y verlo sin internet. */
    val rawTtml: String? = null
) {
    /** Las líneas sincronizadas, de la mejor fuente disponible. */
    val lines: List<com.marea.music.data.metadata.LyricLine>
        get() = timedLines ?: com.marea.music.data.metadata.LrcParser.parse(syncedLyrics)
}
