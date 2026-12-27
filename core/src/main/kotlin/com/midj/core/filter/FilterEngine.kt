package com.midj.core.filter

import com.midj.core.Taxonomy
import com.midj.core.TextNorm
import com.midj.core.classify.DataSource

/**
 * Motor de filtros exactos sin conexión (Fase 3).
 * Reglas:
 *  - "cumbia" → cumbia y todos sus subgéneros (chicha incluida), de cualquier país.
 *  - "cumbia peruana" → solo país PE confirmado.
 *  - "chicha" → solo subgénero chicha.
 *  - "salsa sin Marc Anthony" → excluye canciones donde aparezca como principal O como colaborador.
 *  - Exclusiones activas (por hoy hasta medianoche, o para siempre) se aplican siempre.
 *  - Sin resultados → devuelve lista vacía; NUNCA rellena con otras canciones.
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

        return tracks.filter { t ->
            // 1. Exclusiones (persistentes + "sin ...")
            if (t.trackId in exclTrackIds) return@filter false
            if (exclArtists.isNotEmpty() && matchesAnyArtist(t.allArtistsNormalized, exclArtists)) return@filter false
            if (exclAlbums.isNotEmpty() && t.album != null && TextNorm.normalize(t.album) in exclAlbums) return@filter false
            if (exclGenres.any { g -> Taxonomy.matches(t.genres, t.subgenres, genreFilter = g) }) return@filter false
            if (exclSubgenres.any { s -> s in t.subgenres }) return@filter false

            // 2. Géneros (incluyen todos sus subgéneros y fusiones)
            if (filter.genres.isNotEmpty()) {
                val ok = filter.genres.any { g -> Taxonomy.matches(t.genres, t.subgenres, genreFilter = g) }
                if (!ok) return@filter false
            }

            // 3. Subgéneros (exactos)
            if (filter.subgenres.isNotEmpty()) {
                val ok = filter.subgenres.any { s -> s in t.subgenres }
                if (!ok) return@filter false
            }

            // 4. País (solo si confirmado)
            if (filter.countries.isNotEmpty()) {
                if (t.country == null || t.country !in filter.countries) return@filter false
            }

            // 5. Idioma
            if (filter.languages.isNotEmpty()) {
                if (t.language == null || t.language !in filter.languages) return@filter false
            }

            // 6. Década
            if (filter.decades.isNotEmpty()) {
                if (t.decade == null || t.decade !in filter.decades) return@filter false
            }

            // 7. Origen / Por revisar
            if (filter.origins.isNotEmpty()) {
                val ok = filter.origins.any { origin ->
                    when (origin) {
                        OriginFilter.MANUAL -> DataSource.MANUAL in t.sources
                        OriginFilter.TAG -> DataSource.TAG in t.sources
                        OriginFilter.MUSICBRAINZ -> DataSource.MUSICBRAINZ in t.sources
                        OriginFilter.DEEZER -> DataSource.DEEZER in t.sources
                        OriginFilter.ITUNES -> DataSource.ITUNES in t.sources
                        OriginFilter.WIKIDATA -> DataSource.WIKIDATA in t.sources
                        OriginFilter.AI -> DataSource.AI in t.sources
                        OriginFilter.NEEDS_REVIEW -> t.needsReview
                    }
                }
                if (!ok) return@filter false
            }

            // 8. Texto libre restante (artista, título o álbum)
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

    private fun matchesAnyArtist(trackArtists: Set<String>, excluded: Set<String>): Boolean =
        excluded.any { ex -> trackArtists.any { a -> a == ex || a.contains(ex) } }
}
