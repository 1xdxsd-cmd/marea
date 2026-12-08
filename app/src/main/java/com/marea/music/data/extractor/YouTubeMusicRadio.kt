package com.marea.music.data.extractor

import com.marea.music.data.metadata.TitleCleaner
import com.marea.music.domain.model.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * La radio oficial de YouTube Music ("Iniciar radio") a partir de una canción, sin cuenta de
 * Google: la misma lista que arma YouTube Music con su API interna (InnerTube, cliente WEB_REMIX,
 * lista `RDAMVM<id>`). Es la radio más acertada: canciones del mismo género, época y estilo.
 * Square y Metrolist usan esta misma API; aquí solo se pide la parte pública.
 */
class YouTubeMusicRadio(httpClient: OkHttpClient) {

    private val http = httpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    /** Canciones de la radio de [videoId] (sin la propia semilla), o vacío si falla. */
    suspend fun radioFor(videoId: String, limit: Int = 40): List<TrackItem> = withContext(Dispatchers.IO) {
        if (!VIDEO_ID.matches(videoId)) return@withContext emptyList()
        runCatching {
            val body = JSONObject()
                .put("context", JSONObject().put("client", JSONObject()
                    .put("clientName", "WEB_REMIX")
                    .put("clientVersion", CLIENT_VERSION)
                    .put("hl", "es")
                    .put("gl", "MX")))
                .put("videoId", videoId)
                .put("playlistId", "RDAMVM$videoId")
                .put("isAudioOnly", true)
                .put("enablePersistentPlaylistPanel", true)
                .put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/next?prettyPrint=false")
                .header("Content-Type", "application/json")
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", CLIENT_VERSION)
                .header("User-Agent", USER_AGENT)
                .post(body.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val text = http.newCall(request).execute().use { if (it.isSuccessful) it.body?.string() else null }
                ?: return@runCatching emptyList()
            parse(JSONObject(text), videoId).take(limit)
        }.getOrDefault(emptyList())
    }

    private fun parse(root: JSONObject, seed: String): List<TrackItem> {
        val panel = root.optJSONObject("contents")
            ?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
            ?.optJSONObject("tabbedRenderer")
            ?.optJSONObject("watchNextTabbedResultsRenderer")
            ?.optJSONArray("tabs")?.optJSONObject(0)
            ?.optJSONObject("tabRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("musicQueueRenderer")
            ?.optJSONObject("content")
            ?.optJSONObject("playlistPanelRenderer")
            ?.optJSONArray("contents") ?: return emptyList()
        val out = mutableListOf<TrackItem>()
        for (i in 0 until panel.length()) {
            val item = panel.optJSONObject(i)?.let {
                it.optJSONObject("playlistPanelVideoRenderer")
                    ?: it.optJSONObject("playlistPanelVideoWrapperRenderer")
                        ?.optJSONObject("primaryRenderer")
                        ?.optJSONObject("playlistPanelVideoRenderer")
            } ?: continue
            val id = item.optString("videoId")
            if (id.isBlank() || id == seed) continue
            val title = runsText(item.optJSONObject("title"))
            // "Artista • Álbum • Año": el artista es lo de antes del primer "•".
            val byline = runsText(item.optJSONObject("longBylineText") ?: item.optJSONObject("shortBylineText"))
            val artist = byline.substringBefore(" • ").trim()
            // En canciones el segundo dato es el álbum; en videos son las visualizaciones.
            val album = byline.split(" • ").getOrNull(1)?.trim().orEmpty()
                .takeUnless { Regex("visualizaciones|views|Me gusta|likes", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .orEmpty()
            val duration = parseDuration(runsText(item.optJSONObject("lengthText")))
            val thumb = item.optJSONObject("thumbnail")?.optJSONArray("thumbnails")?.let { arr ->
                arr.optJSONObject(arr.length() - 1)?.optString("url")
            }.orEmpty().let { upgrade(it) }
            if (title.isBlank()) continue
            out += TrackItem(
                id = id,
                title = "$artist - $title",
                cleanTitle = TitleCleaner.cleanTitle(title),
                artist = artist,
                album = album,
                durationSeconds = duration,
                thumbnailUrl = thumb,
                hdCoverUrl = thumb,
                sourceUrl = "https://music.youtube.com/watch?v=$id"
            )
        }
        return out
    }

    private fun runsText(obj: JSONObject?): String {
        obj ?: return ""
        obj.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
        val runs: JSONArray = obj.optJSONArray("runs") ?: return ""
        return (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }
    }

    private fun parseDuration(text: String): Long {
        val parts = text.trim().split(':').mapNotNull { it.toLongOrNull() }
        return parts.fold(0L) { acc, p -> acc * 60 + p }
    }

    /** Portadas de YouTube Music en 544 px en vez de miniaturas pequeñas. */
    private fun upgrade(url: String): String =
        if (url.contains("googleusercontent.com") || url.contains("ggpht.com")) {
            url.replace(Regex("""=w\d+-h\d+"""), "=w544-h544")
        } else url

    companion object {
        private val VIDEO_ID = Regex("""[a-zA-Z0-9_-]{11}""")
        private const val CLIENT_VERSION = "1.20250310.01.00"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0 Safari/537.36"

        /** El id de video de una URL de YouTube / YouTube Music, o null. */
        fun videoIdOf(url: String): String? =
            Regex("""[?&]v=([a-zA-Z0-9_-]{11})""").find(url)?.groupValues?.get(1)
                ?: Regex("""youtu\.be/([a-zA-Z0-9_-]{11})""").find(url)?.groupValues?.get(1)
    }
}
