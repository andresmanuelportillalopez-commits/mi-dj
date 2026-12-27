package com.midj.core.filter

import com.midj.core.Taxonomy
import com.midj.core.TextNorm
import com.midj.core.classify.Countries

/**
 * Intérprete de órdenes en español 100 % sin conexión (reglas deterministas).
 * Ejemplos soportados:
 *  - "cumbia" → genre=cumbia (incluye todos sus subgéneros)
 *  - "cumbia peruana" → genre=cumbia, country=PE
 *  - "chicha" → subgenre=chicha (solo ese subgénero)
 *  - "salsa sin Marc Anthony" → genre=salsa, excludeArtists={"marc anthony"}
 *  - "rock en inglés de los 80" → genre=rock, language=en, decade=1980
 *  - "cumbia por revisar" / "salsa de Colombia sin reguetón"
 */
object CommandParser {

    private data class PhraseTarget(
        val phrase: String,
        val genreId: String?,
        val subgenreId: String?,
        val countryCode: String? = null,
    )

    private val leadingVerbs = Regex(
        """^(?:ponme|pon|reproduce|reproducir|quiero escuchar|quiero|escuchar|toca|musica de|musica|canciones de|canciones|lista de|lista|filtrar por|filtrar)\s+"""
    )

    /** Frases de taxonomía ordenadas de mayor a menor longitud para priorizar coincidencias exactas. */
    private val taxonomyPhrases: List<PhraseTarget> by lazy {
        val list = ArrayList<PhraseTarget>()
        // Caso especial: "chicha peruana" debe filtrar subgénero chicha Y país PE.
        list += PhraseTarget("chicha peruana", null, "chicha", "PE")

        for (g in Taxonomy.genres) {
            for (s in g.subgenres) {
                val aliases = (listOf(s.name, s.id.replace('_', ' ')) + s.aliases)
                    .map(TextNorm::normalize).distinct()
                for (a in aliases) {
                    if (a == "chicha peruana") continue
                    list += PhraseTarget(a, null, s.id)
                }
            }
            val gAliases = (listOf(g.name, g.id.replace('_', ' ')) + g.aliases)
                .map(TextNorm::normalize).distinct()
            for (a in gAliases) {
                // Evitar que alias muy cortos o ambiguos como "son" capturen palabras sueltas si hay algo mejor
                list += PhraseTarget(a, g.id, null)
            }
        }
        list.distinctBy { it.phrase }.sortedByDescending { it.phrase.length }
    }

    /** Países (nombres multi-palabra + simples + gentilicios), ordenados de mayor a menor longitud. */
    private val countryPhrases: List<Pair<String, String>> by lazy {
        val map = LinkedHashMap<String, String>()
        Countries.all.forEach { c ->
            map[TextNorm.normalize(c.name)] = c.code
            map["de " + TextNorm.normalize(c.name)] = c.code
            map["del " + TextNorm.normalize(c.name)] = c.code
        }
        Taxonomy.demonyms.forEach { (word, code) ->
            map[word] = code
            // Plurales comunes de gentilicios ("peruanos", "colombianas", "mexicanas", etc.)
            if (!word.endsWith("s")) map[word + "s"] = code
        }
        map["eeuu"] = "US"
        map["usa"] = "US"
        map["de usa"] = "US"
        map["de eeuu"] = "US"
        map["del peru"] = "PE"
        map["de peru"] = "PE"
        map.entries.map { it.key to it.value }.sortedByDescending { it.first.length }
    }

    private val languagePhrases: List<Pair<String, String>> = listOf(
        "en espanol" to "es",
        "en castellano" to "es",
        "en ingles" to "en",
        "en portugues" to "pt",
        "en frances" to "fr",
        "en italiano" to "it",
        "en quechua" to "qu",
        "en coreano" to "ko",
        "en japones" to "ja",
        "en aleman" to "de",
        "instrumental" to "instrumental",
        "sin letra" to "instrumental",
    ).sortedByDescending { it.first.length }

    private val originPhrases: List<Pair<String, OriginFilter>> = listOf(
        "por revisar" to OriginFilter.NEEDS_REVIEW,
        "origen manual" to OriginFilter.MANUAL,
        "origen etiqueta" to OriginFilter.TAG,
        "origen reglas" to OriginFilter.RULES,
        "origen musicbrainz" to OriginFilter.MUSICBRAINZ,
        "origen deezer" to OriginFilter.DEEZER,
        "origen itunes" to OriginFilter.ITUNES,
        "origen wikidata" to OriginFilter.WIKIDATA,
        "origen ia" to OriginFilter.AI,
        "musicbrainz" to OriginFilter.MUSICBRAINZ,
        "deezer" to OriginFilter.DEEZER,
        "itunes" to OriginFilter.ITUNES,
        "wikidata" to OriginFilter.WIKIDATA,
    )

    /** Frases de estado de ánimo (se evalúan después de la taxonomía para no cortar "cumbia romántica" / "salsa romántica"). */
    private val moodPhrases: List<Pair<String, String>> = listOf(
        "melancolico" to "melancolico",
        "melancolica" to "melancolico",
        "melancolicos" to "melancolico",
        "melancolicas" to "melancolico",
        "triste" to "melancolico",
        "tristes" to "melancolico",
        "tristeza" to "melancolico",
        "nostalgico" to "melancolico",
        "nostalgica" to "melancolico",
        "para llorar" to "melancolico",
        "romantico" to "romantico",
        "romantica" to "romantico",
        "romanticos" to "romantico",
        "romanticas" to "romantico",
        "de amor" to "romantico",
        "tranquilo" to "tranquilo",
        "tranquila" to "tranquilo",
        "tranquilos" to "tranquilo",
        "tranquilas" to "tranquilo",
        "para enfocarse" to "tranquilo",
        "para estudiar" to "tranquilo",
        "para trabajar" to "tranquilo",
        "enfoque" to "tranquilo",
        "concentracion" to "tranquilo",
        "relajado" to "tranquilo",
        "relajada" to "tranquilo",
        "relajante" to "tranquilo",
        "relax" to "tranquilo",
        "chill" to "tranquilo",
        "calma" to "tranquilo",
        "para bailar" to "fiesta",
        "de fiesta" to "fiesta",
        "fiesta" to "fiesta",
        "bailable" to "fiesta",
        "bailables" to "fiesta",
        "alegre" to "fiesta",
        "alegres" to "fiesta",
        "tono" to "fiesta",
        "con energia" to "energia",
        "energia" to "energia",
        "energetico" to "energia",
        "energetica" to "energia",
        "potencia" to "energia",
        "potente" to "energia",
        "para entrenar" to "energia",
        "entrenar" to "energia",
        "gym" to "energia",
        "intenso" to "energia",
        "intensa" to "energia",
    ).sortedByDescending { it.first.length }

    private val decadePatterns: List<Pair<Regex, Int>> = listOf(
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?(?:19)?50s?\b|\bcincuenta\b""") to 1950,
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?(?:19)?60s?\b|\bsesenta\b""") to 1960,
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?(?:19)?70s?\b|\bsetenta\b""") to 1970,
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?(?:19)?80s?\b|\bochenta\b""") to 1980,
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?(?:19)?90s?\b|\bnoventa\b""") to 1990,
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?2000s?\b|\bdos\s+mil\b""") to 2000,
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?2010s?\b""") to 2010,
        Regex("""\b(?:de\s+los\s+|anos?\s+|los\s+)?2020s?\b""") to 2020,
    )

    private val stopwords = setOf(
        "de", "del", "la", "las", "el", "los", "en", "con", "y", "o", "e", "para", "por", "un", "una", "solo", "sola",
    )

    fun parse(raw: String): DjFilter {
        val cleaned = TextNorm.normalize(raw)
            .replace(Regex("""[¿?¡!.,;:"]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isEmpty()) return DjFilter(rawQuery = raw)

        val stripped = cleaned.replace(leadingVerbs, "").trim()

        // 1. Separar exclusiones introducidas por "sin ..." (salvo "sin letra" que es instrumental).
        val protected = stripped.replace(Regex("""\bsin\s+letra\b"""), "instrumental")
        val sinParts = protected.split(Regex("""\bsin\b""")).map { it.trim() }
        var positive = sinParts.first()

        val excludeArtists = LinkedHashSet<String>()
        val excludeGenres = LinkedHashSet<String>()
        val excludeSubgenres = LinkedHashSet<String>()

        for (rawExcl in sinParts.drop(1)) {
            if (rawExcl.isEmpty()) continue
            val pieces = rawExcl.split(Regex("""\bni\b""")).map { it.trim() }.filter { it.isNotEmpty() }
            for (piece in pieces) {
                val p = piece.removePrefix("el ").removePrefix("la ").removePrefix("los ").removePrefix("las ").trim()
                val matched = taxonomyPhrases.firstOrNull { it.phrase == p }
                when {
                    matched?.subgenreId != null -> excludeSubgenres += matched.subgenreId
                    matched?.genreId != null -> excludeGenres += matched.genreId
                    p.isNotEmpty() -> excludeArtists += p
                }
            }
        }

        val moods = LinkedHashSet<String>()
        val genres = LinkedHashSet<String>()
        val subgenres = LinkedHashSet<String>()
        val countries = LinkedHashSet<String>()
        val languages = LinkedHashSet<String>()
        val decades = LinkedHashSet<Int>()
        val origins = LinkedHashSet<OriginFilter>()

        // 2. Décadas
        for ((regex, dec) in decadePatterns) {
            if (regex.containsMatchIn(positive)) {
                decades += dec
                positive = positive.replace(regex, " ").collapseSpaces()
            }
        }

        // 3. Idiomas
        for ((phrase, code) in languagePhrases) {
            val r = wordRegex(phrase)
            if (r.containsMatchIn(positive)) {
                languages += code
                positive = positive.replace(r, " ").collapseSpaces()
            }
        }

        // 4. Origen / estado ("por revisar", "musicbrainz", etc.)
        for ((phrase, origin) in originPhrases) {
            val r = wordRegex(phrase)
            if (r.containsMatchIn(positive)) {
                origins += origin
                positive = positive.replace(r, " ").collapseSpaces()
            }
        }

        // 5. Taxonomía (subgéneros y géneros, coincidencia más larga primero)
        for (target in taxonomyPhrases) {
            val r = wordRegex(target.phrase)
            if (r.containsMatchIn(positive)) {
                if (target.subgenreId != null) subgenres += target.subgenreId
                if (target.genreId != null) genres += target.genreId
                if (target.countryCode != null) countries += target.countryCode
                positive = positive.replace(r, " ").collapseSpaces()
            }
        }

        // 6. Estados de ánimo (después de taxonomía para respetar "cumbia romántica" / "salsa romántica")
        for ((phrase, moodId) in moodPhrases) {
            val r = wordRegex(phrase)
            if (r.containsMatchIn(positive)) {
                moods += moodId
                positive = positive.replace(r, " ").collapseSpaces()
            }
        }

        // 7. Países y gentilicios
        for ((phrase, code) in countryPhrases) {
            val r = wordRegex(phrase)
            if (r.containsMatchIn(positive)) {
                countries += code
                positive = positive.replace(r, " ").collapseSpaces()
            }
        }

        // 8. Lo que quede (sin palabras vacías) se conserva como búsqueda exacta de texto/artista.
        val leftover = positive.split(' ')
            .filter { it.isNotBlank() && it !in stopwords }
            .joinToString(" ")
            .ifBlank { null }

        return DjFilter(
            moods = moods,
            genres = genres,
            subgenres = subgenres,
            countries = countries,
            languages = languages,
            decades = decades,
            origins = origins,
            excludeArtists = excludeArtists,
            excludeGenres = excludeGenres,
            excludeSubgenres = excludeSubgenres,
            freeText = leftover,
            rawQuery = raw.trim(),
        )
    }

    private fun wordRegex(phrase: String): Regex =
        Regex("""(?<![\p{L}\p{N}])""" + Regex.escape(phrase) + """(?![\p{L}\p{N}])""")

    private fun String.collapseSpaces(): String = replace(Regex("""\s+"""), " ").trim()
}
