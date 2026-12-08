package com.marea.music.data.metadata

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/**
 * Lee letras en TTML, el formato con tiempos por palabra que usan las letras "en vivo" de las apps
 * grandes. Cada `<p>` es una línea con `begin`/`end`, y sus `<span>` son las palabras.
 *
 * Adaptado de Square (https://github.com/Lelonio/Square, `backend/lyrics/Ttml.kt`), GPL-3.0.
 */
object TtmlParser {

    /** null si no es TTML o no trae líneas con tiempo. */
    fun parse(raw: String): List<LyricLine>? {
        val lines = runCatching { read(raw) }.getOrNull() ?: return null
        if (lines.isEmpty() || lines.any { it.startMs == null }) return null
        return withGaps(lines)
    }

    private class Line(val startMs: Long?, val endMs: Long?, val text: String, val words: List<LyricWord>)

    private fun read(raw: String): List<Line> {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(StringReader(raw))
        val lines = mutableListOf<Line>()
        var inBody = false
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "body" -> inBody = true
                    "p" -> if (inBody) lines += readLine(parser)
                }
                XmlPullParser.END_TAG -> if (parser.name == "body") inBody = false
            }
        }
        return lines
    }

    private fun readLine(parser: XmlPullParser): Line {
        val startMs = time(parser.getAttributeValue(null, "begin"))
        val endMs = time(parser.getAttributeValue(null, "end"))
        val text = StringBuilder()
        val words = mutableListOf<LyricWord>()
        var firstSpanMs: Long? = null
        var wordStart: Long? = null
        var wordEnd: Long? = null
        var depth = 1
        while (depth > 0) {
            when (parser.next()) {
                XmlPullParser.START_TAG -> {
                    depth++
                    val begin = time(parser.getAttributeValue(null, "begin"))
                    if (firstSpanMs == null) firstSpanMs = begin
                    if (parser.name == "span") {
                        wordStart = begin
                        wordEnd = time(parser.getAttributeValue(null, "end"))
                    }
                    if (parser.name == "br") text.append(' ')
                }
                XmlPullParser.END_TAG -> {
                    depth--
                    if (parser.name == "span") {
                        wordStart = null
                        wordEnd = null
                    }
                }
                XmlPullParser.TEXT -> {
                    val piece = parser.text.orEmpty()
                    text.append(piece)
                    val start = wordStart
                    if (start != null && piece.isNotBlank()) {
                        words += LyricWord(start, wordEnd ?: (start + WORD_MS), piece.trim())
                    }
                }
                XmlPullParser.END_DOCUMENT -> depth = 0
            }
        }
        return Line(
            startMs = startMs ?: firstSpanMs,
            endMs = endMs,
            text = WHITESPACE.replace(text, " ").trim(),
            words = words
        )
    }

    /** Agrega una línea vacía en los silencios largos para que la última línea no se quede encendida. */
    private fun withGaps(lines: List<Line>): List<LyricLine> {
        val out = mutableListOf<LyricLine>()
        lines.forEachIndexed { index, line ->
            out += LyricLine(timeMs = line.startMs ?: 0L, text = line.text, words = line.words)
            val endMs = line.endMs ?: return@forEachIndexed
            val nextMs = lines.getOrNull(index + 1)?.startMs
            if (nextMs == null || nextMs - endMs >= GAP_MS) {
                out += LyricLine(timeMs = endMs, text = "")
            }
        }
        return out
    }

    private fun time(value: String?): Long? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) return null
        CLOCK.matchEntire(text)?.let { match ->
            val (hours, minutes, seconds) = match.destructured
            return hours.ifEmpty { "0" }.toLong() * 3_600_000 +
                minutes.toLong() * 60_000 +
                Math.round(seconds.toDouble() * 1_000)
        }
        OFFSET.matchEntire(text)?.let { match ->
            val (amount, unit) = match.destructured
            val millis = when (unit) {
                "h" -> 3_600_000.0
                "m" -> 60_000.0
                "s", "" -> 1_000.0
                "ms" -> 1.0
                else -> return null
            }
            return Math.round(amount.toDouble() * millis)
        }
        return null
    }

    private const val WORD_MS = 300L
    private const val GAP_MS = 3_000L
    private val CLOCK = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{1,2}(?:\\.\\d+)?)")
    private val OFFSET = Regex("(\\d+(?:\\.\\d+)?)(ms|h|m|s)?")
    private val WHITESPACE = Regex("\\s+")
}
