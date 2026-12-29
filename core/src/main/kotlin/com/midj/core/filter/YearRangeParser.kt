package com.midj.core.filter

/**
 * Parser de años tipo impresora (v1.1):
 *  - Año exacto:     `1994`
 *  - Rango continuo: `1990-1998`
 *  - Combinaciones:  `1985; 1990-1995; 2002` (acepta `;` o `,`, espacios y guion `–`)
 * Valida en vivo y reporta un mensaje claro si algún token está mal escrito.
 */
data class YearRangeResult(
    val ranges: List<IntRange> = emptyList(),
    val error: String? = null,
) {
    val isEmpty: Boolean get() = ranges.isEmpty() && error == null
    val isValid: Boolean get() = error == null

    fun matches(year: Int?): Boolean {
        if (ranges.isEmpty()) return true
        if (year == null) return false
        return ranges.any { year in it }
    }
}

object YearRangeParser {
    const val MIN_VALID_YEAR = 1900
    const val MAX_VALID_YEAR = 2100

    private val dashRegex = Regex("""[–—]""")
    private val exactYearRegex = Regex("""^\d{4}$""")
    private val rangeRegex = Regex("""^(\d{4})\s*-\s*(\d{4})$""")

    fun parse(expression: String): YearRangeResult {
        val clean = expression.trim()
        if (clean.isEmpty()) return YearRangeResult()

        val normalized = clean.replace(dashRegex, "-")
        val rawTokens = normalized.split(';', ',')
        val out = ArrayList<IntRange>()

        for (raw in rawTokens) {
            val tok = raw.trim()
            if (tok.isEmpty()) continue

            when {
                exactYearRegex.matches(tok) -> {
                    val y = tok.toInt()
                    if (y !in MIN_VALID_YEAR..MAX_VALID_YEAR) {
                        return YearRangeResult(error = "Año fuera de rango ($MIN_VALID_YEAR–$MAX_VALID_YEAR): «$tok»")
                    }
                    out += y..y
                }
                rangeRegex.matches(tok) -> {
                    val m = rangeRegex.matchEntire(tok)!!
                    val start = m.groupValues[1].toInt()
                    val end = m.groupValues[2].toInt()
                    if (start !in MIN_VALID_YEAR..MAX_VALID_YEAR || end !in MIN_VALID_YEAR..MAX_VALID_YEAR) {
                        return YearRangeResult(error = "Año fuera de rango ($MIN_VALID_YEAR–$MAX_VALID_YEAR): «$tok»")
                    }
                    if (start > end) {
                        return YearRangeResult(error = "Rango invertido («$start-$end»): pon primero el año menor.")
                    }
                    out += start..end
                }
                else -> {
                    return YearRangeResult(error = "Formato no válido: «$tok». Usa ej. 1994 o 1990-1998.")
                }
            }
        }

        if (out.isEmpty()) return YearRangeResult()
        // Fusionar rangos solapados o contiguos para evaluaciones rápidas y limpias
        val sorted = out.sortedWith(compareBy<IntRange> { it.first }.thenBy { it.last })
        val merged = ArrayList<IntRange>(sorted.size)
        for (r in sorted) {
            val last = merged.lastOrNull()
            if (last != null && r.first <= last.last + 1) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, r.last)
            } else {
                merged += r
            }
        }
        return YearRangeResult(ranges = merged, error = null)
    }

    fun formatRange(startYear: Int, endYear: Int): String {
        val lo = minOf(startYear, endYear)
        val hi = maxOf(startYear, endYear)
        return if (lo == hi) "$lo" else "$lo-$hi"
    }
}
