package com.marea.music.data.metadata

/** Una palabra con su momento exacto (letras palabra por palabra). */
data class LyricWord(val startMs: Long, val endMs: Long, val text: String)

/**
 * Una línea de letra sincronizada: desde [timeMs] se canta [text]. Si la fuente marca cada
 * palabra, vienen en [words]; [translation] se llena al pedir la traducción.
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
    val translation: String? = null
)

/**
 * Lee letras en formato LRC ("[01:23.45] texto") como las que entrega LRCLIB, incluido el LRC
 * mejorado con marcas por palabra ("[00:12.00] <00:12.00>Hola <00:12.40>mundo").
 */
object LrcParser {
    private val TIME_TAG = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val WORD_TAG = Regex("""<(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?>""")

    fun parse(lrc: String?): List<LyricLine> {
        if (lrc.isNullOrBlank()) return emptyList()
        val lines = mutableListOf<LyricLine>()
        for (raw in lrc.lines()) {
            val tags = TIME_TAG.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val body = raw.substring(tags.last().range.last + 1).trim()
            val words = parseWords(body)
            val text = WORD_TAG.replace(body, "").replace(Regex("\\s+"), " ").trim()
            for (tag in tags) {
                val start = toMs(tag.groupValues[1], tag.groupValues[2], tag.groupValues[3])
                lines.add(LyricLine(start, text, words))
            }
        }
        return lines.sortedBy { it.timeMs }
    }

    /** Palabras del LRC mejorado; vacío si la línea no trae marcas por palabra. */
    private fun parseWords(body: String): List<LyricWord> {
        val marks = WORD_TAG.findAll(body).toList()
        if (marks.isEmpty()) return emptyList()
        val words = mutableListOf<LyricWord>()
        marks.forEachIndexed { i, mark ->
            val start = toMs(mark.groupValues[1], mark.groupValues[2], mark.groupValues[3])
            val textEnd = marks.getOrNull(i + 1)?.range?.first ?: body.length
            val piece = body.substring(mark.range.last + 1, textEnd).trim()
            if (piece.isEmpty()) return@forEachIndexed
            val next = marks.getOrNull(i + 1)
            val end = next?.let { toMs(it.groupValues[1], it.groupValues[2], it.groupValues[3]) } ?: (start + 400L)
            words += LyricWord(start, end.coerceAtLeast(start), piece)
        }
        return words
    }

    private fun toMs(min: String, sec: String, fraction: String): Long {
        val ms = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.take(3).toLong()
        }
        return min.toLong() * 60_000 + sec.toLong() * 1_000 + ms
    }

    /** Índice de la línea que suena en [positionMs], o -1 antes de la primera. */
    fun activeIndex(lines: List<LyricLine>, positionMs: Long): Int {
        var lo = 0
        var hi = lines.lastIndex
        var found = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                found = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return found
    }

    /**
     * Palabras con su momento para la línea [index]. Si la fuente no las marca, se reparte el
     * tiempo hasta la línea siguiente según el largo de cada palabra: así toda letra sincronizada
     * se ilumina palabra por palabra.
     */
    fun wordsFor(lines: List<LyricLine>, index: Int): List<LyricWord> {
        val line = lines.getOrNull(index) ?: return emptyList()
        if (line.words.isNotEmpty()) return line.words
        val pieces = line.text.split(' ').filter { it.isNotBlank() }
        if (pieces.isEmpty()) return emptyList()
        val next = lines.getOrNull(index + 1)?.timeMs ?: (line.timeMs + 5_000L)
        val span = ((next - line.timeMs) * 0.85f).coerceIn(600f, 8_000f)
        val totalChars = pieces.sumOf { it.length + 1 }.toFloat()
        var cursor = line.timeMs.toFloat()
        return pieces.map { piece ->
            val dur = span * (piece.length + 1) / totalChars
            val word = LyricWord(cursor.toLong(), (cursor + dur).toLong(), piece)
            cursor += dur
            word
        }
    }

    /**
     * Cuánto de la línea [index] ya se cantó (0..1) en [positionMs]. Con marcas por palabra es
     * exacto; si no, se reparte el tiempo hasta la línea siguiente según el largo de cada palabra.
     */
    fun lineProgress(lines: List<LyricLine>, index: Int, positionMs: Long): Float {
        val line = lines.getOrNull(index) ?: return 0f
        if (line.text.isBlank()) return 0f
        if (line.words.isNotEmpty()) {
            val totalChars = line.words.sumOf { it.text.length + 1 }.coerceAtLeast(1)
            var sung = 0f
            for (w in line.words) {
                val len = w.text.length + 1
                when {
                    positionMs >= w.endMs -> sung += len
                    positionMs > w.startMs -> {
                        val span = (w.endMs - w.startMs).coerceAtLeast(1L)
                        sung += len * ((positionMs - w.startMs).toFloat() / span)
                    }
                }
            }
            return (sung / totalChars).coerceIn(0f, 1f)
        }
        val next = lines.getOrNull(index + 1)?.timeMs ?: (line.timeMs + 5_000L)
        // Se canta un poco antes de que empiece la siguiente: el barrido termina al 85 %.
        val span = ((next - line.timeMs) * 0.85f).coerceIn(600f, 8_000f)
        return ((positionMs - line.timeMs) / span).coerceIn(0f, 1f)
    }
}
