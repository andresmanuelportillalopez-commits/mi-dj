package com.midj.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Una canción. Solo guarda datos leídos; el archivo original nunca se toca. */
@Entity(tableName = "track", indices = [Index(value = ["uri"], unique = true), Index("album")])
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uri: String,
    val fileName: String,
    val title: String,
    /** Texto de artistas para mostrar (ARTIST o ARTISTS unidos). */
    val artistDisplay: String,
    val album: String?,
    val albumArtist: String?,
    val date: String?,
    val year: Int?,
    val decade: Int?,
    val decadeConfirmed: Boolean,
    /** Motivo por el que la década va a "Por revisar" (o null). */
    val decadeReview: String?,
    /** Valores de GENRE de la etiqueta, separados por '\u001F'. */
    val tagGenres: String,
    val isrc: String?,
    val trackNumber: Int?,
    val durationMs: Long,
    val artPath: String?,
    val size: Long,
    val lastModified: Long,
    @ColumnInfo(defaultValue = "0") val scannedAt: Long = 0,
)

@Entity(tableName = "artist", indices = [Index(value = ["normalized"], unique = true)])
data class ArtistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val normalized: String,
)

/** Relación canción–artista. role = MAIN o FEAT (colaboración). */
@Entity(
    tableName = "track_artist",
    primaryKeys = ["trackId", "artistId"],
    indices = [Index("artistId")],
)
data class TrackArtistEntity(
    val trackId: Long,
    val artistId: Long,
    val role: String,
)

/** Filas de vista agregadas. */
data class ArtistRow(val id: Long, val name: String, val trackCount: Int)

data class AlbumRow(
    val album: String,
    val albumArtist: String?,
    val year: Int?,
    val artPath: String?,
    val trackCount: Int,
)
