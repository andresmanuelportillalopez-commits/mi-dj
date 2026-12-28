package com.midj.core.classify

import com.midj.core.TextNorm

data class CountryOption(val code: String, val name: String)

/** Catálogo de países (código ISO-3166 alfa-2 → nombre en español) y normalización. */
object Countries {
    val all: List<CountryOption> = listOf(
        CountryOption("PE", "Perú"),
        CountryOption("CO", "Colombia"),
        CountryOption("MX", "México"),
        CountryOption("AR", "Argentina"),
        CountryOption("PR", "Puerto Rico"),
        CountryOption("CU", "Cuba"),
        CountryOption("DO", "República Dominicana"),
        CountryOption("VE", "Venezuela"),
        CountryOption("EC", "Ecuador"),
        CountryOption("CL", "Chile"),
        CountryOption("BO", "Bolivia"),
        CountryOption("UY", "Uruguay"),
        CountryOption("PY", "Paraguay"),
        CountryOption("PA", "Panamá"),
        CountryOption("CR", "Costa Rica"),
        CountryOption("GT", "Guatemala"),
        CountryOption("HN", "Honduras"),
        CountryOption("SV", "El Salvador"),
        CountryOption("NI", "Nicaragua"),
        CountryOption("ES", "España"),
        CountryOption("BR", "Brasil"),
        CountryOption("US", "Estados Unidos"),
        CountryOption("GB", "Reino Unido"),
        CountryOption("CA", "Canadá"),
        CountryOption("FR", "Francia"),
        CountryOption("IT", "Italia"),
        CountryOption("DE", "Alemania"),
        CountryOption("PT", "Portugal"),
        CountryOption("JM", "Jamaica"),
        CountryOption("HT", "Haití"),
        CountryOption("TT", "Trinidad y Tobago"),
        CountryOption("JP", "Japón"),
        CountryOption("KR", "Corea del Sur"),
        CountryOption("AU", "Australia"),
        CountryOption("SE", "Suecia"),
        CountryOption("NL", "Países Bajos"),
        CountryOption("IE", "Irlanda"),
        CountryOption("BE", "Bélgica"),
        CountryOption("NO", "Noruega"),
        CountryOption("FI", "Finlandia"),
        CountryOption("DK", "Dinamarca"),
        CountryOption("RU", "Rusia"),
        CountryOption("PL", "Polonia"),
        CountryOption("UA", "Ucrania"),
        CountryOption("CH", "Suiza"),
        CountryOption("AT", "Austria"),
        CountryOption("NG", "Nigeria"),
        CountryOption("ZA", "Sudáfrica"),
    )

    private val byCode = all.associateBy { it.code }
    private val byName: Map<String, String> = buildMap {
        all.forEach { c ->
            put(TextNorm.normalize(c.name), c.code)
            put(c.code.lowercase(), c.code)
        }
        put("usa", "US"); put("united states", "US"); put("eeuu", "US"); put("ee.uu.", "US"); put("ee uu", "US")
        put("uk", "GB"); put("united kingdom", "GB"); put("england", "GB"); put("inglaterra", "GB"); put("escocia", "GB")
        put("spain", "ES"); put("brazil", "BR"); put("dominican republic", "DO"); put("rep dominicana", "DO"); put("rep. dominicana", "DO")
        put("puerto rico", "PR"); put("germany", "DE"); put("france", "FR"); put("italy", "IT")
        put("japan", "JP"); put("south korea", "KR"); put("korea", "KR"); put("corea", "KR")
        put("sweden", "SE"); put("norway", "NO"); put("finland", "FI"); put("denmark", "DK")
        put("russia", "RU"); put("poland", "PL"); put("ukraine", "UA"); put("netherlands", "NL"); put("holanda", "NL")
        put("switzerland", "CH"); put("belgium", "BE"); put("ireland", "IE"); put("new zealand", "NZ"); put("nueva zelanda", "NZ")
    }

    fun name(code: String?): String? = code?.uppercase()?.let { byCode[it]?.name ?: it }

    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.length == 2 && trimmed.all { it.isLetter() }) {
            val up = trimmed.uppercase()
            if (up == "UK") return "GB"
            return up
        }
        return byName[TextNorm.normalize(trimmed)]
    }
}

data class LanguageOption(val code: String, val name: String)

/** Catálogo de idiomas comunes y normalización. */
object Languages {
    val all: List<LanguageOption> = listOf(
        LanguageOption("es", "Español"),
        LanguageOption("en", "Inglés"),
        LanguageOption("pt", "Portugués"),
        LanguageOption("fr", "Francés"),
        LanguageOption("it", "Italiano"),
        LanguageOption("qu", "Quechua"),
        LanguageOption("ko", "Coreano"),
        LanguageOption("ja", "Japonés"),
        LanguageOption("de", "Alemán"),
        LanguageOption("instrumental", "Instrumental"),
    )

    private val byCode = all.associateBy { it.code }
    private val aliases: Map<String, String> = buildMap {
        all.forEach { l ->
            put(l.code, l.code)
            put(TextNorm.normalize(l.name), l.code)
        }
        put("spanish", "es"); put("castellano", "es"); put("spa", "es")
        put("english", "en"); put("eng", "en")
        put("portuguese", "pt"); put("por", "pt")
        put("french", "fr"); put("fra", "fr")
        put("italian", "it"); put("ita", "it")
        put("quechua", "qu"); put("que", "qu")
        put("korean", "ko"); put("japanese", "ja"); put("german", "de")
        put("inst", "instrumental"); put("sin letra", "instrumental")
    }

    fun name(code: String?): String? = code?.lowercase()?.let { byCode[it]?.name ?: it }

    fun normalize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return aliases[TextNorm.normalize(raw)]
    }
}
