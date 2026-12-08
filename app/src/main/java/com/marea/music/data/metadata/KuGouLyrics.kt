package com.marea.music.data.metadata

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.abs

/**
 * Letras con tiempo por palabra de KuGou (formato KRC). Solo se acepta una grabación de duración
 * casi igual (±4 s) a la que suena, para que no se desfase. Se devuelve como LRC mejorado
 * ("[mm:ss.xx]<mm:ss.xx>palabra …"), así se guarda en el teléfono como cualquier otra letra.
 *
 * Adaptado de Square (https://github.com/Lelonio/Square, `backend/lyrics/KuGou.kt`), GPL-3.0.
 */
class KuGouLyrics(private val http: OkHttpClient) {

    /** LRC mejorado o null. Necesita la duración para no elegir otra versión. */
    fun lyrics(title: String, artist: String, durationSeconds: Long): String? {
        if (title.isBlank() || durationSeconds <= 0) return null
        val durationMs = durationSeconds * 1000L
        val (id, key) = search(title, artist, durationMs) ?: return null
        val krc = download(id, key) ?: return null
        return toEnhancedLrc(parse(krc, title))
    }

    private fun search(title: String, artist: String, durationMs: Long): Pair<String, String>? {
        val url = "$SEARCH_URL?ver=1&man=yes&client=pc&hash=&keyword=${enc("$artist - $title")}&duration=$durationMs"
        val body = get(url) ?: return null
        val candidates = runCatching { JSONObject(body).optJSONArray("candidates") }.getOrNull() ?: return null
        val best = (0 until candidates.length())
            .mapNotNull { candidates.optJSONObject(it) }
            .filter { it.optString("id").isNotEmpty() && it.optString("accesskey").isNotEmpty() }
            .filter { abs(it.optLong("duration") - durationMs) <= MAX_DRIFT_MS }
            // Que sea esta canción y no otra de la misma duración.
            .filter { LyricsMatch.matches(it.optString("song"), it.optString("singer"), title, artist) }
            .minByOrNull { abs(it.optLong("duration") - durationMs) }
            ?: return null
        return best.optString("id") to best.optString("accesskey")
    }

    private fun download(id: String, key: String): String? {
        val body = get("$DOWNLOAD_URL?ver=1&client=pc&fmt=krc&charset=utf8&id=${enc(id)}&accesskey=${enc(key)}")
            ?: return null
        val content = runCatching { JSONObject(body).optString("content") }.getOrNull()
            ?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { decrypt(android.util.Base64.decode(content, android.util.Base64.DEFAULT)) }.getOrNull()
    }

    private fun decrypt(raw: ByteArray): String? {
        if (raw.size <= 4 || String(raw, 0, 4, Charsets.US_ASCII) != "krc1") return null
        val body = ByteArray(raw.size - 4) { i -> (raw[i + 4].toInt() xor KEY[i % KEY.size]).toByte() }
        val inflater = java.util.zip.Inflater()
        inflater.setInput(body)
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val n = inflater.inflate(buffer)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buffer, 0, n)
        }
        inflater.end()
        return out.toString("UTF-8")
    }

    /** Líneas con sus palabras, sin los créditos del principio ("Lyrics by:", "作词："). */
    private fun parse(krc: String, title: String): List<LyricLine> {
        val lines = krc.lineSequence().mapNotNull { line ->
            val head = LINE.find(line) ?: return@mapNotNull null
            val start = head.groupValues[1].toLong()
            val pieces = WORD.findAll(line.substring(head.range.last + 1)).toList()
            val text = pieces.joinToString("") { it.groupValues[3] }.trim()
            val words = pieces.mapNotNull { word ->
                val offset = word.groupValues[1].toLong()
                val length = word.groupValues[2].toLong()
                word.groupValues[3].trim().takeIf { it.isNotEmpty() }
                    ?.let { LyricWord(start + offset, start + offset + length, it) }
            }
            if (text.isEmpty()) null else LyricLine(timeMs = start, text = text, words = words)
        }.toList()
        val firstSung = lines.indexOfFirst { line ->
            val text = line.text
            !(text.contains('：') || text.contains(':') ||
                text.startsWith(title, ignoreCase = true) && text.contains(" - "))
        }
        return if (firstSung < 0) emptyList() else lines.drop(firstSung)
    }

    private fun toEnhancedLrc(lines: List<LyricLine>): String? {
        if (lines.isEmpty()) return null
        return lines.joinToString("\n") { line ->
            val words = if (line.words.isEmpty()) line.text
            else line.words.joinToString(" ") { "<${stamp(it.startMs)}>${it.text}" }
            "[${stamp(line.timeMs)}]$words"
        }
    }

    private fun stamp(ms: Long): String {
        val m = ms / 60_000
        val s = (ms % 60_000) / 1000
        val cs = (ms % 1000) / 10
        return "%02d:%02d.%02d".format(m, s, cs)
    }

    private fun get(url: String): String? = runCatching {
        val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else response.body?.string()?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private companion object {
        val LINE = Regex("""^\[(\d+),(\d+)]""")
        val WORD = Regex("""<(\d+),(\d+),\d+>([^<]*)""")
        val KEY = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        const val MAX_DRIFT_MS = 4_000L
        const val SEARCH_URL = "https://lyrics.kugou.com/search"
        const val DOWNLOAD_URL = "https://lyrics.kugou.com/download"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
    }
}
