package com.midj.core.classify

import com.midj.core.TextNorm

/**
 * 5 bloques claros de Estado de ánimo / Ambiente (Fase 5, 100 % gratuitos y sin IA).
 */
enum class Mood(val id: String, val label: String) {
    MELANCOLICO("melancolico", "Melancólico / Triste"),
    ROMANTICO("romantico", "Romántico"),
    TRANQUILO("tranquilo", "Tranquilo / Enfoque"),
    FIESTA("fiesta", "Fiesta / Bailable"),
    ENERGIA("energia", "Energía / Potencia");

    companion object {
        private val byId = entries.associateBy { it.id }
        fun fromId(id: String): Mood? = byId[id.trim().lowercase()]
    }
}

/**
 * Motor conservador de Estado de ánimo (100 % local y sin IA):
 *  1. Corrección manual siempre manda (`DataSource.MANUAL`).
 *  2. Palabras clave explícitas en etiquetas del archivo (`DataSource.TAG`).
 *  3. Reglas por género + subgénero + pistas de MusicBrainz/Wikidata (`DataSource.RULES`).
 *  4. Si no hay señal clara, devuelve lista vacía (nunca inventa).
 */
object MoodClassifier {

    private val tagKeywords: List<Pair<Mood, Set<String>>> = listOf(
        Mood.MELANCOLICO to setOf(
            "triste", "melancolico", "melancolica", "sad", "melancholic", "melancholy",
            "doom metal", "gothic metal", "emo", "shoegaze", "yaravi", "nostalgico", "nostalgica",
        ),
        Mood.ROMANTICO to setOf(
            "romantico", "romantica", "romantic", "balada romantica", "cumbia romantica",
            "salsa romantica", "vallenato romantico", "love songs", "amor",
        ),
        Mood.TRANQUILO to setOf(
            "tranquilo", "tranquila", "enfoque", "chill", "chillout", "ambient", "lo-fi", "lofi",
            "relax", "relajante", "study", "focus", "new age", "acoustic", "acustico", "instrumental",
        ),
        Mood.FIESTA to setOf(
            "fiesta", "bailable", "party", "club", "dance", "eurodance", "disco", "cumbia", "merengue",
        ),
        Mood.ENERGIA to setOf(
            "energia", "potencia", "workout", "gym", "aggressive", "brutal", "thrash", "hardcore",
            "metal", "punk", "hard rock",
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
        "saya_caporales" to listOf(Mood.FIESTA),
        "instrumental_andino" to listOf(Mood.TRANQUILO),
        // Electrónica
        "eurodance_dance" to listOf(Mood.FIESTA),
        "house" to listOf(Mood.FIESTA),
        "edm" to listOf(Mood.FIESTA),
        "techno" to listOf(Mood.ENERGIA),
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

    /** Palabras en etiquetas externas (MusicBrainz / Wikidata) que aportan señal clara de ambiente. */
    private val externalMoodKeywords: List<Pair<Mood, Set<String>>> = listOf(
        Mood.MELANCOLICO to setOf("doom metal", "gothic metal", "gothic rock", "emo", "shoegaze", "slowcore", "sadcore", "yaravi", "blues", "tango"),
        Mood.TRANQUILO to setOf("ambient", "chillout", "chillwave", "downtempo", "lo-fi", "lofi", "new age", "classical", "soundtrack", "instrumental"),
        Mood.ROMANTICO to setOf("ballad", "balada", "bolero", "romantic", "salsa romantica", "cumbia romantica"),
    )

    fun classify(
        manualMoods: List<String>,
        genres: Collection<String>,
        subgenres: Collection<String>,
        fileTagGenres: List<String>,
        externalGenreTags: List<String> = emptyList(),
        language: String? = null,
    ): List<SourcedValue<String>> {
        // 1. Corrección manual siempre manda.
        val validManual = manualMoods.mapNotNull { Mood.fromId(it)?.id }.distinct()
        if (validManual.isNotEmpty()) {
            return validManual.map { SourcedValue(it, DataSource.MANUAL) }
        }

        val out = LinkedHashMap<String, SourcedValue<String>>()
        fun put(mood: Mood, src: DataSource) {
            out.putIfAbsent(mood.id, SourcedValue(mood.id, src))
        }

        // 2. Señales explícitas en etiquetas del archivo (DataSource.TAG).
        val normFileTags = fileTagGenres.flatMap { it.split(';', ',') }.map(TextNorm::normalize).filter { it.isNotEmpty() }
        for (t in normFileTags) {
            for ((mood, kws) in tagKeywords) {
                // Solo asignamos desde TAG si la palabra clave es una señal de ánimo directa (evitando duplicar meros géneros).
                if (t in kws && t !in setOf("cumbia", "merengue", "metal", "punk", "hard rock")) {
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
            // Para Cumbia/Salsa sin subgénero romántico explícito, no pisamos con fiesta si ya es romántica.
            if (g == "cumbia" && "cumbia_romantica" !in subgenres && Mood.ROMANTICO.id !in out && !subMatched) {
                put(Mood.FIESTA, DataSource.RULES)
            } else if (g == "salsa" && "salsa_romantica" !in subgenres && Mood.ROMANTICO.id !in out && !subMatched) {
                put(Mood.FIESTA, DataSource.RULES)
            } else {
                genreMoods[g]?.forEach { put(it, DataSource.RULES) }
            }
        }

        // 5. Pistas de etiquetas de MusicBrainz / Wikidata (ej. doom metal, gothic, ambient, emo).
        val normExt = externalGenreTags.map(TextNorm::normalize).filter { it.isNotEmpty() }
        for (t in normExt) {
            for ((mood, kws) in externalMoodKeywords) {
                if (t in kws) put(mood, DataSource.RULES)
            }
        }

        // 6. Instrumental sin energía ni fiesta → Tranquilo / Enfoque.
        if (language == "instrumental" && out.isEmpty()) {
            put(Mood.TRANQUILO, DataSource.RULES)
        }

        return out.values.toList()
    }
}
