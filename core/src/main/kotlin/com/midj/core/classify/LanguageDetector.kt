package com.midj.core.classify

import com.midj.core.TextNorm

/**
 * Detector de idioma 100 % offline y conservador (Fase 6):
 *  - Asigna "es" (Español), "en" (Inglés) o "instrumental" (Instrumental) con origen [Reglas].
 *  - Combina señales del título (limpiando sufijos tipo "(Remastered)" / "(Live)") + país del artista.
 *  - Si hay ambigüedad o falta señal clara, devuelve null ("Sin confirmar") — nunca inventa.
 */
object LanguageDetector {

    private val spanishCountries = setOf(
        "PE", "CO", "MX", "AR", "PR", "CU", "DO", "VE", "EC", "CL",
        "BO", "UY", "PY", "PA", "CR", "GT", "HN", "SV", "NI", "ES",
    )

    private val englishCountries = setOf(
        "US", "GB", "CA", "AU", "IE", "NZ", "JM",
    )

    /** Géneros predominantemente hispanos (para no marcar "en" a artistas latinos radicados en US). */
    private val hispanicGenres = setOf(
        "cumbia", "salsa", "bachata", "merengue", "bolero", "vallenato",
        "regional_mexicano", "folklore_andino", "criolla", "folclore_argentino",
        "tango", "son_cubano", "flamenco",
    )

    private val instrumentalTitleRegex = Regex(
        """(?i)(?:^|[\s(\[\-])(?:instrumental|inst\.?|sin letra|karaoke|backing track|pista instrumental|orquestal)(?:$|[\s)\]\-])"""
    )

    private val classicalInstrumentalWords = setOf(
        "overture", "obertura", "symphony", "sinfonia", "concerto", "concierto",
        "sonata", "prelude", "preludio", "nocturne", "nocturno", "suite", "requiem",
        "interlude", "interludio", "etude", "estudio", "adagio", "allegro", "andante",
        "waltz", "vals", "marcha", "theme", "main theme", "opening theme", "end credits",
    )

    /** Sufijos técnicos comunes en archivos FLAC/MP3 que NO indican idioma de la canción. */
    private val technicalParentheticalRegex = Regex(
        """(?i)[\(\[](?:[^)\]]*\b(?:remaster(?:ed)?|live|en vivo|remix|mix|edit|version|versión|radio|extended|original|bonus|track|deluxe|mono|stereo|acoustic|acústico|unplugged|demo|feat\.?|ft\.?|explicit|clean|hd|hq|\d{4})\b[^)\]]*)[\)\]]"""
    )

    private val wordRegex = Regex("""[\p{L}']+""")

    /** Palabras funcionales y vocabulario inequívoco en español (normalizadas sin acentos). */
    private val spanishWords = setOf(
        // Artículos, preposiciones, pronombres y conjunciones muy claros
        "el", "la", "los", "las", "un", "una", "unos", "unas", "del", "al",
        "con", "sin", "por", "para", "pero", "como", "cuando", "donde", "porque",
        "que", "quien", "quienes", "cual", "cuales", "mi", "mis", "tu", "tus",
        "su", "sus", "te", "se", "nos", "les", "yo", "ella", "ellos", "ellas",
        "nosotros", "ustedes", "contigo", "conmigo", "esta", "este", "esto",
        "esa", "ese", "eso", "aqui", "alla", "siempre", "nunca", "jamas", "nada",
        "todo", "todos", "toda", "todas", "mas", "muy", "tambien", "tampoco",
        "solo", "sola", "solos", "hasta", "desde", "entre", "hacia", "sobre",
        "bajo", "contra", "aunque", "mientras", "ya", "ni", "y", "e", "o",
        // Verbos y palabras de altísima frecuencia en títulos en español
        "eres", "soy", "estoy", "estas", "esta", "somos", "tengo", "tienes", "tiene",
        "puedo", "puedes", "puede", "quiero", "quieres", "quiere", "sabes", "sabe",
        "dime", "ven", "dame", "dejame", "mirame", "escuchame", "vuelve", "volver",
        "llorar", "llorando", "llora", "lloro", "amar", "amarte", "amando", "amo",
        "olvidar", "olvidarte", "olvido", "recordar", "recuerdo", "recuerdos",
        "corazon", "amor", "amores", "vida", "noche", "noches", "alma", "beso", "besos",
        "adios", "mujer", "mujeres", "hombre", "tiempo", "sueno", "suenos", "cielo",
        "mundo", "pena", "penas", "dolor", "tristeza", "soledad", "mentira", "mentiras",
        "traicion", "sentimiento", "esperanza", "destino", "camino", "estrella",
        "estrellas", "luna", "ojos", "manos", "piel", "fuego", "loco", "loca",
        "nina", "nino", "bella", "bonita", "hermosa", "maldita", "maldito",
        "perdido", "perdida", "secreto", "silencio", "verdad", "pasado", "manana",
        "hoy", "ayer", "cancion", "musica", "fiesta", "baile", "bailar", "cumbia",
        "huayno", "salsa", "chicha", "lagrimas", "lagrima", "promesa", "promesas",
        "carino", "pasion", "deseo", "miedo", "sombra", "sombras", "viento", "lluvia",
        "mar", "tierra", "flor", "flores", "rosa", "rosas", "sangre", "muerte",
        "infierno", "paraiso", "angel", "diablo", "rey", "reina", "princesa",
        "amiga", "amigo", "amigos", "madre", "padre", "hijo", "hija", "pueblo",
        "ciudad", "calle", "puerta", "ventana", "espejo", "frio", "calor", "dulce",
        "amargo", "eterno", "eterna", "ultimo", "ultima", "primero", "primera",
        "otro", "otra", "nuevo", "nueva", "viejo", "vieja", "grande", "pequeno",
        "pobre", "triste", "feliz", "libre", "fuerte", "suave", "negro", "negra",
        "blanco", "blanca", "azul", "rojo", "roja", "verde", "dorado", "lamento",
        "boliviano", "peruano", "peruana", "colombiano", "mexicano", "argentino",
    )

    /** Palabras funcionales y vocabulario inequívoco en inglés (en minúsculas). */
    private val englishWords = setOf(
        "the", "and", "of", "to", "for", "with", "without", "you", "your", "yours",
        "my", "mine", "our", "ours", "their", "his", "her", "hers", "she", "he",
        "they", "them", "we", "us", "it", "its", "is", "are", "was", "were", "be",
        "been", "being", "have", "has", "had", "do", "does", "did", "dont", "don't",
        "doesn't", "didn't", "won't", "can't", "couldn't", "wouldn't", "shouldn't",
        "i'm", "you're", "he's", "she's", "it's", "that's", "we're", "they're",
        "i'll", "you'll", "i've", "ain't", "will", "would", "could", "should", "must",
        "from", "this", "that", "these", "those", "what", "when", "where", "who",
        "why", "how", "all", "some", "any", "never", "always", "forever", "here",
        "there", "now", "out", "up", "down", "into", "over", "under", "through",
        "back", "away", "about", "after", "before", "just", "only", "like", "love",
        "heart", "night", "nights", "time", "life", "world", "eyes", "mind", "soul",
        "dream", "dreams", "tears", "pain", "dark", "darkness", "light", "fire",
        "rain", "wind", "sky", "star", "stars", "blood", "death", "dead", "hell",
        "heaven", "god", "devil", "black", "white", "red", "blue", "broken", "lost",
        "alone", "lonely", "gone", "falling", "waiting", "running", "burning",
        "crying", "dying", "bleeding", "scream", "screaming", "shadow", "shadows",
        "silence", "sweet", "cold", "wild", "free", "young", "old", "new", "good",
        "bad", "little", "big", "girl", "girls", "boy", "boys", "man", "woman",
        "baby", "tonight", "today", "tomorrow", "yesterday", "still", "feel",
        "feeling", "know", "want", "need", "take", "give", "make", "come", "go",
        "going", "leave", "stay", "hold", "let", "say", "tell", "see", "look",
        "find", "keep", "believe", "remember", "forget", "walk", "walking", "dance",
        "dancing", "sing", "song", "songs", "music", "ride", "fly", "flying",
        "high", "low", "deep", "far", "near", "hard", "fast", "slow", "true",
        "wrong", "right", "nothing", "everything", "something", "someone", "nobody",
        "everybody", "another", "again", "more", "much", "very", "too", "if", "but",
        "or", "because", "until", "while", "against", "between", "inside", "outside",
        "way", "day", "days", "home", "road", "street", "city", "rain", "sun",
        "moon", "water", "earth", "stone", "iron", "steel", "thunder", "lightning",
        "storm", "winter", "summer", "autumn", "spring", "king", "queen", "war",
        "peace", "truth", "lies", "fear", "hate", "rage", "fury", "wrath", "doom",
        "grave", "flesh", "bone", "bones", "rot", "rotting", "tortured", "remnants",
        "eternal", "endless", "silent", "empty", "hollow", "fade", "fading", "fall",
        "rise", "rising", "burn", "bleed", "cry", "die", "kill", "killing", "killer",
        "sleep", "sleeping", "awake", "alive", "awake", "kiss", "touch", "breath",
        "breathe", "voice", "words", "name", "place", "space", "hand", "hands",
    )

    private val spanishCharsRegex = Regex("""[ñÑ¿¡]""")
    private val spanishAccentsRegex = Regex("""[áéíóúÁÉÍÓÚ]""")
    private val nonSpanishAccentCountries = setOf("PT", "BR", "FR", "IT", "DE", "AT", "CH", "PL", "SE", "NO", "DK", "FI")
    private val englishDigraphRegex = Regex("""(?i)(?:th|sh|wh|ck|igh|'s|n't|\b[a-z]+ing\b|\b[a-z]+tion\b)""")

    /**
     * Detecta idioma de forma conservadora.
     * Devuelve `"es"`, `"en"`, `"instrumental"` o `null` (Sin confirmar).
     */
    fun detect(
        title: String,
        artistCountry: String?,
        genres: Collection<String> = emptyList(),
        subgenres: Collection<String> = emptyList(),
        tagGenres: List<String> = emptyList(),
        album: String? = null,
    ): String? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return null

        // 1. Señales inequívocas de Instrumental
        if ("instrumental_andino" in subgenres) return "instrumental"
        if (instrumentalTitleRegex.containsMatchIn(cleanTitle)) return "instrumental"
        if (tagGenres.any { TextNorm.normalize(it) in setOf("instrumental", "instrumental andino", "sin letra") }) {
            return "instrumental"
        }
        val titleNoTech = technicalParentheticalRegex.replace(cleanTitle, " ").trim()
        val normTitle = TextNorm.normalize(titleNoTech.ifEmpty { cleanTitle })
        if ("bandas_sonoras_clasica" in genres) {
            val tokens = wordRegex.findAll(normTitle).map { it.value }.toSet()
            if (tokens.any { it in classicalInstrumentalWords } ||
                classicalInstrumentalWords.any { ' ' in it && normTitle.contains(it) }
            ) {
                return "instrumental"
            }
        }
        if (album != null && instrumentalTitleRegex.containsMatchIn(album) &&
            ("bandas_sonoras_clasica" in genres || "jazz" in genres || "folklore_andino" in genres)
        ) {
            return "instrumental"
        }

        val country = Countries.normalize(artistCountry)

        // 2. Conteo de señales lingüísticas en el título (sin paréntesis técnicos tipo Remastered/Live)
        val rawForScoring = titleNoTech.ifEmpty { cleanTitle }
        val rawWords = wordRegex.findAll(rawForScoring.lowercase()).map { it.value }.toList()
        val normWords = wordRegex.findAll(normTitle).map { it.value }.toList()

        var esScore = 0
        var enScore = 0

        if (spanishCharsRegex.containsMatchIn(rawForScoring)) {
            esScore += 3
        } else if (spanishAccentsRegex.containsMatchIn(rawForScoring) && country !in nonSpanishAccentCountries) {
            esScore += 2
        }

        for (w in rawWords) {
            if ('\'' in w && w in englishWords) enScore += 2
        }

        for (w in normWords) {
            val isEs = w in spanishWords
            val isEn = w in englishWords
            when {
                isEs && !isEn -> esScore += 2
                isEn && !isEs -> enScore += 2
            }
        }

        // Decisión directa si el título tiene señal clara y no contradictoria
        if (esScore > 0 && enScore == 0) return "es"
        if (enScore > 0 && esScore == 0) return "en"
        if (esScore > 0 && enScore > 0) {
            if (esScore >= enScore * 2 && esScore - enScore >= 3) return "es"
            if (enScore >= esScore * 2 && enScore - esScore >= 3) return "en"
            return null // Título mixto o ambiguo → Sin confirmar
        }

        // 3. Sin palabras clave decisivas en el título → usar país del artista SOLO si no hay contradicción
        if (country == null) return null

        val hasEnglishPattern = englishDigraphRegex.containsMatchIn(rawForScoring)
        val hasMetal = "metal" in genres
        val hasHispanicGenre = genres.any { it in hispanicGenres }

        // Evitamos asignar idioma por país si el título es genérico numérico ("Track 01", "Tema 77", "Intro").
        val meaningfulLetters = normWords.filter { it.length >= 3 && it !in setOf("track", "tema", "pista", "intro", "outro") }
        if (meaningfulLetters.isEmpty()) return null

        if (country in spanishCountries) {
            // Si es país hispano, sin señal ni patrón inglés y no es metal extremo (donde muchas bandas latinas cantan en inglés)
            if (!hasEnglishPattern && !hasMetal) return "es"
            return null
        }

        if (country in englishCountries) {
            // Si es país angloparlante (ej. US/GB) y no es género puramente hispano (ej. Marc Anthony / Romeo Santos)
            if (!hasHispanicGenre) return "en"
            return null
        }

        // Países de otros idiomas (DE, FR, BR, JP, KR, RU, SE...) sin señal clara en el título → Sin confirmar.
        return null
    }
}
