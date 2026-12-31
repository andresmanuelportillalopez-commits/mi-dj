package com.midj.core.lyrics

/**
 * Limpiador de título y artista antes de consultar LRCLIB.
 * Elimina ruido común entre paréntesis/corchetes y sufijos tras guion:
 *  (En Vivo), (Remaster), (Official Video), (Radio Edit), [HD], (feat. ...), etc.
 */
object LyricsQueryCleaner {

    private val BRACKET_NOISE_KEYWORDS = listOf(
        "en vivo", "live", "directo", "concierto", "concert",
        "remaster", "remastered", "remasterizado", "remasterizada",
        "official video", "official music video", "video oficial", "videoclip", "music video",
        "official audio", "audio oficial", "official lyric", "lyric video", "lyrics", "letra",
        "radio edit", "single edit", "album version", "single version", "original mix",
        "extended", "club mix", "club edit", "remix", "mix", "edit", "version", "versión",
        "acoustic", "acustico", "acústico", "unplugged", "demo", "instrumental", "karaoke",
        "hd", "hq", "4k", "explicit", "clean", "bonus track", "bonus",
        "deluxe", "anniversary", "mono", "stereo", "soundtrack", "ost",
        "feat.", "feat ", "ft.", "ft ", "featuring", "con ", "with ",
    )

    private val BRACKET_GROUP = Regex("""\s*[\(\[\{]([^\)\]\}]*)[\)\]\}]""")
    private val TRAILING_DASH_NOISE = Regex(
        """\s+[-–—]\s+(?:\d{4}\s+)?(?:remaster(?:ed|izado|izada)?|en\s+vivo|live(?:\s+at\b.*)?|official\s+(?:music\s+)?(?:video|audio|lyric(?:\s+video)?)|video\s+oficial|audio\s+oficial|radio\s+edit|single\s+version|album\s+version|original\s+mix|acoustic|ac[uú]stico|unplugged|bonus\s+track|deluxe.*|mono|stereo)\b.*$""",
        RegexOption.IGNORE_CASE,
    )
    private val INLINE_FEAT = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE = Regex("""\s+""")

    fun cleanTitle(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        var s = trimmed

        // Elimina grupos (...) o [...] cuyo contenido sea ruido (versión, video, remaster, en vivo, feat, año solo)
        s = BRACKET_GROUP.replace(s) { m ->
            val inner = m.groupValues[1].trim().lowercase()
            val isYearOnly = inner.matches(Regex("""^(19|20)\d{2}$"""))
            val isNoise = isYearOnly || BRACKET_NOISE_KEYWORDS.any { kw -> inner.contains(kw) }
            if (isNoise) "" else m.value
        }

        // Elimina sufijos tras guion ("- 2011 Remaster", "- En Vivo", "- Official Video", etc.)
        s = TRAILING_DASH_NOISE.replace(s, "")

        // Elimina "feat. ..." / "ft. ..." sueltos al final del título
        s = INLINE_FEAT.replace(s, "")

        s = s.replace(MULTI_SPACE, " ").trim().trimEnd('-', '–', '—', '/', '|').trim()
        return s.ifEmpty { trimmed }
    }

    fun cleanArtist(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        var s = trimmed

        // Quita "feat. ..." / "ft. ..." del artista para no fallar coincidencias exactas en LRCLIB
        s = BRACKET_GROUP.replace(s) { m ->
            val inner = m.groupValues[1].trim().lowercase()
            if (inner.startsWith("feat") || inner.startsWith("ft.") || inner.startsWith("ft ")) "" else m.value
        }
        s = INLINE_FEAT.replace(s, "")

        // Si hay múltiples artistas separados por ";" o "," usa el artista principal
        if (s.contains(';')) {
            s = s.substringBefore(';')
        } else if (s.contains(',')) {
            val first = s.substringBefore(',').trim()
            if (first.length >= 2) s = first
        }

        s = s.replace(MULTI_SPACE, " ").trim()
        return s.ifEmpty { trimmed }
    }

    fun cleanAlbum(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = cleanTitle(raw)
        return cleaned.takeIf { it.isNotBlank() }
    }
}
