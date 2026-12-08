package com.marea.music.data.metadata

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder

/**
 * Traduce la letra línea por línea al idioma del teléfono. Solo se usa cuando el usuario toca
 * "Traducir". Las líneas se mandan por separado (no unidas) para que la traducción no se desfase
 * de la canción.
 *
 * Adaptado de Square (https://github.com/Lelonio/Square, `backend/lyrics/Translate.kt`), GPL-3.0.
 */
class LyricsTranslator(httpClient: OkHttpClient) {

    private val http = httpClient

    /**
     * Una traducción por línea de [texts] (vacía si la línea ya está en ese idioma), o null si no
     * se pudo traducir nada.
     */
    suspend fun translate(texts: List<String>, target: String): List<String>? = withContext(Dispatchers.IO) {
        val wanted = texts.withIndex().filter { it.value.isNotBlank() }
        if (wanted.isEmpty()) return@withContext null
        val out = arrayOfNulls<String>(texts.size)
        var reached = false
        for (batch in chunked(wanted)) {
            val answers = request(batch.map { it.value }, target) ?: continue
            reached = true
            batch.forEachIndexed { at, line ->
                val answer = answers.getOrNull(at).orEmpty()
                if (answer.isNotBlank() && !answer.equals(line.value, ignoreCase = true)) {
                    out[line.index] = answer
                }
            }
        }
        if (!reached) null else out.map { it.orEmpty() }
    }

    private fun request(texts: List<String>, target: String): List<String>? {
        val url = buildString {
            append("https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=")
            append(enc(target))
            texts.forEach { append("&q=").append(enc(it)) }
        }
        val body = runCatching {
            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Mobile Safari/537.36"
                )
                .build()
            http.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
        }.getOrNull() ?: return null
        val array = runCatching { JSONArray(body) }.getOrNull() ?: return null
        return (0 until array.length()).map { i ->
            // Cada respuesta es ["traducción", "idioma detectado"] o, con una sola línea, un texto.
            array.optJSONArray(i)?.optString(0) ?: array.optString(i)
        }
    }

    private fun chunked(lines: List<IndexedValue<String>>): List<List<IndexedValue<String>>> {
        val batches = mutableListOf<List<IndexedValue<String>>>()
        var batch = mutableListOf<IndexedValue<String>>()
        var length = 0
        for (line in lines) {
            if (batch.isNotEmpty() && length + line.value.length > BATCH_CHARS) {
                batches += batch
                batch = mutableListOf()
                length = 0
            }
            batch += line
            length += line.value.length
        }
        if (batch.isNotEmpty()) batches += batch
        return batches
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private companion object {
        const val BATCH_CHARS = 1_200
    }
}
