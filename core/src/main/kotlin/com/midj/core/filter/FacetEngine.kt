package com.midj.core.filter

import com.midj.core.Taxonomy
import com.midj.core.classify.Countries
import com.midj.core.classify.Languages
import com.midj.core.classify.Mood

data class FacetItem<T>(
    val value: T,
    val label: String,
    val count: Int,
)

/**
 * Facetas vivas de 3 niveles para «Mi DJ» (100 % sin conexión, cero chips vacíos):
 *  - Nivel 1: Estados de ánimo + Géneros principales.
 *  - Nivel 2 (contextual): Subgéneros solo cuando hay 1 o más géneros seleccionados.
 *  - Nivel 3 (Más filtros): País, Idioma, Década y Origen.
 *
 * Cada fila se calcula aplicando TODOS los filtros activos EXCEPTO los de esa misma fila,
 * para mantener lógica OR dentro de cada fila y AND entre filas distintas.
 */
data class FacetState(
    val moods: List<FacetItem<String>>,
    val genres: List<FacetItem<String>>,
    val subgenres: List<FacetItem<String>>,
    val countries: List<FacetItem<String>>,
    val languages: List<FacetItem<String>>,
    val decades: List<FacetItem<Int>>,
    val origins: List<FacetItem<OriginFilter>>,
)

object FacetEngine {

    fun compute(
        tracks: List<FilterableTrack>,
        filter: DjFilter,
        exclusions: List<ExclusionRule>,
        todayIso: String,
    ): FacetState {
        // Nivel 1a: Estado de ánimo (ignora filter.moods para permitir OR dentro de la fila)
        val moodPool = FilterEngine.filter(tracks, filter.copy(moods = emptySet()), exclusions, todayIso)
        val moods = Mood.entries.mapNotNull { m ->
            val count = moodPool.count { m.id in it.moods }
            if (count > 0 || m.id in filter.moods) FacetItem(m.id, m.label, count) else null
        }.sortedWith(compareByDescending<FacetItem<String>> { it.count }.thenBy { it.label })

        // Nivel 1b: Géneros (ignora filter.genres y filter.subgenres para permitir OR dentro de Géneros)
        val genrePool = FilterEngine.filter(tracks, filter.copy(genres = emptySet(), subgenres = emptySet()), exclusions, todayIso)
        val genres = Taxonomy.genres.mapNotNull { g ->
            val count = genrePool.count { Taxonomy.matches(it.genres, it.subgenres, genreFilter = g.id) }
            if (count > 0 || g.id in filter.genres) FacetItem(g.id, g.name, count) else null
        }.sortedWith(compareByDescending<FacetItem<String>> { it.count }.thenBy { it.label })

        // Nivel 2: Subgéneros contextuales — SOLO visibles cuando hay 1 o más géneros seleccionados.
        val subgenres = if (filter.genres.isEmpty()) {
            emptyList()
        } else {
            val subPool = FilterEngine.filter(tracks, filter.copy(subgenres = emptySet()), exclusions, todayIso)
            val candidateSubs = filter.genres.mapNotNull { Taxonomy.genre(it) }
                .flatMap { it.subgenres }
                .distinctBy { it.id }
            candidateSubs.mapNotNull { s ->
                val count = subPool.count { s.id in it.subgenres }
                if (count > 0 || s.id in filter.subgenres) FacetItem(s.id, s.name, count) else null
            }.sortedWith(compareByDescending<FacetItem<String>> { it.count }.thenBy { it.label })
        }

        // Nivel 3: Refinamiento fino (País, Idioma, Década, Origen)
        val countryPool = FilterEngine.filter(tracks, filter.copy(countries = emptySet()), exclusions, todayIso)
        val countryCounts = countryPool.mapNotNull { it.country }.groupingBy { it }.eachCount()
        val countryKeys = (countryCounts.keys + filter.countries).distinct()
        val countries = countryKeys.mapNotNull { code ->
            val count = countryCounts[code] ?: 0
            if (count > 0 || code in filter.countries) FacetItem(code, Countries.name(code) ?: code, count) else null
        }.sortedWith(compareByDescending<FacetItem<String>> { it.count }.thenBy { it.label })

        val langPool = FilterEngine.filter(tracks, filter.copy(languages = emptySet()), exclusions, todayIso)
        val langCounts = langPool.mapNotNull { it.language }.groupingBy { it }.eachCount()
        val langKeys = (langCounts.keys + filter.languages).distinct()
        val languages = langKeys.mapNotNull { code ->
            val count = langCounts[code] ?: 0
            if (count > 0 || code in filter.languages) FacetItem(code, Languages.name(code) ?: code, count) else null
        }.sortedWith(compareByDescending<FacetItem<String>> { it.count }.thenBy { it.label })

        val decPool = FilterEngine.filter(tracks, filter.copy(decades = emptySet()), exclusions, todayIso)
        val decCounts = decPool.mapNotNull { it.decade }.groupingBy { it }.eachCount()
        val decKeys = (decCounts.keys + filter.decades).distinct()
        val decades = decKeys.mapNotNull { dec ->
            val count = decCounts[dec] ?: 0
            if (count > 0 || dec in filter.decades) FacetItem(dec, "${dec}s", count) else null
        }.sortedWith(compareByDescending<FacetItem<Int>> { it.count }.thenByDescending { it.value })

        val originPool = FilterEngine.filter(tracks, filter.copy(origins = emptySet()), exclusions, todayIso)
        val origins = OriginFilter.entries.mapNotNull { o ->
            val count = originPool.count { FilterEngine.matchesOrigin(it, o) }
            if (count > 0 || o in filter.origins) FacetItem(o, o.label, count) else null
        }.sortedWith(compareByDescending<FacetItem<OriginFilter>> { it.count }.thenBy { it.label })

        return FacetState(
            moods = moods,
            genres = genres,
            subgenres = subgenres,
            countries = countries,
            languages = languages,
            decades = decades,
            origins = origins,
        )
    }
}
