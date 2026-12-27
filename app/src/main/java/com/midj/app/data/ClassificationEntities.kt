package com.midj.app.data

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.midj.core.classify.DataSource
import com.midj.core.classify.ReviewReason
import com.midj.core.classify.SourcedValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class StoredSourcedValue(
    val value: String,
    val source: String,
    val confidence: Float = 1.0f,
)

object SourcedJson {
    private val json = Json { ignoreUnknownKeys = true }

    fun encode(list: List<SourcedValue<String>>): String =
        json.encodeToString(list.map { StoredSourcedValue(it.value, it.source.name, it.confidence) })

    fun decode(raw: String?): List<SourcedValue<String>> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<StoredSourcedValue>>(raw).mapNotNull { s ->
                val src = runCatching { DataSource.valueOf(s.source) }.getOrNull() ?: return@mapNotNull null
                SourcedValue(s.value, src, s.confidence)
            }
        }.getOrDefault(emptyList())
    }

    fun decodeReasons(raw: String?): List<ReviewReason> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',').mapNotNull { token ->
            runCatching { ReviewReason.valueOf(token.trim()) }.getOrNull()
        }
    }
}

/** Clasificación resultante por canción con origen guardado para cada campo. */
@Entity(
    tableName = "track_classification",
    indices = [Index("needsReview"), Index("isDifficult")],
)
data class TrackClassificationEntity(
    @PrimaryKey val trackId: Long,
    val genresJson: String,
    val subgenresJson: String,
    val language: String?,
    val languageSource: String?,
    val decade: Int?,
    val decadeSource: String?,
    val country: String?,
    val countrySource: String?,
    /** Lista de ReviewReason.name separados por coma. Vacío si no requiere revisión. */
    val reviewReasons: String,
    val needsReview: Boolean,
    val isDifficult: Boolean,
    val updatedAt: Long,
    /** Resumen ligero del último análisis de esta canción. */
    val analysisLog: String? = null,
    /** Estados de ánimo (JSON de SourcedValue) con origen Manual/Etiqueta/Reglas. */
    @ColumnInfo(defaultValue = "[]") val moodsJson: String = "[]",
)

/** País y caché de MusicBrainz y Wikidata por artista (consultado una sola vez por artista). */
@Entity(tableName = "artist_classification")
data class ArtistClassificationEntity(
    @PrimaryKey val artistId: Long,
    val mbid: String?,
    val country: String?,
    val countrySource: String?,
    /** Géneros de MusicBrainz del artista, separados por '\u001F'. */
    val mbGenres: String,
    val mbAmbiguous: Boolean,
    val mbQueriedAt: Long,
    val wdCountry: String? = null,
    @ColumnInfo(defaultValue = "") val wdGenres: String = "",
    @ColumnInfo(defaultValue = "0") val wdQueriedAt: Long = 0L,
    val wdEntityId: String? = null,
)

/** Caché de MusicBrainz por canción (vía ISRC). */
@Entity(tableName = "mb_track_cache")
data class MbTrackCacheEntity(
    @PrimaryKey val trackId: Long,
    val recordingGenres: String,
    val mainArtistMbid: String?,
    val queriedAt: Long,
)

/** Caché gratuita de Deezer e iTunes por canción (Fase 4). */
@Entity(tableName = "external_track_cache")
data class ExternalTrackCacheEntity(
    @PrimaryKey val trackId: Long,
    val deezerGenres: String,
    val deezerYear: Int?,
    val deezerQueriedAt: Long,
    val itunesGenres: String,
    val itunesYear: Int?,
    val itunesQueriedAt: Long,
)

/** Correcciones manuales por canción (siempre ganan sobre reglas, MB e IA). */
@Entity(tableName = "track_manual")
data class TrackManualEntity(
    @PrimaryKey val trackId: Long,
    /** IDs de género separados por coma (vacío = sin override de género). */
    val genres: String,
    /** IDs de subgénero separados por coma. */
    val subgenres: String,
    val language: String?,
    val decade: Int?,
    val updatedAt: Long,
    /** IDs de estado de ánimo separados por coma (vacío = sin override manual). */
    @ColumnInfo(defaultValue = "") val moods: String = "",
)

/** Corrección manual de país por artista (siempre gana). */
@Entity(tableName = "artist_manual")
data class ArtistManualEntity(
    @PrimaryKey val artistId: Long,
    val country: String?,
    val updatedAt: Long,
)

/** Vista combinada canción + su clasificación actual (para biblioteca, Mi DJ y Por revisar). */
data class TrackWithClass(
    @Embedded val track: TrackEntity,
    val genresJson: String?,
    val subgenresJson: String?,
    val moodsJson: String?,
    val clsLanguage: String?,
    val clsLanguageSource: String?,
    val clsDecade: Int?,
    val clsDecadeSource: String?,
    val clsCountry: String?,
    val clsCountrySource: String?,
    val reviewReasons: String?,
    val needsReview: Boolean?,
    val isDifficult: Boolean?,
    val analysisLog: String?,
    val mainArtistId: Long?,
)

/** Vista de artista con su país, origen y conteo de canciones por revisar. */
data class ArtistWithClassRow(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val country: String?,
    val countrySource: String?,
    val reviewCount: Int,
)
