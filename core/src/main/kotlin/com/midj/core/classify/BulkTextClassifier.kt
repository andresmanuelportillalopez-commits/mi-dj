package com.midj.core.classify

import com.midj.core.Taxonomy
import com.midj.core.TextNorm

/**
 * Datos mínimos de un artista para generar la lista compacta de exportación hacia IA.
 */
data class BulkArtistExportItem(
    val artistId: Long,
    val artistName: String,
    val sampleTitles: List<String>,
    val isIncomplete: Boolean,
)

enum class BulkExportMode(val label: String) {
    ALL("Todos los artistas"),
    INCOMPLETE_ONLY("Solo artistas incompletos / sin clasificar"),
}

/**
 * Regla parseada de una línea del formato texto plano:
 *  - Por artista:   `Artista | Género | Subgénero | País | Idioma | Estado de ánimo`
 *  - Por canción:   `Artista :: Título | Género | Subgénero | País | Idioma | Estado de ánimo`
 * Un campo `null` significa vacío o `-` (no modifica ese campo).
 */
data class BulkParsedEntry(
    val lineNumber: Int,
    val rawLine: String,
    val artistRaw: String,
    val trackTitleRaw: String?,
    val genres: List<String>?,
    val subgenres: List<String>?,
    val country: String?,
    val language: String?,
    val moods: List<String>?,
) {
    val isTrackException: Boolean get() = trackTitleRaw != null
}

data class BulkLineIssue(
    val lineNumber: Int,
    val message: String,
    val isBlocking: Boolean,
)

data class BulkParseOutput(
    val entries: List<BulkParsedEntry>,
    val issues: List<BulkLineIssue>,
)

/** Catálogo en memoria de la biblioteca local para emparejar y generar la vista previa cero errores. */
data class BulkCatalogArtist(
    val artistId: Long,
    val name: String,
    val hasManualCountry: Boolean,
)

data class BulkCatalogTrack(
    val trackId: Long,
    val title: String,
    val mainArtistId: Long?,
    val mainArtistName: String,
    val allArtistIds: Set<Long>,
    val hasManualGenres: Boolean,
    val hasManualLanguage: Boolean,
    val hasManualMoods: Boolean,
)

data class BulkLibraryCatalog(
    val artists: List<BulkCatalogArtist>,
    val tracks: List<BulkCatalogTrack>,
)

data class ResolvedArtistRule(
    val artistId: Long,
    val artistName: String,
    val country: String?,
    val genres: List<String>?,
    val subgenres: List<String>?,
    val language: String?,
    val moods: List<String>?,
)

data class ResolvedTrackException(
    val trackId: Long,
    val artistId: Long?,
    val title: String,
    val country: String?,
    val genres: List<String>?,
    val subgenres: List<String>?,
    val language: String?,
    val moods: List<String>?,
)

/**
 * Vista previa obligatoria antes de escribir en Room.
 */
data class BulkImportPreview(
    val totalInputEntries: Int,
    val matchedArtistCount: Int,
    val matchedTrackCount: Int,
    val trackExceptionCount: Int,
    val skippedManualTracks: Int,
    val skippedManualArtists: Int,
    val artistRules: List<ResolvedArtistRule>,
    val trackExceptions: List<ResolvedTrackException>,
    val issues: List<BulkLineIssue>,
    /** Todas las pistas que coincidieron con artistas o excepciones importadas (para desmarcar «Por revisar»). */
    val matchedTrackIds: Set<Long> = emptySet(),
) {
    val hasApplicableChanges: Boolean
        get() = artistRules.isNotEmpty() || trackExceptions.isNotEmpty()
}

/**
 * Exportador e Importador inteligente en texto plano (Fase 6, 100 % offline).
 */
object BulkTextClassifier {

    /**
     * Genera la lista compacta para pegar en cualquier IA:
     *   `Antologia (ej: Niña, Noche)`
     *   `3 Doors Down (ej: Here Without You)`
     */
    fun exportCompactArtistList(
        artists: List<BulkArtistExportItem>,
        mode: BulkExportMode,
    ): String {
        val filtered = when (mode) {
            BulkExportMode.ALL -> artists
            BulkExportMode.INCOMPLETE_ONLY -> artists.filter { it.isIncomplete }
        }
        return filtered
            .distinctBy { BulkTextParser.looseKey(it.artistName).ifEmpty { it.artistId.toString() } }
            .sortedBy { TextNorm.normalize(it.artistName) }
            .joinToString("\n") { item ->
                val samples = item.sampleTitles
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { TextNorm.normalize(it) }
                    .take(2)
                if (samples.isEmpty()) item.artistName.trim()
                else "${item.artistName.trim()} (ej: ${samples.joinToString(", ")})"
            }
    }

    /**
     * Analiza el texto pegado, empareja contra la biblioteca local (normalizando tildes,
     * mayúsculas, signos y espacios) y produce la vista previa obligatoria.
     */
    fun previewImport(
        rawText: String,
        catalog: BulkLibraryCatalog,
        overwriteManual: Boolean,
    ): BulkImportPreview {
        val parsed = BulkTextParser.parse(rawText)
        val issues = ArrayList<BulkLineIssue>(parsed.issues)

        val artistsByKey = catalog.artists.groupBy { BulkTextParser.looseKey(it.name) }
        val tracksByArtistId = catalog.tracks.filter { it.mainArtistId != null }.groupBy { it.mainArtistId!! }
        val allTracksByArtistAndTitle = catalog.tracks.groupBy {
            BulkTextParser.looseKey(it.mainArtistName) + "::" + BulkTextParser.looseKey(it.title)
        }
        val artistsById = catalog.artists.associateBy { it.artistId }

        val artistRulesById = LinkedHashMap<Long, ResolvedArtistRule>()
        val trackExceptionsById = LinkedHashMap<Long, ResolvedTrackException>()
        var skippedManualArtists = 0

        for (entry in parsed.entries) {
            val aKey = BulkTextParser.looseKey(entry.artistRaw)
            if (!entry.isTrackException) {
                val matches = artistsByKey[aKey].orEmpty()
                if (matches.isEmpty()) {
                    issues += BulkLineIssue(
                        entry.lineNumber,
                        "Artista no encontrado en tu biblioteca: «${entry.artistRaw}»",
                        isBlocking = false,
                    )
                    continue
                }
                for (artist in matches) {
                    val countryToApply = if (entry.country != null && (!artist.hasManualCountry || overwriteManual)) {
                        entry.country
                    } else {
                        if (entry.country != null && artist.hasManualCountry && !overwriteManual) {
                            skippedManualArtists++
                        }
                        null
                    }
                    val prev = artistRulesById[artist.artistId]
                    artistRulesById[artist.artistId] = ResolvedArtistRule(
                        artistId = artist.artistId,
                        artistName = artist.name,
                        country = countryToApply ?: prev?.country,
                        genres = entry.genres ?: prev?.genres,
                        subgenres = entry.subgenres ?: prev?.subgenres,
                        language = entry.language ?: prev?.language,
                        moods = entry.moods ?: prev?.moods,
                    )
                }
            } else {
                val tKey = BulkTextParser.looseKey(entry.trackTitleRaw!!)
                val matchedTracks = resolveTracksForException(
                    aKey = aKey,
                    tKey = tKey,
                    artistsByKey = artistsByKey,
                    tracksByArtistId = tracksByArtistId,
                    allTracksByArtistAndTitle = allTracksByArtistAndTitle,
                    catalog = catalog,
                )
                if (matchedTracks.isEmpty()) {
                    issues += BulkLineIssue(
                        entry.lineNumber,
                        "Canción no encontrada en tu biblioteca: «${entry.artistRaw} :: ${entry.trackTitleRaw}»",
                        isBlocking = false,
                    )
                    continue
                }
                for (tr in matchedTracks) {
                    val artistInfo = tr.mainArtistId?.let { artistsById[it] }
                    val countryToApply = if (entry.country != null &&
                        (artistInfo == null || !artistInfo.hasManualCountry || overwriteManual)
                    ) entry.country else null
                    val prev = trackExceptionsById[tr.trackId]
                    trackExceptionsById[tr.trackId] = ResolvedTrackException(
                        trackId = tr.trackId,
                        artistId = tr.mainArtistId,
                        title = tr.title,
                        country = countryToApply ?: prev?.country,
                        genres = entry.genres ?: prev?.genres,
                        subgenres = entry.subgenres ?: prev?.subgenres,
                        language = entry.language ?: prev?.language,
                        moods = entry.moods ?: prev?.moods,
                    )
                }
            }
        }

        // Calcular exactamente cuántas canciones se verán afectadas (y cuántas se protegen por Manual).
        val affectedTrackIds = LinkedHashSet<Long>()
        val affectedArtistIds = LinkedHashSet<Long>()
        var skippedManualTracks = 0

        for ((aid, rule) in artistRulesById) {
            val artistTracks = tracksByArtistId[aid].orEmpty()
            var artistDidSomething = rule.country != null
            for (tr in artistTracks) {
                if (tr.trackId in trackExceptionsById) continue // La excepción por pista manda
                val wantsGenres = rule.genres != null || rule.subgenres != null
                val wantsLang = rule.language != null
                val wantsMoods = rule.moods != null
                val canGenres = wantsGenres && (!tr.hasManualGenres || overwriteManual)
                val canLang = wantsLang && (!tr.hasManualLanguage || overwriteManual)
                val canMoods = wantsMoods && (!tr.hasManualMoods || overwriteManual)
                val anyWanted = wantsGenres || wantsLang || wantsMoods
                val anyAllowed = canGenres || canLang || canMoods
                if (anyAllowed || rule.country != null) {
                    affectedTrackIds += tr.trackId
                    artistDidSomething = true
                }
                if (anyWanted && !anyAllowed) {
                    skippedManualTracks++
                }
            }
            if (artistDidSomething) affectedArtistIds += aid
        }

        val tracksById = catalog.tracks.associateBy { it.trackId }
        val effectiveExceptions = ArrayList<ResolvedTrackException>()
        for ((tid, ex) in trackExceptionsById) {
            val tr = tracksById[tid] ?: continue
            val wantsGenres = ex.genres != null || ex.subgenres != null
            val wantsLang = ex.language != null
            val wantsMoods = ex.moods != null
            val canGenres = wantsGenres && (!tr.hasManualGenres || overwriteManual)
            val canLang = wantsLang && (!tr.hasManualLanguage || overwriteManual)
            val canMoods = wantsMoods && (!tr.hasManualMoods || overwriteManual)
            if (canGenres || canLang || canMoods || ex.country != null) {
                affectedTrackIds += tid
                ex.artistId?.let { affectedArtistIds += it }
                effectiveExceptions += ex.copy(
                    genres = if (canGenres) ex.genres else null,
                    subgenres = if (canGenres) ex.subgenres else null,
                    language = if (canLang) ex.language else null,
                    moods = if (canMoods) ex.moods else null,
                )
            } else if (wantsGenres || wantsLang || wantsMoods) {
                skippedManualTracks++
            }
        }

        val allMatchedTrackIds = LinkedHashSet<Long>(affectedTrackIds)
        for (aid in artistRulesById.keys) {
            tracksByArtistId[aid].orEmpty().forEach { allMatchedTrackIds += it.trackId }
        }
        allMatchedTrackIds += trackExceptionsById.keys

        return BulkImportPreview(
            totalInputEntries = parsed.entries.size,
            matchedArtistCount = affectedArtistIds.size,
            matchedTrackCount = affectedTrackIds.size,
            trackExceptionCount = effectiveExceptions.size,
            skippedManualTracks = skippedManualTracks,
            skippedManualArtists = skippedManualArtists,
            artistRules = artistRulesById.values.filter { r ->
                r.country != null || r.genres != null || r.subgenres != null || r.language != null || r.moods != null
            },
            trackExceptions = effectiveExceptions,
            issues = issues,
            matchedTrackIds = allMatchedTrackIds,
        )
    }

    /**
     * Limpia la bandera «Por revisar» de una clasificación cuando la pista coincidió con la
     * importación `.txt` y el usuario dejó activado «Marcar canciones importadas como revisadas».
     */
    fun applyReviewState(
        classification: TrackClassification,
        importedTrackIds: Set<Long>,
        markAsReviewed: Boolean,
    ): TrackClassification {
        if (!markAsReviewed || classification.trackId !in importedTrackIds) return classification
        return classification.copy(reviewReasons = emptySet())
    }

    private fun resolveTracksForException(
        aKey: String,
        tKey: String,
        artistsByKey: Map<String, List<BulkCatalogArtist>>,
        tracksByArtistId: Map<Long, List<BulkCatalogTrack>>,
        allTracksByArtistAndTitle: Map<String, List<BulkCatalogTrack>>,
        catalog: BulkLibraryCatalog,
    ): List<BulkCatalogTrack> {
        // 1. Coincidencia directa por artista principal + título
        allTracksByArtistAndTitle["$aKey::$tKey"]?.takeIf { it.isNotEmpty() }?.let { return it }

        // 2. Coincidencia en pistas donde el artista sea principal o colaborador
        val matchedArtistIds = artistsByKey[aKey].orEmpty().map { it.artistId }.toSet()
        if (matchedArtistIds.isNotEmpty()) {
            val fromMain = matchedArtistIds.flatMap { tracksByArtistId[it].orEmpty() }
                .filter { BulkTextParser.looseKey(it.title) == tKey }
            if (fromMain.isNotEmpty()) return fromMain

            val fromAny = catalog.tracks.filter {
                it.allArtistIds.any { aid -> aid in matchedArtistIds } && BulkTextParser.looseKey(it.title) == tKey
            }
            if (fromAny.isNotEmpty()) return fromAny
        }

        return emptyList()
    }
}

/**
 * Parser tolerante para clasificación masiva en texto plano separado por `|`.
 */
object BulkTextParser {

    private val punctuationRegex = Regex("""[^\p{L}\p{N}\s]""")
    private val multiSpaceRegex = Regex("""\s+""")
    private val emptySentinels = setOf("", "-", "—", "–", "n/a", "na", "null", "ninguno", "sin cambios")

    /**
     * Normalización inteligente para emparejar nombres:
     * quita tildes, pasa a minúsculas, ignora signos de puntuación y colapsa espacios extra.
     */
    fun looseKey(raw: String): String {
        val base = TextNorm.normalize(raw)
        return base.replace(punctuationRegex, " ").replace(multiSpaceRegex, " ").trim()
    }

    fun parse(rawText: String): BulkParseOutput {
        val entries = ArrayList<BulkParsedEntry>()
        val issues = ArrayList<BulkLineIssue>()

        val lines = rawText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for ((idx, originalLine) in lines.withIndex()) {
            val lineNum = idx + 1
            val trimmed = originalLine.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("#") || trimmed.startsWith("//") || trimmed.startsWith("```")) continue

            // Ignora fila de encabezado si la IA pegó "Artista | Género | Subgénero | País | Idioma | Estado de ánimo"
            if (isHeaderLine(trimmed)) continue

            if ('|' !in trimmed) {
                issues += BulkLineIssue(lineNum, "Falta separador «|»: «${trimmed.take(50)}»", isBlocking = true)
                continue
            }

            // Toleramos barras iniciales/finales si la IA devolvió una tabla Markdown (`| Artista | ... |`)
            val cleanLine = trimmed.removePrefix("|").removeSuffix("|")
            val cols = cleanLine.split('|').map { it.trim() }
            // Ignora separadores de tabla Markdown (`---|---|---`)
            if (cols.all { it.isNotEmpty() && it.all { ch -> ch == '-' || ch == ':' } }) continue

            val targetCol = cols.getOrNull(0).orEmpty().trim()
            if (targetCol.isEmpty()) {
                issues += BulkLineIssue(lineNum, "Falta nombre de artista antes del primer «|».", isBlocking = true)
                continue
            }

            // ¿Es excepción por canción (`Artista :: Título`) o regla por artista?
            val (artistRaw, titleRaw) = if ("::" in targetCol) {
                val parts = targetCol.split("::", limit = 2)
                val a = parts[0].trim()
                val t = parts[1].trim()
                if (a.isEmpty() || t.isEmpty()) {
                    issues += BulkLineIssue(
                        lineNum,
                        "Excepción «Artista :: Título» incompleta: «$targetCol»",
                        isBlocking = true,
                    )
                    continue
                }
                a to t
            } else {
                // Si la IA dejó el paréntesis de ejemplo "(ej: ...)" pegado al artista, lo limpiamos.
                val cleanedArtist = targetCol.replace(Regex("""\s*\(ej:.*\)$""", RegexOption.IGNORE_CASE), "").trim()
                cleanedArtist to null
            }

            val genreCol = cols.getOrNull(1).orEmpty()
            val subgenreCol = cols.getOrNull(2).orEmpty()
            val countryCol = cols.getOrNull(3).orEmpty()
            val languageCol = cols.getOrNull(4).orEmpty()
            val moodCol = cols.getOrNull(5).orEmpty()

            val genresOut = LinkedHashSet<String>()
            val subgenresOut = LinkedHashSet<String>()
            var hasGenreInput = false
            var hasSubgenreInput = false

            // Columna 2: Género(s)
            if (!isEmptyField(genreCol)) {
                hasGenreInput = true
                for (tok in splitMulti(genreCol)) {
                    val m = Taxonomy.matchTag(tok)
                    when {
                        m.genreId != null -> {
                            genresOut += m.genreId
                            if (m.subgenreId != null) subgenresOut += m.subgenreId
                        }
                        m.subgenreId != null -> {
                            subgenresOut += m.subgenreId
                            Taxonomy.parentOf(m.subgenreId)?.let { genresOut += it }
                        }
                        else -> {
                            issues += BulkLineIssue(
                                lineNum,
                                "Género fuera de taxonomía en «$artistRaw»: «$tok»",
                                isBlocking = false,
                            )
                        }
                    }
                }
            }

            // Columna 3: Subgénero(s)
            if (!isEmptyField(subgenreCol)) {
                hasSubgenreInput = true
                for (tok in splitMulti(subgenreCol)) {
                    val m = Taxonomy.matchTag(tok)
                    when {
                        m.subgenreId != null -> {
                            subgenresOut += m.subgenreId
                            Taxonomy.parentOf(m.subgenreId)?.let { genresOut += it }
                        }
                        m.genreId != null -> {
                            // Si pusieron un género principal en la columna de subgénero, lo aceptamos sin inventar subgénero.
                            genresOut += m.genreId
                        }
                        else -> {
                            issues += BulkLineIssue(
                                lineNum,
                                "Subgénero fuera de taxonomía en «$artistRaw»: «$tok»",
                                isBlocking = false,
                            )
                        }
                    }
                }
            }

            // Columna 4: País
            val country: String? = if (isEmptyField(countryCol)) null else {
                val c = Countries.normalize(countryCol)
                if (c == null) {
                    issues += BulkLineIssue(lineNum, "País no reconocido en «$artistRaw»: «$countryCol»", isBlocking = false)
                }
                c
            }

            // Columna 5: Idioma
            val language: String? = if (isEmptyField(languageCol)) null else {
                val l = Languages.normalize(languageCol)
                if (l == null) {
                    issues += BulkLineIssue(lineNum, "Idioma no reconocido en «$artistRaw»: «$languageCol»", isBlocking = false)
                }
                l
            }

            // Columna 6: Estado(s) de ánimo
            val moodsOut = LinkedHashSet<String>()
            var hasMoodInput = false
            if (!isEmptyField(moodCol)) {
                hasMoodInput = true
                for (tok in splitMulti(moodCol)) {
                    val mood = Mood.parse(tok)
                    if (mood != null) {
                        moodsOut += mood.id
                    } else {
                        issues += BulkLineIssue(
                            lineNum,
                            "Estado de ánimo fuera de los 5 bloques en «$artistRaw»: «$tok»",
                            isBlocking = false,
                        )
                    }
                }
            }

            val finalGenres = if ((hasGenreInput || hasSubgenreInput) && genresOut.isNotEmpty()) genresOut.toList() else null
            val finalSubs = if ((hasGenreInput || hasSubgenreInput) && subgenresOut.isNotEmpty()) subgenresOut.toList() else null
            val finalMoods = if (hasMoodInput && moodsOut.isNotEmpty()) moodsOut.toList() else null

            if (finalGenres == null && finalSubs == null && country == null && language == null && finalMoods == null) {
                issues += BulkLineIssue(
                    lineNum,
                    "Sin campos válidos para aplicar en «$artistRaw».",
                    isBlocking = false,
                )
                continue
            }

            entries += BulkParsedEntry(
                lineNumber = lineNum,
                rawLine = trimmed,
                artistRaw = artistRaw,
                trackTitleRaw = titleRaw,
                genres = finalGenres,
                subgenres = finalSubs,
                country = country,
                language = language,
                moods = finalMoods,
            )
        }

        return BulkParseOutput(entries, issues)
    }

    private fun isEmptyField(s: String): Boolean =
        TextNorm.normalize(s) in emptySentinels

    private fun splitMulti(raw: String): List<String> =
        raw.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() && !isEmptyField(it) }

    private fun isHeaderLine(line: String): Boolean {
        val norm = TextNorm.normalize(line.removePrefix("|").removeSuffix("|"))
        val parts = norm.split('|').map { it.trim() }
        return parts.size >= 3 &&
            parts[0] in setOf("artista", "artist", "artista / cancion", "artista :: titulo") &&
            parts[1] in setOf("genero", "genre", "generos")
    }
}
