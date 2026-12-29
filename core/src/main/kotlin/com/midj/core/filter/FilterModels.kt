package com.midj.core.filter

import com.midj.core.classify.DataSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class ExclusionType(val label: String) {
    TRACK("Canción"),
    ARTIST("Artista"),
    ALBUM("Álbum"),
    GENRE("Género"),
}

enum class ExclusionScope(val label: String) {
    TODAY("Por hoy"),
    FOREVER("Para siempre"),
}

data class ExclusionRule(
    val id: Long = 0,
    val type: ExclusionType,
    /** trackId (para TRACK), nombre normalizado (ARTIST/ALBUM) o genreId (GENRE). */
    val value: String,
    val displayName: String,
    val scope: ExclusionScope,
    /** Fecha local YYYY-MM-DD en la que se creó (para caducar a medianoche si es TODAY). */
    val activeDate: String,
) {
    fun isActiveOn(todayIso: String): Boolean =
        scope == ExclusionScope.FOREVER || activeDate == todayIso
}

enum class OriginFilter(val label: String) {
    MANUAL("Manual"),
    TAG("Etiqueta"),
    RULES("Reglas"),
    MUSICBRAINZ("MusicBrainz"),
    DEEZER("Deezer"),
    ITUNES("iTunes"),
    WIKIDATA("Wikidata"),
    AI("IA"),
    NEEDS_REVIEW("Por revisar"),
}

@Serializable
data class DjFilter(
    val moods: Set<String> = emptySet(),
    val genres: Set<String> = emptySet(),
    val subgenres: Set<String> = emptySet(),
    val artists: Set<String> = emptySet(),
    val countries: Set<String> = emptySet(),
    val languages: Set<String> = emptySet(),
    val decades: Set<Int> = emptySet(),
    val yearExpression: String = "",
    val origins: Set<OriginFilter> = emptySet(),
    val excludeArtists: Set<String> = emptySet(),
    val excludeGenres: Set<String> = emptySet(),
    val excludeSubgenres: Set<String> = emptySet(),
    val freeText: String? = null,
    val rawQuery: String = "",
) {
    val isEmpty: Boolean
        get() = moods.isEmpty() && genres.isEmpty() && subgenres.isEmpty() && artists.isEmpty() &&
            countries.isEmpty() && languages.isEmpty() && decades.isEmpty() &&
            yearExpression.isBlank() && origins.isEmpty() &&
            excludeArtists.isEmpty() && excludeGenres.isEmpty() && excludeSubgenres.isEmpty() &&
            freeText.isNullOrBlank()

    fun mergeWith(other: DjFilter): DjFilter = DjFilter(
        moods = moods + other.moods,
        genres = genres + other.genres,
        subgenres = subgenres + other.subgenres,
        artists = artists + other.artists,
        countries = countries + other.countries,
        languages = languages + other.languages,
        decades = decades + other.decades,
        yearExpression = listOf(yearExpression.trim(), other.yearExpression.trim())
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("; "),
        origins = origins + other.origins,
        excludeArtists = excludeArtists + other.excludeArtists,
        excludeGenres = excludeGenres + other.excludeGenres,
        excludeSubgenres = excludeSubgenres + other.excludeSubgenres,
        freeText = listOfNotNull(freeText?.takeIf { it.isNotBlank() }, other.freeText?.takeIf { it.isNotBlank() })
            .joinToString(" ").ifBlank { null },
        rawQuery = rawQuery.ifBlank { other.rawQuery },
    )
}

object DjFilterCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    fun encode(f: DjFilter): String = json.encodeToString(f)
    fun decode(raw: String): DjFilter = runCatching { json.decodeFromString<DjFilter>(raw) }.getOrDefault(DjFilter())
}

/** Proyección pura de una canción lista para filtrarse y calcular facetas sin Android. */
data class FilterableTrack(
    val trackId: Long,
    val title: String,
    val album: String?,
    val artistDisplay: String,
    /** Todos los artistas normalizados (principales Y colaboradores FEAT). */
    val allArtistsNormalized: Set<String>,
    val genres: Set<String>,
    val subgenres: Set<String>,
    val moods: Set<String> = emptySet(),
    val country: String?,
    val language: String?,
    val decade: Int?,
    val sources: Set<DataSource>,
    val needsReview: Boolean,
    /** Mapa normalizado → nombre legible del artista para chips de la fila «Artistas». */
    val artistDisplayByNorm: Map<String, String> = emptyMap(),
    /** Año exacto de lanzamiento (si existe), usado por el selector de años tipo impresora. */
    val year: Int? = null,
)
