package com.midj.core.classify

import com.midj.core.TextNorm

/**
 * 5 bloques claros de Estado de ánimo / Ambiente (Fases 5 y 6, 100 % gratuitos y sin IA).
 */
enum class Mood(val id: String, val label: String) {
    MELANCOLICO("melancolico", "Melancólico / Triste"),
    ROMANTICO("romantico", "Romántico / Ternura"),
    TRANQUILO("tranquilo", "Tranquilo / Enfoque"),
    FIESTA("fiesta", "Alegre / Fiesta"),
    ENERGIA("energia", "Energía / Potencia");

    companion object {
        private val byId = entries.associateBy { it.id }

        private val aliases: Map<String, Mood> = buildMap {
            for (m in Mood.entries) {
                put(m.id, m)
                put(TextNorm.normalize(m.label), m)
            }
            put("melancolico", MELANCOLICO)
            put("melancolica", MELANCOLICO)
            put("melancolia", MELANCOLICO)
            put("triste", MELANCOLICO)
            put("tristeza", MELANCOLICO)
            put("nostalgico", MELANCOLICO)
            put("nostalgica", MELANCOLICO)
            put("sad", MELANCOLICO)
            put("melancholic", MELANCOLICO)

            put("romantico", ROMANTICO)
            put("romantica", ROMANTICO)
            put("romantico / ternura", ROMANTICO)
            put("ternura", ROMANTICO)
            put("tierno", ROMANTICO)
            put("romance", ROMANTICO)
            put("romantic", ROMANTICO)
            put("amor", ROMANTICO)

            put("tranquilo", TRANQUILO)
            put("tranquila", TRANQUILO)
            put("enfoque", TRANQUILO)
            put("relajado", TRANQUILO)
            put("relajante", TRANQUILO)
            put("chill", TRANQUILO)
            put("calma", TRANQUILO)
            put("focus", TRANQUILO)
            put("ambient", TRANQUILO)

            put("fiesta", FIESTA)
            put("bailable", FIESTA)
            put("fiesta / bailable", FIESTA)
            put("alegre / fiesta", FIESTA)
            put("alegre", FIESTA)
            put("alegria", FIESTA)
            put("party", FIESTA)
            put("dance", FIESTA)

            put("energia", ENERGIA)
            put("potencia", ENERGIA)
            put("energetico", ENERGIA)
            put("energetica", ENERGIA)
            put("intenso", ENERGIA)
            put("intensa", ENERGIA)
            put("energy", ENERGIA)
            put("power", ENERGIA)
        }

        fun fromId(id: String): Mood? = byId[id.trim().lowercase()]

        /** Acepta IDs, etiquetas completas y alias en español/inglés (usado por BulkTextParser). */
        fun parse(raw: String): Mood? {
            val n = TextNorm.normalize(raw)
            if (n.isEmpty()) return null
            byId[n]?.let { return it }
            aliases[n]?.let { return it }
            // Soporta formas con barra ("Melancólico/Triste", "Fiesta/Bailable") con o sin espacios.
            val spaced = n.replace("/", " / ").replace(Regex("\\s+"), " ").trim()
            return aliases[spaced]
        }
    }
}

/**
 * Motor conservador de Estado de ánimo (100 % local y sin IA):
 *  1. Corrección manual siempre manda (`DataSource.MANUAL`) y nunca se sobrescribe.
 *  2. Palabras clave explícitas en etiquetas del archivo (`DataSource.TAG`).
 *  3. Reglas por subgénero + género principal (`DataSource.RULES`).
 *  4. Etiquetas crudas cacheadas de MusicBrainz / Deezer / iTunes / Wikidata (`DataSource.RULES`).
 *  5. Si no hay señal clara, devuelve lista vacía (nunca inventa).
 */
object MoodClassifier {

    private val tagKeywords: List<Pair<Mood, Set<String>>> = listOf(
        Mood.MELANCOLICO to setOf(
            "triste", "melancolico", "melancolica", "sad", "melancholic", "melancholy",
            "doom metal", "doom", "gothic metal", "emo", "shoegaze", "yaravi", "nostalgico", "nostalgica",
        ),
        Mood.ROMANTICO to setOf(
            "romantico", "romantica", "romantic", "balada romantica", "cumbia romantica",
            "salsa romantica", "vallenato romantico", "love songs", "amor", "ballad", "soft rock",
        ),
        Mood.TRANQUILO to setOf(
            "tranquilo", "tranquila", "enfoque", "chill", "chillout", "ambient", "lo-fi", "lofi",
            "relax", "relajante", "study", "focus", "new age", "acoustic", "acustico", "instrumental",
        ),
        Mood.FIESTA to setOf(
            "fiesta", "bailable", "party", "club", "dance", "eurodance", "disco", "euro-disco", "eurodisco",
        ),
        Mood.ENERGIA to setOf(
            "energia", "potencia", "workout", "gym", "aggressive", "brutal", "thrash", "hardcore",
        ),
    )

    /** Subgéneros con ambiente inequívoco. */
    private val subgenreMoods: Map<String, List<Mood>> = mapOf(
        // Metal → Energía / Potencia
        "heavy_metal" to listOf(Mood.ENERGIA),
        "thrash_metal" to listOf(Mood.ENERGIA),
        "nu_metal" to listOf(Mood.ENERGIA),
        "power_symphonic_metal" to listOf(Mood.ENERGIA),
        "extreme_metal" to listOf(Mood.ENERGIA),
        // Rock con energía clara (pop_rock / rock_clasico / alternativo_indie NO se adivinan solos)
        "hard_rock" to listOf(Mood.ENERGIA),
        "punk_rock" to listOf(Mood.ENERGIA),
        // Cumbia
        "cumbia_sanjuanera" to listOf(Mood.FIESTA),
        "cumbia_nortena" to listOf(Mood.FIESTA),
        "cumbia_surena" to listOf(Mood.FIESTA),
        "chicha" to listOf(Mood.FIESTA),
        "cumbia_clasica" to listOf(Mood.FIESTA),
        "cumbia_romantica" to listOf(Mood.ROMANTICO),
        // Salsa
        "salsa_dura" to listOf(Mood.FIESTA),
        "timba" to listOf(Mood.FIESTA),
        "salsa_romantica" to listOf(Mood.ROMANTICO),
        // Folclore andino
        "carnaval_cajamarquino" to listOf(Mood.FIESTA),
        "saya_caporales" to listOf(Mood.FIESTA),
        "instrumental_andino" to listOf(Mood.TRANQUILO),
        // Electrónica
        "eurodance_dance" to listOf(Mood.FIESTA),
        "house" to listOf(Mood.FIESTA),
        "edm" to listOf(Mood.FIESTA),
        "techno" to listOf(Mood.ENERGIA),
        "phonk" to listOf(Mood.ENERGIA),
    )

    /** Géneros principales con ambiente inequívoco (solo cuando un subgénero no determinó otro). */
    private val genreMoods: Map<String, List<Mood>> = mapOf(
        "metal" to listOf(Mood.ENERGIA),
        "balada" to listOf(Mood.ROMANTICO),
        "bachata" to listOf(Mood.ROMANTICO),
        "bolero" to listOf(Mood.ROMANTICO, Mood.MELANCOLICO),
        "blues" to listOf(Mood.MELANCOLICO),
        "tango" to listOf(Mood.MELANCOLICO),
        "merengue" to listOf(Mood.FIESTA),
        "urbano_reggaeton" to listOf(Mood.FIESTA),
        "son_cubano" to listOf(Mood.FIESTA),
        "bandas_sonoras_clasica" to listOf(Mood.TRANQUILO),
        "jazz" to listOf(Mood.TRANQUILO),
    )

    /**
     * Etiquetas crudas cacheadas de MusicBrainz / Deezer / iTunes / Wikidata (Fase 6):
     * Evalúa frases exactas y palabras clave inequívocas dentro de etiquetas compuestas (ej. "Euro-Disco", "Rock/Soft Rock").
     */
    private val externalMoodKeywords: List<Pair<Mood, Set<String>>> = listOf(
        Mood.MELANCOLICO to setOf(
            "sad", "melancholic", "melancholy", "melancolico", "triste", "doom", "doom metal",
            "gothic", "gothic metal", "gothic rock", "emo", "shoegaze", "slowcore", "sadcore",
            "darkwave", "yaravi", "blues", "tango", "fado", "post-punk", "post punk",
        ),
        Mood.ROMANTICO to setOf(
            "ballad", "power ballad", "rock ballad", "pop ballad", "balada", "baladas",
            "bolero", "boleros", "soft rock", "adult contemporary", "romantic", "romantico",
            "romantica", "love song", "love songs", "salsa romantica", "cumbia romantica",
            "bachata", "quiet storm", "soul",
        ),
        Mood.TRANQUILO to setOf(
            "ambient", "instrumental", "soundtrack", "film score", "score", "classical", "clasica",
            "musica clasica", "chill", "chillout", "chillwave", "downtempo", "lo-fi", "lofi",
            "new age", "acoustic", "easy listening", "lounge", "bossa nova", "smooth jazz",
            "orchestral", "piano", "meditation", "relax",
        ),
        Mood.FIESTA to setOf(
            "dance", "disco", "euro-disco", "eurodisco", "euro disco", "eurodance", "italo-disco",
            "italo disco", "hi-nrg", "club", "party", "house", "edm", "electropop", "dance pop",
            "dance-pop", "cumbia", "merengue", "salsa", "timba", "reggaeton", "regueton", "soca",
            "samba", "festejo", "guaracha", "mambo", "cha cha cha",
        ),
        Mood.ENERGIA to setOf(
            "metal", "heavy metal", "thrash", "thrash metal", "death metal", "black metal",
            "brutal death", "nu metal", "nu-metal", "metalcore", "power metal", "speed metal",
            "groove metal", "hard rock", "punk", "punk rock", "pop punk", "hardcore",
            "hardcore punk", "industrial", "industrial metal", "stoner rock", "grunge",
        ),
    )

    private val externalPhraseMatchers: List<Pair<Mood, List<Regex>>> = externalMoodKeywords.map { (mood, kws) ->
        mood to kws.map { kw ->
            val norm = kw.replace('-', ' ')
            Regex("""(?:^|[\s/\-_])${Regex.escape(norm)}(?:$|[\s/\-_])""")
        }
    }

    fun classify(
        manualMoods: List<String>,
        genres: Collection<String>,
        subgenres: Collection<String>,
        fileTagGenres: List<String>,
        externalGenreTags: List<String> = emptyList(),
        language: String? = null,
    ): List<SourcedValue<String>> {
        // 1. Corrección manual siempre manda (nunca se sobrescribe).
        val validManual = manualMoods.mapNotNull { Mood.fromId(it)?.id }.distinct()
        if (validManual.isNotEmpty()) {
            return validManual.map { SourcedValue(it, DataSource.MANUAL) }
        }

        val out = LinkedHashMap<String, SourcedValue<String>>()
        fun put(mood: Mood, src: DataSource) {
            out.putIfAbsent(mood.id, SourcedValue(mood.id, src))
        }

        // 2. Señales explícitas en etiquetas del archivo (DataSource.TAG).
        val normFileTags = fileTagGenres
            .flatMap { it.split(';', ',', '/') }
            .map(TextNorm::normalize)
            .filter { it.isNotEmpty() }
        for (t in normFileTags) {
            for ((mood, kws) in tagKeywords) {
                if (t in kws) {
                    put(mood, DataSource.TAG)
                }
            }
        }

        // 3. Reglas por subgénero (más específicas que género principal).
        var subMatched = false
        for (s in subgenres) {
            subgenreMoods[s]?.let { moods ->
                subMatched = true
                moods.forEach { put(it, DataSource.RULES) }
            }
        }

        // 4. Reglas por género principal.
        for (g in genres) {
            if (g == "cumbia" && "cumbia_romantica" !in subgenres && Mood.ROMANTICO.id !in out && !subMatched) {
                put(Mood.FIESTA, DataSource.RULES)
            } else if (g == "salsa" && "salsa_romantica" !in subgenres && Mood.ROMANTICO.id !in out && !subMatched) {
                put(Mood.FIESTA, DataSource.RULES)
            } else {
                genreMoods[g]?.forEach { put(it, DataSource.RULES) }
            }
        }

        // 5. Etiquetas crudas cacheadas de MusicBrainz / Deezer / iTunes / Wikidata (DataSource.RULES).
        val normExtTokens = externalGenreTags
            .flatMap { it.split(';', ',', '/') }
            .map { TextNorm.normalize(it).replace('-', ' ').replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
        for (token in normExtTokens) {
            // Respetamos cumbia/salsa romántica para no añadir fiesta si el tag solo dice "cumbia"/"salsa".
            val skipFiestaForRomantic = (Mood.ROMANTICO.id in out) && token in setOf("cumbia", "salsa")
            for ((mood, regexes) in externalPhraseMatchers) {
                if (mood == Mood.FIESTA && skipFiestaForRomantic) continue
                if (regexes.any { it.containsMatchIn(token) }) {
                    put(mood, DataSource.RULES)
                }
            }
        }

        // 6. Instrumental sin energía ni fiesta → Tranquilo / Enfoque.
        if (language == "instrumental" && out.isEmpty()) {
            put(Mood.TRANQUILO, DataSource.RULES)
        }

        return out.values.toList()
    }
}
