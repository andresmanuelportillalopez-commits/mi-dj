package com.midj.core.classify

/** Origen de cada dato guardado (regla 7 + cascada gratuita Fase 4 + reglas Moods Fase 5). */
enum class DataSource(val label: String) {
    MANUAL("Manual"),
    TAG("Etiqueta"),
    RULES("Reglas"),
    MUSICBRAINZ("MusicBrainz"),
    DEEZER("Deezer"),
    ITUNES("iTunes"),
    WIKIDATA("Wikidata"),
    AI("IA"),
}

/** Motivos por los que una canción queda marcada en "Por revisar". */
enum class ReviewReason(val label: String) {
    NO_GENRE("Sin género confirmado"),
    TOO_GENERAL_GENRE("Género demasiado general"),
    MULTIPLE_ARTIST_GENRES("Artista con varios géneros"),
    CONFLICTING_GENRE("Géneros contradictorios"),
    NO_COUNTRY("Sin país del artista"),
    CONFLICTING_COUNTRY("País dudoso en MusicBrainz"),
    DECADE_REVIEW("Fecha dudosa / reedición"),
    LOW_AI_CONFIDENCE("Confianza baja de la IA"),
    AI_RATE_LIMITED("Límite de IA (429), pendiente"),
}

data class SourcedValue<T>(
    val value: T,
    val source: DataSource,
    val confidence: Float = 1.0f,
)

data class TrackInput(
    val trackId: Long,
    val title: String,
    val album: String?,
    val albumArtist: String?,
    val date: String?,
    val year: Int?,
    val decadeFromDate: Int?,
    val decadeConfirmed: Boolean,
    val decadeReview: String?,
    val tagGenres: List<String>,
    val isrc: String?,
    val mainArtistId: Long?,
    val mainArtistName: String?,
    val allArtists: List<String>,
)

/** Correcciones manuales por canción (regla 7: siempre ganan). */
data class ManualTrackOverride(
    val genres: List<String> = emptyList(),
    val subgenres: List<String> = emptyList(),
    val language: String? = null,
    val decade: Int? = null,
    val moods: List<String> = emptyList(),
) {
    val hasGenreOverride: Boolean get() = genres.isNotEmpty() || subgenres.isNotEmpty()
}

/** Corrección manual de país por artista (regla 2 y 7). */
data class ManualArtistOverride(
    val country: String? = null,
)

/** Datos obtenidos de MusicBrainz para la grabación (por ISRC). */
data class MbTrackInfo(
    val recordingGenres: List<String> = emptyList(),
    val mainArtistMbid: String? = null,
)

/** Evidencia externa gratuita de canción (Deezer / iTunes). */
data class ExternalTrackInfo(
    val deezerGenres: List<String> = emptyList(),
    val deezerYear: Int? = null,
    val itunesGenres: List<String> = emptyList(),
    val itunesYear: Int? = null,
)

/** Datos obtenidos de MusicBrainz y Wikidata para el artista (país y géneros). */
data class MbArtistInfo(
    val mbid: String? = null,
    val country: String? = null,
    val genres: List<String> = emptyList(),
    val ambiguous: Boolean = false,
    val wikidataCountry: String? = null,
    val wikidataGenres: List<String> = emptyList(),
    val wikidataEntityId: String? = null,
)

data class ArtistClassification(
    val artistId: Long,
    val mbid: String?,
    val country: SourcedValue<String>?,
    val mbGenres: List<String>,
    val ambiguous: Boolean,
    val wdCountry: String? = null,
    val wdGenres: List<String> = emptyList(),
    val wdEntityId: String? = null,
)

data class TrackClassification(
    val trackId: Long,
    val mainArtistId: Long?,
    val genres: List<SourcedValue<String>>,
    val subgenres: List<SourcedValue<String>>,
    val country: SourcedValue<String>?,
    val language: SourcedValue<String>?,
    val decade: SourcedValue<Int>?,
    val reviewReasons: Set<ReviewReason>,
    /** Candidatos de género detectados (p. ej. varios géneros del artista o en conflicto) para orientar a la IA. */
    val genreHints: List<String> = emptyList(),
    /** Estados de ánimo (Fase 5, 100 % gratis con origen Manual/Etiqueta/Reglas). */
    val moods: List<SourcedValue<String>> = emptyList(),
) {
    val needsReview: Boolean get() = reviewReasons.isNotEmpty()

    /**
     * Regla 4: canción "difícil" (candidata a Gemini solo si la IA está activa):
     * sin género, sin país, con género demasiado general, con varios géneros del artista o datos contradictorios.
     */
    val isDifficult: Boolean
        get() = ReviewReason.NO_GENRE in reviewReasons ||
            ReviewReason.TOO_GENERAL_GENRE in reviewReasons ||
            ReviewReason.MULTIPLE_ARTIST_GENRES in reviewReasons ||
            ReviewReason.CONFLICTING_GENRE in reviewReasons ||
            ReviewReason.NO_COUNTRY in reviewReasons ||
            ReviewReason.CONFLICTING_COUNTRY in reviewReasons
}
