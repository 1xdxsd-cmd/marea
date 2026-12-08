package com.marea.music.data.metadata

import com.marea.music.domain.model.LyricsResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Busca la letra en varias fuentes abiertas, de la más precisa a la más sencilla:
 *
 * 1. BetterLyrics (TTML con tiempo por palabra).
 * 2. LRCLIB (https://lrclib.net): búsqueda exacta y, si falla, búsquedas aproximadas por duración.
 * 3. lyrics.ovh: solo texto, sin tiempos.
 *
 * Las dos primeras se piden al mismo tiempo. Cada letra encontrada se guarda en el teléfono por
 * artista + título y también por el id de la canción, así que se ve sin internet aunque el nombre
 * cambie después de descargarla.
 *
 * Orden de fuentes inspirado en Square (https://github.com/Lelonio/Square), GPL-3.0.
 */
class LyricsRepository(
    httpClient: OkHttpClient,
    private val cacheDir: File
) {
    private val http = httpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()
    private val kuGou = KuGouLyrics(http)

    suspend fun fetchLyrics(
        artist: String,
        title: String,
        durationSeconds: Long = 0L,
        trackIds: List<String> = emptyList()
    ): LyricsResult? = withContext(Dispatchers.IO) {
        val (cleanArtist, cleanTrack) = TitleCleaner.extractArtistAndTrack(title, artist)
        // La duración es parte de la llave: otra versión (más larga, en vivo) tiene otros tiempos.
        val keyFile = cacheFileFor(cleanArtist, cleanTrack + if (durationSeconds > 0) "#${durationSeconds / 5}" else "")
        val idFiles = trackIds.filter { it.isNotBlank() }.distinct().map { idCacheFile(it) }

        (idFiles + keyFile).firstNotNullOfOrNull { readCache(it) }?.let { cached ->
            idFiles.forEach { if (!it.exists()) writeCache(it, cached) }
            if (!keyFile.exists()) writeCache(keyFile, cached)
            return@withContext cached
        }

        val result = fetchOnline(cleanArtist, cleanTrack, durationSeconds)
        if (result != null && result.hasLyrics()) {
            writeCache(keyFile, result)
            idFiles.forEach { writeCache(it, result) }
        }
        result
    }

    private suspend fun fetchOnline(artist: String, track: String, durationSeconds: Long): LyricsResult? =
        coroutineScope {
            val wordTimed = async { runCatching { betterLyrics(artist, track, durationSeconds) }.getOrNull() }
            val exactJob = async { lrclibExact(artist, track, durationSeconds) }
            val kuGouJob = async { runCatching { kuGou.lyrics(track, primaryArtist(artist), durationSeconds) }.getOrNull() }
            // Las búsquedas de respaldo arrancan ya, en paralelo, para no sumar esperas.
            // Fuera del scope: si ya hay letra no hay que esperar a que termine.
            val searchJob = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).async {
                search("track_name=${enc(track)}&artist_name=${enc(artist)}", durationSeconds, artist, track)
                    ?: search("q=${enc("$artist $track")}", durationSeconds, artist, track)
            }

            val timed = wordTimed.await()
            val exact = exactJob.await()
            val kuGouLrc = kuGouJob.await()
            // Con palabras marcadas gana BetterLyrics, luego KuGou (misma duración ±4 s);
            // si no, la letra sincronizada de LRCLIB.
            if (timed != null && timed.timedLines?.any { it.words.isNotEmpty() } == true) {
                return@coroutineScope timed.copy(plainLyrics = exact?.plainLyrics)
            }
            if (kuGouLrc != null) {
                return@coroutineScope LyricsResult(
                    plainLyrics = exact?.plainLyrics,
                    syncedLyrics = kuGouLrc,
                    source = "KuGou"
                )
            }
            if (exact?.syncedLyrics != null) {
                searchJob.cancel()
                return@coroutineScope exact
            }
            if (timed != null) {
                searchJob.cancel()
                return@coroutineScope timed.copy(plainLyrics = exact?.plainLyrics)
            }

            val searched = searchJob.await()
            if (searched?.syncedLyrics != null) return@coroutineScope searched
            exact ?: searched ?: runCatching { lyricsOvh(artist, track) }.getOrNull()
        }

    private fun betterLyrics(artist: String, track: String, durationSeconds: Long): LyricsResult? {
        val url = buildString {
            append("https://lyrics-api.boidu.dev/getLyrics?s=").append(enc(track))
            append("&a=").append(enc(primaryArtist(artist)))
            if (durationSeconds > 0) append("&d=").append(durationSeconds)
        }
        val body = get(url) ?: return null
        val ttml = runCatching { JSONObject(body).optString("ttml") }.getOrNull()
            ?.takeIf { it.startsWith("<") } ?: return null
        val lines = TtmlParser.parse(ttml) ?: return null
        // BetterLyrics busca por nombre: si sus tiempos no cuadran con la duración real, es otra
        // canción (o una versión distinta) y se descarta.
        if (durationSeconds > 0) {
            val lastSung = lines.lastOrNull { it.text.isNotBlank() }?.timeMs ?: return null
            val durationMs = durationSeconds * 1000L
            if (lastSung > durationMs + 5_000L || lastSung < durationMs / 2) return null
        }
        return LyricsResult(
            plainLyrics = null,
            syncedLyrics = null,
            timedLines = lines,
            source = "BetterLyrics",
            rawTtml = ttml
        )
    }

    private fun lrclibExact(artist: String, track: String, durationSeconds: Long): LyricsResult? = runCatching {
        val durationParam = if (durationSeconds > 0) "&duration=$durationSeconds" else ""
        val body = get("https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(track)}$durationParam")
            ?: return@runCatching null
        JSONObject(body).toLyrics()?.takeIf { it.hasLyrics() }
    }.getOrNull()

    /** Si no hay coincidencia exacta, busca y se queda con la más parecida en duración. */
    private fun search(query: String, durationSeconds: Long, artist: String, track: String): LyricsResult? = runCatching {
        val body = get("https://lrclib.net/api/search?$query") ?: return@runCatching null
        val arr = JSONArray(body)
        val candidates = (0 until minOf(arr.length(), 15)).map { arr.getJSONObject(it) }
            .filter { it.optString("plainLyrics").isNotBlank() || it.optString("syncedLyrics").isNotBlank() }
            .filter { durationSeconds <= 0 || abs(it.optDouble("duration", 0.0) - durationSeconds) <= 8 }
            // Que sea esta canción: mismo título y artista, no solo duración parecida.
            .filter { LyricsMatch.matches(it.optString("trackName"), it.optString("artistName"), track, artist) }
        val best = candidates.firstOrNull { it.optString("syncedLyrics").isNotBlank() } ?: candidates.firstOrNull()
        best?.toLyrics()
    }.getOrNull()

    private fun lyricsOvh(artist: String, track: String): LyricsResult? {
        val body = get("https://api.lyrics.ovh/v1/${enc(primaryArtist(artist))}/${enc(track)}") ?: return null
        val text = runCatching { JSONObject(body).optString("lyrics") }.getOrNull()
            ?.replace("\r\n", "\n")
            ?.trim()
            ?.takeIf { it.isNotBlank() } ?: return null
        return LyricsResult(plainLyrics = text, syncedLyrics = null, source = "lyrics.ovh")
    }

    private fun get(url: String): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Marea/1.0 (Android)")
            .header("Accept", "application/json")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun JSONObject.toLyrics(): LyricsResult = LyricsResult(
        plainLyrics = optString("plainLyrics", "").takeIf { it.isNotBlank() && it != "null" },
        syncedLyrics = optString("syncedLyrics", "").takeIf { it.isNotBlank() && it != "null" },
        source = "LRCLIB"
    )

    private fun LyricsResult.hasLyrics() = plainLyrics != null || syncedLyrics != null || timedLines != null

    private fun primaryArtist(artist: String): String =
        artist.split(",", "&", " feat.", " ft.", " x ", " y ", " Feat.", " Ft.")
            .first()
            .trim()
            .ifBlank { artist }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---------- Caché en el teléfono ----------

    private fun cacheFileFor(artist: String, track: String): File {
        val key = TitleCleaner.normalizeForMatching(artist) + "|" + TitleCleaner.normalizeForMatching(track)
        // "v2_": las letras guardadas antes de validar título y artista ya no se usan.
        return File(cacheDir, "v2_" + sha1(key) + ".json")
    }

    private fun idCacheFile(trackId: String): File = File(cacheDir, "v2_id_" + sha1(trackId) + ".json")

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun readCache(file: File): LyricsResult? = runCatching {
        if (!file.exists()) return@runCatching null
        val json = JSONObject(file.readText())
        val ttml = json.optString("ttml", "").ifBlank { null }
        LyricsResult(
            plainLyrics = json.optString("plain", "").ifBlank { null },
            syncedLyrics = json.optString("synced", "").ifBlank { null },
            timedLines = ttml?.let { TtmlParser.parse(it) },
            source = json.optString("source", "").ifBlank { null },
            rawTtml = ttml
        ).takeIf { it.hasLyrics() }
    }.getOrNull()

    private fun writeCache(file: File, result: LyricsResult) {
        runCatching {
            file.parentFile?.mkdirs()
            val json = JSONObject()
                .put("plain", result.plainLyrics.orEmpty())
                .put("synced", result.syncedLyrics.orEmpty())
                .put("ttml", result.rawTtml.orEmpty())
                .put("source", result.source.orEmpty())
            file.writeText(json.toString())
        }
    }
}
