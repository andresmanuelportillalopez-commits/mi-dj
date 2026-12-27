package com.midj.core

data class DecadeResult(
    val year: Int?,
    /** Década calculada desde DATE (p. ej. 1980). Puede existir aunque esté "Por revisar". */
    val decade: Int?,
    /** true si la década se considera confirmada (DATE válido y sin indicios de reedición). */
    val confirmed: Boolean,
    /** Motivo legible por el que va a "Por revisar", o null. */
    val reviewReason: String?,
)

/** Regla 3: década por canción según DATE; reediciones y recopilaciones → "Por revisar". */
object DecadeRules {

    private val yearRegex = Regex("""^\s*(\d{4})""")

    /** Indicios de reedición: se buscan en álbum y en título ("Canción - Remastered 2011"). */
    private val reissueWords = listOf(
        "remaster", "remastered", "remasterizado", "remasterizada", "remasterizacion",
        "reedicion", "re-edicion", "reissue", "deluxe", "aniversario", "anniversary",
        "expanded", "edicion especial", "special edition",
    )

    /** Indicios de recopilación: solo en el nombre del álbum. */
    private val compilationWords = listOf(
        "grandes exitos", "greatest hits", "best of", "the best", "lo mejor de", "exitos de",
        "recopilacion", "recopilatorio", "compilation", "coleccion", "collection", "antologia",
        "anthology", "the essential", "lo esencial", "20 exitos", "15 exitos", "30 exitos",
        "super exitos", "hits", "exitos",
    )
    private val variousArtists = setOf(
        "various artists", "varios artistas", "various", "va", "v.a.", "varios", "artistas varios",
    )

    fun parseYear(date: String?): Int? {
        if (date.isNullOrBlank()) return null
        val y = yearRegex.find(date)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return if (y in 1900..2100) y else null
    }

    fun evaluate(date: String?, album: String?, title: String?, albumArtist: String?): DecadeResult {
        val year = parseYear(date)
        val decade = year?.let { it / 10 * 10 }
        if (year == null) {
            return DecadeResult(null, null, false, "Sin fecha (DATE) válida")
        }
        val va = albumArtist?.let { TextNorm.normalize(it) in variousArtists } == true
        if (va) return DecadeResult(year, decade, false, "Parece recopilación (varios artistas)")

        val albumN = album?.let(TextNorm::normalize) ?: ""
        val both = listOfNotNull(album, title).joinToString(" | ").let(TextNorm::normalize)
        val reissue = reissueWords.firstOrNull { containsWord(both, it) }
        if (reissue != null) {
            return DecadeResult(year, decade, false, "Parece reedición («$reissue»)")
        }
        val comp = compilationWords.firstOrNull { containsWord(albumN, it) }
        if (comp != null) {
            return DecadeResult(year, decade, false, "Parece recopilación («$comp»)")
        }
        return DecadeResult(year, decade, true, null)
    }

    private fun containsWord(text: String, word: String): Boolean {
        val r = Regex("""(^|[^\p{L}\p{N}])""" + Regex.escape(word) + """($|[^\p{L}\p{N}])""")
        return r.containsMatchIn(text)
    }
}
