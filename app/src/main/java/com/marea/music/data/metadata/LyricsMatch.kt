package com.marea.music.data.metadata

/**
 * ¿La letra encontrada es de esta canción? Las búsquedas aproximadas (KuGou, búsqueda de LRCLIB)
 * a veces devuelven otra canción con duración parecida; se exige que título y artista coincidan.
 */
object LyricsMatch {

    private val brackets = Regex("""[\(\[\{][^\)\]\}]*[\)\]\}]""")
    private val feat = Regex("""\s+(feat\.?|ft\.?|con|with|x|&|y)\s+.*$""", RegexOption.IGNORE_CASE)

    private fun cleanTitle(t: String): String =
        TitleCleaner.normalizeForMatching(t.replace(brackets, " ").replace(Regex("""\s+-\s+.*$"""), " "))

    private fun cleanArtist(a: String): String =
        TitleCleaner.normalizeForMatching(TitleCleaner.extractPrimaryArtist(a).replace(feat, ""))

    private fun tokens(s: String): Set<String> = s.split(' ').filter { it.length > 1 }.toSet()

    /** Mismo título: igual, uno contiene al otro, o comparten casi todas las palabras. */
    fun sameTitle(found: String, wanted: String): Boolean {
        val a = cleanTitle(found)
        val b = cleanTitle(wanted)
        if (a.isBlank() || b.isBlank()) return false
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        if (shorter.length >= 4 && longer.contains(shorter)) return true
        val ta = tokens(a)
        val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return false
        val common = ta.intersect(tb).size.toFloat()
        return common / maxOf(ta.size, tb.size) >= 0.7f
    }

    /** Mismo artista (principal), o el buscado aparece entre los artistas encontrados. */
    fun sameArtist(found: String, wanted: String): Boolean {
        val a = cleanArtist(found)
        val b = cleanArtist(wanted)
        if (a.isBlank() || b.isBlank()) return true // sin datos de artista no se descarta
        if (a == b || a.contains(b) || b.contains(a)) return true
        return TitleCleaner.normalizeForMatching(found).contains(b)
    }

    fun matches(foundTitle: String, foundArtist: String, wantedTitle: String, wantedArtist: String): Boolean =
        sameTitle(foundTitle, wantedTitle) && sameArtist(foundArtist, wantedArtist)
}
