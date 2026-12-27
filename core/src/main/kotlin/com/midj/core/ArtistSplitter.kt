package com.midj.core

enum class ArtistRole { MAIN, FEAT }

data class ArtistCredit(val name: String, val role: ArtistRole)

/**
 * Separación de artistas (regla 9 del plan):
 *  1. Si existe ARTISTS, cada valor es un artista (también se admite "; " dentro de un valor,
 *     que es como algunos etiquetadores guardan varios valores en un solo campo).
 *  2. Si no, se usa ARTIST completo.
 *  3. Solo como respaldo se separa por "feat." / "ft." / "featuring" (en ARTIST o en el título).
 *  4. NUNCA se corta por "&", "x", "y", "con", "," ni "/".
 */
object ArtistSplitter {

    private val featRegex =
        Regex("""\s*[(\[]?\s*\b(?:feat\.?|ft\.?|featuring)\s+""", RegexOption.IGNORE_CASE)
    private val titleFeatRegex =
        Regex("""[(\[]\s*(?:feat\.?|ft\.?|featuring)\s+([^)\]]+)[)\]]""", RegexOption.IGNORE_CASE)

    fun split(artistsTag: List<String>, artistTag: String?, title: String?): List<ArtistCredit> {
        val out = LinkedHashMap<String, ArtistCredit>()
        fun add(raw: String, role: ArtistRole) {
            val name = raw.trim().trim('(', ')', '[', ']').trim()
            if (name.isEmpty()) return
            val key = TextNorm.normalize(name)
            val prev = out[key]
            if (prev == null || (prev.role == ArtistRole.FEAT && role == ArtistRole.MAIN)) {
                out[key] = ArtistCredit(name, role)
            }
        }

        val artists = artistsTag.flatMap { it.split(";") }.map { it.trim() }.filter { it.isNotEmpty() }
        if (artists.isNotEmpty()) {
            artists.forEach { add(it, ArtistRole.MAIN) }
            // Si ARTIST trae un "feat." que no está en ARTISTS, se respeta igualmente como colaborador.
            artistTag?.let { a -> splitFeat(a).second.forEach { add(it, ArtistRole.FEAT) } }
            return out.values.toList()
        }

        if (!artistTag.isNullOrBlank()) {
            val (main, feats) = splitFeat(artistTag)
            add(main, ArtistRole.MAIN)
            feats.forEach { add(it, ArtistRole.FEAT) }
        }
        if (title != null) {
            titleFeatRegex.findAll(title).forEach { add(it.groupValues[1], ArtistRole.FEAT) }
        }
        return out.values.toList()
    }

    /** Devuelve (principal, colaboradores) cortando solo por feat./ft./featuring. */
    private fun splitFeat(s: String): Pair<String, List<String>> {
        val parts = s.split(featRegex)
        if (parts.size == 1) return s.trim() to emptyList()
        return parts.first().trim() to parts.drop(1).map { it.trim().trimEnd(')', ']').trim() }
    }
}
