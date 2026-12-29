package com.midj.core.filter

import com.midj.core.Taxonomy
import com.midj.core.TextNorm
import com.midj.core.classify.DataSource

/**
 * Motor de filtros exactos sin conexión (Fases 3, 4 y 5).
 * Lógica: OR dentro de la misma fila (ej. varios géneros, países o estados de ánimo)
 * y AND entre filas distintas. Sin resultados devuelve lista vacía (nunca rellena).
 */
object FilterEngine {

    fun filter(
        tracks: List<FilterableTrack>,
        filter: DjFilter,
        exclusions: List<ExclusionRule>,
        todayIso: String,
    ): List<FilterableTrack> {
        val activeExclusions = exclusions.filter { it.isActiveOn(todayIso) }
        val exclTrackIds = activeExclusions.filter { it.type == ExclusionType.TRACK }
            .mapNotNull { it.value.toLongOrNull() }.toSet()
        val exclArtists = activeExclusions.filter { it.type == ExclusionType.ARTIST }
            .map { TextNorm.normalize(it.value) }.toSet() + filter.excludeArtists
        val exclAlbums = activeExclusions.filter { it.type == ExclusionType.ALBUM }
            .map { TextNorm.normalize(it.value) }.toSet()
        val exclGenres = activeExclusions.filter { it.type == ExclusionType.GENRE }
            .map { it.value }.toSet() + filter.excludeGenres
        val exclSubgenres = filter.excludeSubgenres
        val freeText = filter.freeText?.let(TextNorm::normalize)?.takeIf { it.isNotBlank() }
        val yearParsed = if (filter.yearExpression.isNotBlank()) YearRangeParser.parse(filter.yearExpression) else null

        return tracks.filter { t ->
            // 1. Exclusiones (persistentes + "sin ...")
            if (t.trackId in exclTrackIds) return@filter false
            if (exclArtists.isNotEmpty() && matchesAnyArtist(t.allArtistsNormalized, exclArtists)) return@filter false
            if (exclAlbums.isNotEmpty() && t.album != null && TextNorm.normalize(t.album) in exclAlbums) return@filter false
            if (exclGenres.any { g -> Taxonomy.matches(t.genres, t.subgenres, genreFilter = g) }) return@filter false
            if (exclSubgenres.any { s -> s in t.subgenres }) return@filter false

            // 2. Estado de ánimo (OR dentro de la fila)
            if (filter.moods.isNotEmpty()) {
                if (filter.moods.none { it in t.moods }) return@filter false
            }

            // 3. Géneros (OR dentro de la fila; incluyen subgéneros y fusiones)
            if (filter.genres.isNotEmpty()) {
                val ok = filter.genres.any { g -> Taxonomy.matches(t.genres, t.subgenres, genreFilter = g) }
                if (!ok) return@filter false
            }

            // 4. Subgéneros (OR dentro de la fila)
            if (filter.subgenres.isNotEmpty()) {
                val ok = filter.subgenres.any { s -> s in t.subgenres }
                if (!ok) return@filter false
            }

            // 4b. Artistas (OR entre artistas seleccionados, AND con los demás filtros)
            if (filter.artists.isNotEmpty()) {
                val ok = filter.artists.any { a -> a in t.allArtistsNormalized }
                if (!ok) return@filter false
            }

            // 5. País (OR dentro de la fila; solo si confirmado)
            if (filter.countries.isNotEmpty()) {
                if (t.country == null || t.country !in filter.countries) return@filter false
            }

            // 6. Idioma (OR dentro de la fila)
            if (filter.languages.isNotEmpty()) {
                if (t.language == null || t.language !in filter.languages) return@filter false
            }

            // 7. Década (OR dentro de la fila)
            if (filter.decades.isNotEmpty()) {
                if (t.decade == null || t.decade !in filter.decades) return@filter false
            }

            // 7b. Años exactos / rangos tipo impresora (ej. 1985; 1990-1998)
            if (yearParsed != null && yearParsed.isValid && !yearParsed.isEmpty) {
                if (!yearParsed.matches(t.year)) return@filter false
            }

            // 8. Origen / Por revisar (OR dentro de la fila)
            if (filter.origins.isNotEmpty()) {
                val ok = filter.origins.any { origin -> matchesOrigin(t, origin) }
                if (!ok) return@filter false
            }

            // 9. Texto libre restante
            if (freeText != null) {
                val ok = t.allArtistsNormalized.any { it.contains(freeText) } ||
                    TextNorm.normalize(t.artistDisplay).contains(freeText) ||
                    TextNorm.normalize(t.title).contains(freeText) ||
                    (t.album != null && TextNorm.normalize(t.album).contains(freeText))
                if (!ok) return@filter false
            }

            true
        }
    }

    internal fun matchesOrigin(t: FilterableTrack, origin: OriginFilter): Boolean = when (origin) {
        OriginFilter.MANUAL -> DataSource.MANUAL in t.sources
        OriginFilter.TAG -> DataSource.TAG in t.sources
        OriginFilter.RULES -> DataSource.RULES in t.sources
        OriginFilter.MUSICBRAINZ -> DataSource.MUSICBRAINZ in t.sources
        OriginFilter.DEEZER -> DataSource.DEEZER in t.sources
        OriginFilter.ITUNES -> DataSource.ITUNES in t.sources
        OriginFilter.WIKIDATA -> DataSource.WIKIDATA in t.sources
        OriginFilter.AI -> DataSource.AI in t.sources
        OriginFilter.NEEDS_REVIEW -> t.needsReview
    }

    private fun matchesAnyArtist(trackArtists: Set<String>, excluded: Set<String>): Boolean =
        excluded.any { ex -> trackArtists.any { a -> a == ex || a.contains(ex) } }
}
