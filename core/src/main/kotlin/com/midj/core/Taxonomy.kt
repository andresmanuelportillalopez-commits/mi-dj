package com.midj.core

data class Subgenre(val id: String, val name: String, val aliases: List<String> = emptyList())

data class Genre(
    val id: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    val subgenres: List<Subgenre> = emptyList(),
)

/** Resultado de interpretar un valor de GENRE de las etiquetas o APIs externas. */
data class TagMatch(
    val genreId: String?,
    val subgenreId: String?,
    /** País sugerido por el texto ("cumbia peruana" → PE). Solo es una pista, no confirma el país del artista. */
    val countryHint: String?,
    /** true si la etiqueta es demasiado general para confirmar un género ("Latin", "World"…). */
    val tooGeneral: Boolean,
)

/**
 * Taxonomía cerrada de 2 niveles (Fase 4):
 *  - Metal es género principal INDEPENDIENTE (separado de Rock).
 *  - Sin mezclar idioma ni país dentro del nombre del subgénero.
 *  - "chicha" pertenece a "cumbia": aparece al pedir "cumbia" y también sola.
 *  - Un mismo track puede tener varios géneros (fusiones) y aparece en cada uno.
 */
object Taxonomy {

    val genres: List<Genre> = listOf(
        // ---------- 1. Metal (independiente de Rock) ----------
        Genre(
            id = "metal",
            name = "Metal",
            aliases = listOf("heavy", "metal music", "rock/metal"),
            subgenres = listOf(
                Subgenre(
                    "heavy_metal", "Heavy metal",
                    listOf("classic metal", "traditional heavy metal", "nwobhm", "speed metal", "doom metal", "metal clasico"),
                ),
                Subgenre(
                    "thrash_metal", "Thrash metal",
                    listOf("thrash", "groove metal", "crossover thrash"),
                ),
                Subgenre(
                    "nu_metal", "Nu metal",
                    listOf("numetal", "nu-metal", "rap metal", "alternative metal", "metal alternativo", "industrial metal", "metalcore"),
                ),
                Subgenre(
                    "power_symphonic_metal", "Power / Sinfónico",
                    listOf(
                        "power metal", "symphonic metal", "metal sinfonico", "gothic metal",
                        "progressive metal", "metal progresivo", "folk metal", "melodic metal",
                    ),
                ),
                Subgenre(
                    "extreme_metal", "Metal extremo",
                    listOf(
                        "death metal", "black metal", "brutal death", "brutal death metal",
                        "slam", "slam death metal", "slamming brutal death metal", "grindcore",
                        "deathcore", "technical death metal", "melodic death metal", "metal extremo",
                    ),
                ),
            ),
        ),
        // ---------- 2. Rock (separado de Metal) ----------
        Genre(
            id = "rock",
            name = "Rock",
            aliases = listOf("rock en espanol", "rock latino", "latin rock", "rock nacional", "rock/pop"),
            subgenres = listOf(
                Subgenre(
                    "rock_clasico", "Rock clásico",
                    listOf(
                        "classic rock", "rock clasico", "rock and roll", "rock & roll", "rock n roll",
                        "blues rock", "progressive rock", "rock progresivo", "psychedelic rock",
                        "soft rock", "glam rock", "arena rock",
                    ),
                ),
                Subgenre(
                    "pop_rock", "Pop rock",
                    listOf("rock pop", "power pop", "pop/rock"),
                ),
                Subgenre(
                    "alternativo_indie", "Alternativo / Indie",
                    listOf(
                        "alternative rock", "rock alternativo", "alternativo", "indie rock", "indie",
                        "grunge", "post-punk", "post punk", "shoegaze", "britpop", "new wave", "emo",
                        "ska", "ska punk",
                    ),
                ),
                Subgenre(
                    "hard_rock", "Hard rock",
                    listOf("rock duro", "stoner rock"),
                ),
                Subgenre(
                    "punk_rock", "Punk rock",
                    listOf("punk", "pop punk", "hardcore punk", "post-hardcore"),
                ),
            ),
        ),
        // ---------- 3. Cumbia ----------
        Genre(
            id = "cumbia",
            name = "Cumbia",
            aliases = listOf("cumbias", "cumbia pop", "cumbia digital", "electrocumbia", "electro cumbia", "nueva cumbia"),
            subgenres = listOf(
                Subgenre("cumbia_sanjuanera", "Cumbia sanjuanera", listOf("sanjuanera")),
                Subgenre("cumbia_nortena", "Cumbia norteña", listOf("cumbia nortena", "cumbia piurana")),
                Subgenre("cumbia_surena", "Cumbia sureña", listOf("cumbia surena")),
                Subgenre(
                    "chicha", "Chicha / Cumbia amazónica",
                    listOf(
                        "chicha", "cumbia andina", "chicha / cumbia andina", "cumbia psicodelica",
                        "chicha peruana", "cumbia amazonica", "chicha / cumbia amazonica",
                    ),
                ),
                Subgenre(
                    "cumbia_romantica", "Cumbia romántica",
                    listOf("cumbia romantica", "tecnocumbia", "tecno cumbia", "technocumbia"),
                ),
                Subgenre(
                    "cumbia_clasica", "Cumbia clásica",
                    listOf(
                        "cumbia clasica", "cumbia tradicional", "cumbia colombiana clasica", "cumbia sabanera",
                        "sabanera", "cumbia sonidera", "sonidera", "cumbia villera", "villera",
                        "cumbia santafesina", "santafesina", "cumbia tropical", "cumbia rebajada",
                    ),
                ),
            ),
        ),
        // ---------- 4. Salsa ----------
        Genre(
            id = "salsa",
            name = "Salsa",
            aliases = listOf("salsa y tropical", "salsa choke"),
            subgenres = listOf(
                Subgenre(
                    "salsa_dura", "Salsa dura",
                    listOf("salsa brava", "salsa clasica", "salsa vieja", "salsa de baul"),
                ),
                Subgenre("salsa_romantica", "Salsa romántica", listOf("salsa romantica", "salsa sensual")),
                Subgenre("timba", "Timba", listOf("timba cubana")),
            ),
        ),
        // ---------- 5. Folclore andino ----------
        Genre(
            id = "folklore_andino",
            name = "Folclore andino",
            aliases = listOf("folclore andino", "musica andina", "andina", "andean"),
            subgenres = listOf(
                Subgenre("huayno", "Huayno", listOf("huaino", "wayno")),
                Subgenre(
                    "andina_contemporanea", "Música andina contemporánea",
                    listOf("musica andina contemporanea", "andina contemporanea", "folclore andino contemporaneo"),
                ),
                Subgenre(
                    "carnaval_cajamarquino", "Carnaval cajamarquino",
                    listOf("carnaval", "carnavales"),
                ),
                Subgenre("saya_caporales", "Caporales / Saya", listOf("saya / caporales", "saya", "caporales", "morenada", "tuntuna")),
                Subgenre(
                    "instrumental_andino", "Instrumental andino",
                    listOf("andina instrumental", "sanjuanito", "carnavalito", "sikuri"),
                ),
            ),
        ),
        // ---------- 6. Electrónica ----------
        Genre(
            id = "electronica",
            name = "Electrónica",
            aliases = listOf("electronic", "electro", "musica electronica", "electronica"),
            subgenres = listOf(
                Subgenre(
                    "eurodance_dance", "Eurodance / Dance",
                    listOf("eurodance", "dance", "italo disco", "disco", "synthpop", "synth-pop", "synth pop", "electropop", "hi-nrg"),
                ),
                Subgenre("house", "House", listOf("deep house", "tech house", "progressive house", "electro house", "tropical house")),
                Subgenre("techno", "Techno", listOf("trance", "psytrance", "minimal techno")),
                Subgenre("edm", "EDM", listOf("dubstep", "drum and bass", "dnb", "drum & bass", "future bass", "big room")),
                Subgenre("phonk", "Phonk", listOf("drift phonk", "brazilian phonk")),
            ),
        ),
        // ---------- 7. Otros géneros principales ----------
        Genre("merengue", "Merengue", listOf("merengue tipico", "perico ripiao", "merenhouse")),
        Genre("bachata", "Bachata", listOf("bachata tradicional", "bachata urbana", "bachata moderna")),
        Genre("pop", "Pop", listOf("pop latino", "latin pop", "pop en espanol", "k-pop", "kpop", "dance pop", "teen pop", "j-pop")),
        Genre(
            id = "urbano_reggaeton",
            name = "Urbano / Reguetón",
            aliases = listOf(
                "reggaeton", "regueton", "urbano", "urbano latino", "musica urbana", "latin urban",
                "dembow", "perreo", "trap", "trap latino", "latin trap", "hip hop", "hip-hop",
                "rap", "rap latino", "rap en espanol", "hip hop latino", "boom bap",
            ),
        ),
        Genre(
            id = "balada",
            name = "Balada",
            aliases = listOf(
                "balada romantica", "baladas", "balada pop",
                "r&b", "rnb", "soul", "soul / r&b", "soul/r&b", "r&b / soul", "r&b/soul", "funk",
            ),
        ),
        Genre(
            id = "bandas_sonoras_clasica",
            name = "Bandas sonoras / Clásica",
            aliases = listOf(
                "banda sonora", "bandas sonoras", "soundtrack", "ost", "score", "film score",
                "clasica", "classical", "musica clasica", "opera", "orchestral", "anime", "instrumental",
            ),
        ),
        // ---------- Géneros latinos y del mundo adicionales ----------
        Genre("criolla", "Música criolla", listOf("musica criolla", "criolla", "vals criollo", "vals peruano", "marinera", "festejo", "afroperuano", "tondero")),
        Genre("bolero", "Bolero", listOf("boleros", "bolero ranchero", "musica de trios", "trova", "nueva trova", "cantautor")),
        Genre("vallenato", "Vallenato", listOf("vallenato tradicional", "vallenato romantico", "nueva ola vallenata")),
        Genre("regional_mexicano", "Regional mexicano", listOf("regional mexican", "musica mexicana", "mariachi", "ranchera", "rancheras", "banda", "norteno", "corridos", "corrido", "grupera", "duranguense", "huapango")),
        Genre("son_cubano", "Son cubano", listOf("son", "musica cubana", "guaracha", "cha cha cha", "chachacha", "mambo", "danzon", "guajira")),
        Genre("folclore_argentino", "Folclore argentino", listOf("folklore argentino", "chacarera", "zamba", "chamame", "cuarteto", "cuarteto cordobes")),
        Genre("tango", "Tango", listOf("milonga", "electrotango")),
        Genre("reggae", "Reggae", listOf("dancehall", "roots reggae")),
        Genre("jazz", "Jazz", listOf("latin jazz", "jazz latino", "bossa nova", "bossa")),
        Genre("musica_brasilena", "Música brasileña", listOf("mpb", "musica brasilena", "samba", "forro", "sertanejo", "axe", "funk carioca")),
        Genre("flamenco", "Flamenco", listOf("rumba flamenca", "rumba", "sevillanas")),
        Genre("blues", "Blues"),
        Genre("country", "Country"),
    )

    /** Etiquetas tan generales que no confirman un género concreto. */
    private val tooGeneralTags = setOf(
        "latin", "latina", "latino", "musica latina", "latin music", "tropical", "musica tropical",
        "world", "world music", "other", "otro", "otros", "misc", "varios", "various", "unknown",
        "desconocido", "general", "music", "musica", "folk", "folklore", "folclore", "regional",
        "international", "internacional", "alternative", "baile", "fiesta", "party", "hits", "mix",
    )

    /** Gentilicios → código ISO de país. */
    val demonyms: Map<String, String> = mapOf(
        "peruana" to "PE", "peruano" to "PE", "peruanas" to "PE", "peruanos" to "PE", "peru" to "PE",
        "colombiana" to "CO", "colombiano" to "CO", "colombia" to "CO",
        "mexicana" to "MX", "mexicano" to "MX", "mexico" to "MX",
        "argentina" to "AR", "argentino" to "AR",
        "chilena" to "CL", "chileno" to "CL", "chile" to "CL",
        "boliviana" to "BO", "boliviano" to "BO", "bolivia" to "BO",
        "ecuatoriana" to "EC", "ecuatoriano" to "EC", "ecuador" to "EC",
        "venezolana" to "VE", "venezolano" to "VE", "venezuela" to "VE",
        "cubana" to "CU", "cubano" to "CU", "cuba" to "CU",
        "dominicana" to "DO", "dominicano" to "DO",
        "puertorriquena" to "PR", "puertorriqueno" to "PR", "boricua" to "PR",
        "panamena" to "PA", "panameno" to "PA",
        "uruguaya" to "UY", "uruguayo" to "UY",
        "paraguaya" to "PY", "paraguayo" to "PY",
        "salvadorena" to "SV", "guatemalteca" to "GT", "hondurena" to "HN",
        "nicaraguense" to "NI", "costarricense" to "CR",
        "espanola" to "ES", "espanol" to "ES",
        "brasilena" to "BR", "brasileno" to "BR",
        "estadounidense" to "US", "americana" to "US", "norteamericana" to "US",
        "britanica" to "GB", "britanico" to "GB", "inglesa" to "GB",
        "rusa" to "RU", "ruso" to "RU",
        "alemana" to "DE", "aleman" to "DE",
        "sueca" to "SE", "sueco" to "SE",
        "japonesa" to "JP", "japones" to "JP",
        "coreana" to "KR", "coreano" to "KR",
    )

    /** Mapeo de IDs heredados de Fases 1–3 → nuevos IDs de 2 niveles (Metal separado de Rock). */
    private val legacyGenreMap: Map<String, String> = mapOf(
        "reggaeton" to "urbano_reggaeton",
        "urbano_latino" to "urbano_reggaeton",
        "hip_hop" to "urbano_reggaeton",
        "clasica" to "bandas_sonoras_clasica",
        "rnb" to "balada",
        "trova" to "bolero",
    )

    private val legacySubgenreMap: Map<String, Pair<String, String?>> = mapOf(
        "metal" to ("metal" to null),
        "rock_alternativo" to ("rock" to "alternativo_indie"),
        "indie_rock" to ("rock" to "alternativo_indie"),
        "grunge" to ("rock" to "alternativo_indie"),
        "ska" to ("rock" to "alternativo_indie"),
        "punk" to ("rock" to "punk_rock"),
        "rock_and_roll" to ("rock" to "rock_clasico"),
        "rock_en_espanol" to ("rock" to null),
        "cumbia_colombiana_clasica" to ("cumbia" to "cumbia_clasica"),
        "cumbia_sonidera" to ("cumbia" to "cumbia_clasica"),
        "cumbia_villera" to ("cumbia" to "cumbia_clasica"),
        "cumbia_santafesina" to ("cumbia" to "cumbia_clasica"),
        "cumbia_tropical" to ("cumbia" to "cumbia_clasica"),
        "cumbia_rebajada" to ("cumbia" to "cumbia_clasica"),
        "cumbia_sampuesana" to ("cumbia" to "cumbia_clasica"),
        "cumbia_amazonica" to ("cumbia" to "chicha"),
        "tecnocumbia" to ("cumbia" to "cumbia_romantica"),
        "cumbia_digital" to ("cumbia" to null),
        "cumbia_pop" to ("cumbia" to null),
        "salsa_baul" to ("salsa" to "salsa_dura"),
        "salsa_choke" to ("salsa" to null),
        "saya" to ("folklore_andino" to "saya_caporales"),
        "morenada" to ("folklore_andino" to "saya_caporales"),
        "sanjuanito" to ("folklore_andino" to "instrumental_andino"),
        "carnavalito" to ("folklore_andino" to "instrumental_andino"),
        "eurodance" to ("electronica" to "eurodance_dance"),
        "synthpop" to ("electronica" to "eurodance_dance"),
        "trance" to ("electronica" to "techno"),
        "drum_and_bass" to ("electronica" to "edm"),
        "dubstep" to ("electronica" to "edm"),
        "dembow" to ("urbano_reggaeton" to null),
        "perreo" to ("urbano_reggaeton" to null),
        "trap_latino" to ("urbano_reggaeton" to null),
        "rap_latino" to ("urbano_reggaeton" to null),
        "trap" to ("urbano_reggaeton" to null),
        "boom_bap" to ("urbano_reggaeton" to null),
    )

    private val genreById = genres.associateBy { it.id }
    private val parentOfSub: Map<String, String> =
        genres.flatMap { g -> g.subgenres.map { it.id to g.id } }.toMap()

    private data class Entry(val genreId: String, val subgenreId: String?)

    /** Índice nombre/alias normalizado → (género, subgénero). Los subgéneros tienen prioridad. */
    private val index: Map<String, Entry> = buildMap {
        for (g in genres) {
            (listOf(g.name, g.id.replace('_', ' ')) + g.aliases).forEach {
                putIfAbsent(TextNorm.normalize(it), Entry(g.id, null))
            }
        }
        for (g in genres) for (s in g.subgenres) {
            (listOf(s.name, s.id.replace('_', ' ')) + s.aliases).forEach {
                put(TextNorm.normalize(it), Entry(g.id, s.id))
            }
        }
    }

    fun genre(id: String): Genre? = genreById[id]
    fun parentOf(subgenreId: String): String? = parentOfSub[subgenreId]
    fun subgenreName(id: String): String? =
        genres.firstNotNullOfOrNull { g -> g.subgenres.firstOrNull { it.id == id }?.name }

    /**
     * Normaliza IDs guardados de Fases 1–3 al esquema de 2 niveles de Fase 4.
     * En particular, convierte pistas antiguas `Rock + subgénero metal` → género principal `Metal` (sin Rock).
     */
    fun migrateLegacy(rawGenres: Collection<String>, rawSubgenres: Collection<String>): Pair<List<String>, List<String>> {
        val gOut = LinkedHashSet<String>()
        val sOut = LinkedHashSet<String>()
        val hadLegacyMetalUnderRock = "metal" in rawSubgenres

        for (g in rawGenres) {
            val mapped = legacyGenreMap[g] ?: g
            if (mapped == "rock" && hadLegacyMetalUnderRock && rawSubgenres.all { it == "metal" }) {
                // El "rock" solo era padre heredado de "metal": no debe mezclarse con Rock.
                continue
            }
            if (genreById.containsKey(mapped)) gOut += mapped
        }
        for (s in rawSubgenres) {
            if (parentOfSub.containsKey(s)) {
                sOut += s
                parentOfSub[s]?.let { gOut += it }
            } else {
                legacySubgenreMap[s]?.let { (newG, newS) ->
                    gOut += newG
                    if (newS != null) sOut += newS
                }
            }
        }
        return gOut.toList() to sOut.toList()
    }

    /** Interpreta un valor de GENRE de las etiquetas o APIs externas. Nunca inventa. */
    fun matchTag(tag: String): TagMatch {
        val n = TextNorm.normalize(tag)
        if (n.isEmpty()) return TagMatch(null, null, null, false)
        if (n in tooGeneralTags) return TagMatch(null, null, null, true)
        index[n]?.let { return TagMatch(it.genreId, it.subgenreId, null, false) }
        val slashSpaced = n.replace("/", " / ").replace(Regex("\\s+"), " ").trim()
        if (slashSpaced != n) {
            index[slashSpaced]?.let { return TagMatch(it.genreId, it.subgenreId, null, false) }
        }

        // "cumbia peruana", "salsa colombiana": género/subgénero + gentilicio.
        val words = n.split(' ')
        val country = words.firstNotNullOfOrNull { demonyms[it] }
        if (country != null) {
            val rest = words.filter { demonyms[it] == null }.joinToString(" ")
            index[rest]?.let { return TagMatch(it.genreId, it.subgenreId, country, false) }
        }
        return TagMatch(null, null, country, false)
    }

    /**
     * ¿La canción con estos géneros/subgéneros cumple el filtro?
     * - Filtro de género ("cumbia"): incluye el género y todos sus subgéneros (chicha incluida).
     * - Filtro de género ("metal"): solo Metal y sus subgéneros (NUNCA Rock).
     * - Filtro de género ("rock"): solo Rock y sus subgéneros (NUNCA Metal).
     * - Filtro de subgénero ("chicha"): solo ese subgénero.
     */
    fun matches(
        trackGenres: Set<String>,
        trackSubgenres: Set<String>,
        genreFilter: String? = null,
        subgenreFilter: String? = null,
    ): Boolean {
        if (subgenreFilter != null) return subgenreFilter in trackSubgenres
        if (genreFilter != null) {
            return genreFilter in trackGenres || trackSubgenres.any { parentOfSub[it] == genreFilter }
        }
        return true
    }
}
