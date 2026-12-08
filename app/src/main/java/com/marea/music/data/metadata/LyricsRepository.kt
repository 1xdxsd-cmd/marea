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
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Busca la letra en varias fuentes abiertas, de la más precisa a la más sencilla:
 *
 * 1. BetterLyrics (TTML con tiempo por palabra).
 * 2. LRCLIB (https://lrclib.net): búsqueda exacta y, si falla, búsqueda aproximada por duración.
 * 3. lyrics.ovh: solo texto, sin tiempos.
 *
 * Las dos primeras se piden al mismo tiempo para no tardar más que antes.
 * Orden de fuentes inspirado en Square (https://github.com/Lelonio/Square), GPL-3.0.
 */
class LyricsRepository(
    httpClient: OkHttpClient
) {
    private val http = httpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun fetchLyrics(artist: String, title: String, durationSeconds: Long): LyricsResult? =
        withContext(Dispatchers.IO) {
            val (cleanArtist, cleanTrack) = TitleCleaner.extractArtistAndTrack(title, artist)
            coroutineScope {
                val wordTimed = async { runCatching { betterLyrics(cleanArtist, cleanTrack, durationSeconds) }.getOrNull() }
                val lrclib = async { runCatching { lrclibExact(cleanArtist, cleanTrack, durationSeconds) }.getOrNull() }

                val timed = wordTimed.await()
                val exact = lrclib.await()
                // Con palabras marcadas gana BetterLyrics; si no, la letra sincronizada de LRCLIB.
                if (timed != null && timed.timedLines?.any { it.words.isNotEmpty() } == true) {
                    return@coroutineScope timed.copy(plainLyrics = exact?.plainLyrics)
                }
                if (exact?.syncedLyrics != null) return@coroutineScope exact
                if (timed != null) return@coroutineScope timed.copy(plainLyrics = exact?.plainLyrics)

                val searched = runCatching { lrclibSearch(cleanArtist, cleanTrack, durationSeconds) }.getOrNull()
                if (searched?.syncedLyrics != null) return@coroutineScope searched
                exact ?: searched ?: runCatching { lyricsOvh(cleanArtist, cleanTrack) }.getOrNull()
            }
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
        return LyricsResult(plainLyrics = null, syncedLyrics = null, timedLines = lines, source = "BetterLyrics")
    }

    private fun lrclibExact(artist: String, track: String, durationSeconds: Long): LyricsResult? {
        val durationParam = if (durationSeconds > 0) "&duration=$durationSeconds" else ""
        val body = get("https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(track)}$durationParam")
            ?: return null
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return null
        return lrclibResult(json)
    }

    /** Búsqueda aproximada: entre los resultados elige el que más se parezca en duración. */
    private fun lrclibSearch(artist: String, track: String, durationSeconds: Long): LyricsResult? {
        val body = get("https://lrclib.net/api/search?q=${enc("$track $artist".trim())}") ?: return null
        val array = runCatching { JSONArray(body) }.getOrNull() ?: return null
        var bestSynced: JSONObject? = null
        var bestPlain: JSONObject? = null
        var minDiff = Double.MAX_VALUE
        for (i in 0 until array.length().coerceAtMost(10)) {
            val item = array.optJSONObject(i) ?: continue
            val hasSynced = item.optString("syncedLyrics").isNotBlank()
            val hasPlain = item.optString("plainLyrics").isNotBlank()
            if (!hasSynced && !hasPlain) continue
            val itemDuration = item.optDouble("duration", 0.0)
            val diff = if (durationSeconds > 0 && itemDuration > 0) abs(itemDuration - durationSeconds) else 0.0
            if (hasSynced && diff <= 4.0 && diff < minDiff) {
                minDiff = diff
                bestSynced = item
            } else if (hasPlain && bestPlain == null && diff <= 5.0) {
                bestPlain = item
            }
        }
        return (bestSynced ?: bestPlain)?.let(::lrclibResult)
    }

    private fun lrclibResult(json: JSONObject): LyricsResult? {
        val plain = json.optString("plainLyrics", "").ifBlank { null }
        val synced = json.optString("syncedLyrics", "").ifBlank { null }
        if (plain == null && synced == null) return null
        return LyricsResult(plainLyrics = plain, syncedLyrics = synced, source = "LRCLIB")
    }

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

    private fun primaryArtist(artist: String): String =
        artist.split(",", "&", " feat.", " ft.", " x ", " y ", " Feat.", " Ft.")
            .first()
            .trim()
            .ifBlank { artist }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
