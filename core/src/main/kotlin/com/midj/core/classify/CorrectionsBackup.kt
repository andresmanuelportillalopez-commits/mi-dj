package com.midj.core.classify

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Formato portable para exportar e importar correcciones manuales (regla 8).
 * Nunca incluye claves API ni credenciales.
 */
@Serializable
data class CorrectionsExport(
    val version: Int = 1,
    val exportedAt: Long = 0L,
    val artists: List<ArtistCorrectionItem> = emptyList(),
    val tracks: List<TrackCorrectionItem> = emptyList(),
)

@Serializable
data class ArtistCorrectionItem(
    val artistNormalized: String,
    val artistName: String,
    val country: String,
)

@Serializable
data class TrackCorrectionItem(
    val isrc: String? = null,
    val fileName: String,
    val titleNormalized: String,
    val artistNormalized: String,
    val genres: List<String> = emptyList(),
    val subgenres: List<String> = emptyList(),
    val language: String? = null,
    val decade: Int? = null,
    val moods: List<String> = emptyList(),
    val country: String? = null,
)

object CorrectionsCodec {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(data: CorrectionsExport): String = json.encodeToString(data)

    fun decode(raw: String): CorrectionsExport = json.decodeFromString(raw)
}
