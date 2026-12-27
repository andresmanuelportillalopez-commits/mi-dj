package com.midj.core

data class Subgenre(val id: String, val name: String, val aliases: List<String> = emptyList())

data class Genre(
    val id: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    val subgenres: List<Subgenre> = emptyList(),
)

/** Resultado de interpretar un valor de GENRE de las etiquetas. */
data class TagMatch(
    val genreId: String?,
    val subgenreId: String?,
    /** País sugerido por el texto ("cumbia peruana" → PE). Solo es una pista, no confirma el país del artista. */
    val countryHint: String?,
    /** true si la etiqueta es demasiado general para confirmar un género ("Latin", "Pop", "World"…). */
    val tooGeneral: Boolean,
)

/**
 * Taxonomía cerrada género → subgéneros (regla 10: "chicha" pertenece a "cumbia").
 * Un mismo track puede tener varios géneros (fusiones) y aparece en cada uno.
 */
object Taxonomy {

    val genres: List<Genre> = listOf(
        Genre("cumbia", "Cumbia", listOf("cumbias"), listOf(
            Subgenre("chicha", "Chicha", listOf("cumbia andina", "cumbia psicodelica", "chicha peruana")),
            Subgenre("cumbia_sonidera", "Cumbia sonidera", listOf("sonidera", "sonidero")),
            Subgenre("cumbia_villera", "Cumbia villera", listOf("villera")),
            Subgenre("cumbia_santafesina", "Cumbia santafesina", listOf("santafesina")),
            Subgenre("cumbia_nortena", "Cumbia norteña", listOf("cumbia nortena")),
            Subgenre("cumbia_tropical", "Cumbia tropical"),
            Subgenre("cumbia_colombiana_clasica", "Cumbia colombiana clásica", listOf("cumbia clasica", "cumbia tradicional")),
            Subgenre("cumbia_romantica", "Cumbia romántica", listOf("cumbia romantica")),
            Subgenre("cumbia_rebajada", "Cumbia rebajada", listOf("rebajada")),
            Subgenre("tecnocumbia", "Tecnocumbia", listOf("tecno cumbia", "technocumbia")),
            Subgenre("cumbia_amazonica", "Cumbia amazónica", listOf("cumbia amazonica")),
            Subgenre("cumbia_digital", "Cumbia digital", listOf("nueva cumbia", "electrocumbia", "electro cumbia")),
            Subgenre("cumbia_pop", "Cumbia pop"),
            Subgenre("cumbia_sampuesana", "Cumbia sabanera", listOf("sabanera")),
        )),
        Genre("salsa", "Salsa", emptyList(), listOf(
            Subgenre("salsa_dura", "Salsa dura", listOf("salsa brava")),
            Subgenre("salsa_romantica", "Salsa romántica", listOf("salsa romantica", "salsa sensual")),
            Subgenre("salsa_choke", "Salsa choke", listOf("choke")),
            Subgenre("salsa_baul", "Salsa de baúl", listOf("salsa de baul", "salsa vieja", "salsa clasica")),
            Subgenre("timba", "Timba"),
        )),
        Genre("merengue", "Merengue", emptyList(), listOf(
            Subgenre("merengue_tipico", "Merengue típico", listOf("perico ripiao", "merengue tipico")),
            Subgenre("merenhouse", "Merenhouse", listOf("merengue house")),
        )),
        Genre("bachata", "Bachata", emptyList(), listOf(
            Subgenre("bachata_tradicional", "Bachata tradicional"),
            Subgenre("bachata_urbana", "Bachata urbana", listOf("bachata moderna")),
        )),
        Genre("reggaeton", "Reguetón", listOf("reggaeton", "reguetón", "regueton", "reggaetón"), listOf(
            Subgenre("dembow", "Dembow"),
            Subgenre("perreo", "Perreo", listOf("old school reggaeton")),
        )),
        Genre("urbano_latino", "Urbano latino", listOf("urbano", "latin trap", "trap latino", "musica urbana"), listOf(
            Subgenre("trap_latino", "Trap latino"),
            Subgenre("rap_latino", "Rap en español", listOf("rap en espanol", "hip hop latino")),
        )),
        Genre("vallenato", "Vallenato", emptyList(), listOf(
            Subgenre("vallenato_tradicional", "Vallenato tradicional"),
            Subgenre("vallenato_romantico", "Vallenato romántico", listOf("vallenato romantico")),
            Subgenre("vallenato_nueva_ola", "Nueva ola vallenata", listOf("nueva ola vallenata")),
        )),
        Genre("regional_mexicano", "Regional mexicano", listOf("regional mexican", "musica mexicana"), listOf(
            Subgenre("mariachi", "Mariachi", listOf("ranchera", "rancheras")),
            Subgenre("banda", "Banda", listOf("banda sinaloense")),
            Subgenre("norteno", "Norteño", listOf("norteno", "nortena", "norteña")),
            Subgenre("corridos", "Corridos", listOf("corrido", "corridos tumbados", "corridos belicos")),
            Subgenre("grupera", "Grupera", listOf("grupero", "onda grupera")),
            Subgenre("duranguense", "Duranguense"),
            Subgenre("huapango", "Huapango"),
        )),
        Genre("folklore_andino", "Folclore andino", listOf("andina", "musica andina", "folklore andino"), listOf(
            Subgenre("huayno", "Huaino", listOf("huayno", "huaino")),
            Subgenre("saya", "Saya", listOf("caporales")),
            Subgenre("morenada", "Morenada"),
            Subgenre("sanjuanito", "Sanjuanito"),
            Subgenre("carnavalito", "Carnavalito"),
        )),
        Genre("criolla", "Música criolla", listOf("musica criolla", "criolla", "criollo"), listOf(
            Subgenre("vals_criollo", "Vals criollo", listOf("vals peruano")),
            Subgenre("marinera", "Marinera"),
            Subgenre("festejo", "Festejo", listOf("musica afroperuana", "afroperuano")),
            Subgenre("tondero", "Tondero"),
        )),
        Genre("folclore_argentino", "Folclore argentino", listOf("folklore argentino"), listOf(
            Subgenre("chacarera", "Chacarera"),
            Subgenre("zamba", "Zamba"),
            Subgenre("chamame", "Chamamé", listOf("chamame")),
            Subgenre("cuarteto", "Cuarteto", listOf("cuarteto cordobes")),
        )),
        Genre("tango", "Tango", emptyList(), listOf(
            Subgenre("tango_clasico", "Tango clásico"),
            Subgenre("milonga", "Milonga"),
            Subgenre("electrotango", "Electrotango", listOf("tango electronico")),
        )),
        Genre("bolero", "Bolero", listOf("boleros"), listOf(
            Subgenre("bolero_ranchero", "Bolero ranchero"),
            Subgenre("trio", "Música de tríos", listOf("trios")),
        )),
        Genre("son_cubano", "Son cubano", listOf("son", "musica cubana"), listOf(
            Subgenre("guaracha", "Guaracha"),
            Subgenre("cha_cha_cha", "Chachachá", listOf("cha cha cha", "chachacha")),
            Subgenre("mambo", "Mambo"),
            Subgenre("danzon", "Danzón", listOf("danzon")),
            Subgenre("guajira", "Guajira"),
        )),
        Genre("balada", "Balada", listOf("balada romantica", "baladas", "balada pop"), emptyList()),
        Genre("pop", "Pop", listOf("pop latino", "latin pop", "pop en espanol"), listOf(
            Subgenre("pop_latino", "Pop latino", listOf("latin pop", "pop en espanol")),
            Subgenre("synthpop", "Synth-pop", listOf("synth pop", "synthpop", "electropop")),
            Subgenre("kpop", "K-pop", listOf("k-pop")),
            Subgenre("dance_pop", "Dance pop"),
            Subgenre("teen_pop", "Teen pop"),
        )),
        Genre("rock", "Rock", emptyList(), listOf(
            Subgenre("rock_en_espanol", "Rock en español", listOf("rock en espanol", "rock latino", "latin rock")),
            Subgenre("rock_clasico", "Rock clásico", listOf("classic rock", "rock clasico")),
            Subgenre("hard_rock", "Hard rock"),
            Subgenre("rock_alternativo", "Rock alternativo", listOf("alternative rock", "alternativo")),
            Subgenre("punk", "Punk", listOf("punk rock")),
            Subgenre("metal", "Metal", listOf("heavy metal")),
            Subgenre("indie_rock", "Indie rock", listOf("indie")),
            Subgenre("rock_and_roll", "Rock and roll", listOf("rock & roll", "rock n roll")),
            Subgenre("grunge", "Grunge"),
            Subgenre("ska", "Ska", listOf("ska punk")),
        )),
        Genre("electronica", "Electrónica", listOf("electronica", "electronic", "edm", "dance"), listOf(
            Subgenre("house", "House"),
            Subgenre("techno", "Techno"),
            Subgenre("trance", "Trance"),
            Subgenre("eurodance", "Eurodance"),
            Subgenre("drum_and_bass", "Drum and bass", listOf("dnb", "drum & bass")),
            Subgenre("dubstep", "Dubstep"),
        )),
        Genre("hip_hop", "Hip hop", listOf("hip-hop", "rap"), listOf(
            Subgenre("trap", "Trap"),
            Subgenre("boom_bap", "Boom bap"),
        )),
        Genre("rnb", "R&B", listOf("r&b", "rnb", "soul", "rhythm and blues"), listOf(
            Subgenre("soul", "Soul"),
            Subgenre("funk", "Funk"),
        )),
        Genre("reggae", "Reggae", emptyList(), listOf(
            Subgenre("dancehall", "Dancehall"),
            Subgenre("roots_reggae", "Roots reggae"),
        )),
        Genre("jazz", "Jazz", emptyList(), listOf(
            Subgenre("latin_jazz", "Latin jazz", listOf("jazz latino")),
            Subgenre("bossa_nova", "Bossa nova", listOf("bossa")),
        )),
        Genre("musica_brasilena", "Música brasileña", listOf("mpb", "musica brasilena"), listOf(
            Subgenre("samba", "Samba"),
            Subgenre("forro", "Forró", listOf("forro")),
            Subgenre("sertanejo", "Sertanejo"),
            Subgenre("axe", "Axé", listOf("axe")),
            Subgenre("funk_carioca", "Funk carioca", listOf("baile funk")),
        )),
        Genre("flamenco", "Flamenco", emptyList(), listOf(
            Subgenre("rumba_flamenca", "Rumba flamenca", listOf("rumba")),
            Subgenre("sevillanas", "Sevillanas"),
        )),
        Genre("clasica", "Clásica", listOf("classical", "musica clasica"), emptyList()),
        Genre("blues", "Blues", emptyList(), emptyList()),
        Genre("country", "Country", emptyList(), emptyList()),
        Genre("trova", "Trova", listOf("nueva trova", "cantautor", "cancion protesta"), emptyList()),
        Genre("kompa", "Kompa", listOf("zouk"), emptyList()),
        Genre("soca", "Soca", listOf("calypso"), emptyList()),
    )

    /** Etiquetas tan generales que no confirman un género concreto. */
    private val tooGeneralTags = setOf(
        "latin", "latina", "latino", "musica latina", "latin music", "tropical", "musica tropical",
        "world", "world music", "other", "otro", "otros", "misc", "varios", "various", "unknown",
        "desconocido", "general", "music", "musica", "folk", "folklore", "folclore", "regional",
        "international", "internacional", "pop/rock", "alternative", "soundtrack", "baile",
        "fiesta", "party", "hits", "mix", "latin urban",
    )

    /** Gentilicios → código ISO de país. Usados como pista y por el intérprete de órdenes. */
    val demonyms: Map<String, String> = mapOf(
        "peruana" to "PE", "peruano" to "PE", "peruanas" to "PE", "peru" to "PE",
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
        "estadounidense" to "US", "americana" to "US",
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

    /** Interpreta un valor de GENRE de las etiquetas. Nunca inventa: si no lo reconoce, devuelve todo null. */
    fun matchTag(tag: String): TagMatch {
        val n = TextNorm.normalize(tag)
        if (n.isEmpty()) return TagMatch(null, null, null, false)
        if (n in tooGeneralTags) return TagMatch(null, null, null, true)
        index[n]?.let { return TagMatch(it.genreId, it.subgenreId, null, false) }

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
