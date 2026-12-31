package com.midj.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class FileStamp(
    val id: Long,
    val uri: String,
    val fileName: String,
    val size: Long,
    val lastModified: Long,
    val scannedAt: Long,
)

@Dao
interface LibraryDao {

    // ---------- Lectura ----------
    @Query("SELECT * FROM track ORDER BY title COLLATE NOCASE")
    fun tracks(): Flow<List<TrackEntity>>

    @Query("SELECT COUNT(*) FROM track")
    fun trackCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM track WHERE decadeConfirmed = 0")
    fun decadeReviewCount(): Flow<Int>

    @Query("SELECT * FROM track WHERE decadeConfirmed = 0 ORDER BY artistDisplay COLLATE NOCASE, title COLLATE NOCASE")
    fun decadeReviewTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM track WHERE id = :id")
    suspend fun track(id: Long): TrackEntity?

    @Query(
        """SELECT a.id AS id, a.name AS name, COUNT(ta.trackId) AS trackCount
           FROM artist a JOIN track_artist ta ON ta.artistId = a.id
           GROUP BY a.id ORDER BY a.name COLLATE NOCASE"""
    )
    fun artists(): Flow<List<ArtistRow>>

    @Query("SELECT * FROM artist WHERE id = :id")
    suspend fun artist(id: Long): ArtistEntity?

    /** Canciones del artista, incluidas sus colaboraciones (FEAT). */
    @Query(
        """SELECT t.* FROM track t JOIN track_artist ta ON ta.trackId = t.id
           WHERE ta.artistId = :artistId
           ORDER BY t.album COLLATE NOCASE, t.trackNumber, t.title COLLATE NOCASE"""
    )
    fun tracksOfArtist(artistId: Long): Flow<List<TrackEntity>>

    @Query(
        """SELECT album, albumArtist, MAX(year) AS year, MAX(artPath) AS artPath, COUNT(*) AS trackCount
           FROM track WHERE album IS NOT NULL AND album != ''
           GROUP BY album, albumArtist ORDER BY album COLLATE NOCASE"""
    )
    fun albums(): Flow<List<AlbumRow>>

    @Query(
        """SELECT * FROM track WHERE album = :album
           AND ((:albumArtist IS NULL AND albumArtist IS NULL) OR albumArtist = :albumArtist)
           ORDER BY trackNumber, title COLLATE NOCASE"""
    )
    fun tracksOfAlbum(album: String, albumArtist: String?): Flow<List<TrackEntity>>

    @Query("SELECT a.name FROM artist a JOIN track_artist ta ON ta.artistId = a.id WHERE ta.trackId = :trackId AND ta.role = :role")
    suspend fun artistNames(trackId: Long, role: String): List<String>

    // ---------- Escaneo ----------
    @Query("SELECT id, uri, fileName, size, lastModified, scannedAt FROM track")
    suspend fun stamps(): List<FileStamp>

    @Query("UPDATE track SET uri = :uri, lastModified = :lastModified WHERE id = :id")
    suspend fun updateTrackLocation(id: Long, uri: String, lastModified: Long)

    @Insert
    suspend fun insertTrack(t: TrackEntity): Long

    @Update
    suspend fun updateTrack(t: TrackEntity)

    @Query("DELETE FROM track WHERE id IN (:ids)")
    suspend fun deleteTracks(ids: List<Long>)

    @Query("DELETE FROM track_artist WHERE trackId = :trackId")
    suspend fun clearTrackArtists(trackId: Long)

    @Query("DELETE FROM track_artist WHERE trackId IN (:ids)")
    suspend fun clearTrackArtistsFor(ids: List<Long>)

    @Query("SELECT id FROM artist WHERE normalized = :normalized")
    suspend fun artistIdByNormalized(normalized: String): Long?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertArtist(a: ArtistEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrackArtist(ta: TrackArtistEntity)

    @Query("DELETE FROM artist WHERE id NOT IN (SELECT DISTINCT artistId FROM track_artist)")
    suspend fun deleteOrphanArtists()
}
