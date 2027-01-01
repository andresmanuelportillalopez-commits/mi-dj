package com.midj.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class MainArtistLink(val trackId: Long, val artistId: Long, val artistName: String)

@Dao
interface ClassificationDao {

    // ---------- Consultas reactivas para UI ----------

    @Query(
        """SELECT t.*,
                  tc.genresJson AS genresJson,
                  tc.subgenresJson AS subgenresJson,
                  tc.moodsJson AS moodsJson,
                  tc.language AS clsLanguage,
                  tc.languageSource AS clsLanguageSource,
                  tc.decade AS clsDecade,
                  tc.decadeSource AS clsDecadeSource,
                  tc.country AS clsCountry,
                  tc.countrySource AS clsCountrySource,
                  tc.reviewReasons AS reviewReasons,
                  tc.needsReview AS needsReview,
                  tc.isDifficult AS isDifficult,
                  tc.analysisLog AS analysisLog,
                  (SELECT ta.artistId FROM track_artist ta WHERE ta.trackId = t.id
                   ORDER BY CASE WHEN ta.role = 'MAIN' THEN 0 ELSE 1 END, ta.artistId LIMIT 1) AS mainArtistId
           FROM track t
           LEFT JOIN track_classification tc ON tc.trackId = t.id
           WHERE tc.needsReview = 1 OR (tc.trackId IS NULL AND t.decadeConfirmed = 0)
           ORDER BY t.artistDisplay COLLATE NOCASE, t.title COLLATE NOCASE"""
    )
    fun reviewTracks(): Flow<List<TrackWithClass>>

    @Query(
        """SELECT COUNT(*) FROM track t
           LEFT JOIN track_classification tc ON tc.trackId = t.id
           WHERE tc.needsReview = 1 OR (tc.trackId IS NULL AND t.decadeConfirmed = 0)"""
    )
    fun reviewTrackCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM track_classification")
    fun classifiedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM track_classification WHERE isDifficult = 1")
    fun difficultCount(): Flow<Int>

    @Query(
        """SELECT t.*,
                  tc.genresJson AS genresJson,
                  tc.subgenresJson AS subgenresJson,
                  tc.moodsJson AS moodsJson,
                  tc.language AS clsLanguage,
                  tc.languageSource AS clsLanguageSource,
                  tc.decade AS clsDecade,
                  tc.decadeSource AS clsDecadeSource,
                  tc.country AS clsCountry,
                  tc.countrySource AS clsCountrySource,
                  tc.reviewReasons AS reviewReasons,
                  tc.needsReview AS needsReview,
                  tc.isDifficult AS isDifficult,
                  tc.analysisLog AS analysisLog,
                  (SELECT ta.artistId FROM track_artist ta WHERE ta.trackId = t.id
                   ORDER BY CASE WHEN ta.role = 'MAIN' THEN 0 ELSE 1 END, ta.artistId LIMIT 1) AS mainArtistId
           FROM track t
           LEFT JOIN track_classification tc ON tc.trackId = t.id
           WHERE t.id = :trackId"""
    )
    fun observeTrackWithClass(trackId: Long): Flow<TrackWithClass?>

    @Query("SELECT * FROM track_classification WHERE trackId = :trackId")
    suspend fun trackClass(trackId: Long): TrackClassificationEntity?

    @Query("SELECT * FROM track_classification")
    suspend fun allTrackClasses(): List<TrackClassificationEntity>

    @Query(
        """SELECT a.id AS id, a.name AS name, COUNT(DISTINCT ta.trackId) AS trackCount,
                  ac.country AS country, ac.countrySource AS countrySource,
                  SUM(CASE WHEN tc.needsReview = 1 OR (tc.trackId IS NULL AND t.decadeConfirmed = 0) THEN 1 ELSE 0 END) AS reviewCount
           FROM artist a
           JOIN track_artist ta ON ta.artistId = a.id
           JOIN track t ON t.id = ta.trackId
           LEFT JOIN artist_classification ac ON ac.artistId = a.id
           LEFT JOIN track_classification tc ON tc.trackId = t.id
           GROUP BY a.id
           HAVING ac.country IS NULL OR reviewCount > 0
           ORDER BY reviewCount DESC, a.name COLLATE NOCASE"""
    )
    fun reviewArtists(): Flow<List<ArtistWithClassRow>>

    @Query("SELECT * FROM artist_classification WHERE artistId = :artistId")
    fun observeArtistClass(artistId: Long): Flow<ArtistClassificationEntity?>

    // ---------- Lecturas síncronas (para Worker, edición y exportar/importar) ----------

    @Query("SELECT * FROM track")
    suspend fun allTracks(): List<TrackEntity>

    @Query("SELECT * FROM artist")
    suspend fun allArtists(): List<ArtistEntity>

    @Query("SELECT * FROM artist WHERE id = :id")
    suspend fun artist(id: Long): ArtistEntity?

    @Query(
        """SELECT ta.trackId AS trackId, a.id AS artistId, a.name AS artistName
           FROM track_artist ta JOIN artist a ON a.id = ta.artistId
           ORDER BY CASE WHEN ta.role = 'MAIN' THEN 0 ELSE 1 END, a.id"""
    )
    suspend fun allArtistLinks(): List<MainArtistLink>

    @Query("SELECT * FROM track_manual")
    suspend fun allTrackManuals(): List<TrackManualEntity>

    @Query("SELECT * FROM track_manual WHERE trackId = :trackId")
    suspend fun trackManual(trackId: Long): TrackManualEntity?

    @Query("SELECT * FROM artist_manual")
    suspend fun allArtistManuals(): List<ArtistManualEntity>

    @Query("SELECT * FROM artist_manual WHERE artistId = :artistId")
    suspend fun artistManual(artistId: Long): ArtistManualEntity?

    @Query("SELECT * FROM artist_classification")
    suspend fun allArtistClasses(): List<ArtistClassificationEntity>

    @Query("SELECT * FROM artist_classification WHERE artistId = :artistId")
    suspend fun artistClass(artistId: Long): ArtistClassificationEntity?

    @Query("SELECT * FROM mb_track_cache")
    suspend fun allMbTrackCaches(): List<MbTrackCacheEntity>

    @Query("SELECT * FROM mb_track_cache WHERE trackId = :trackId")
    suspend fun mbTrackCache(trackId: Long): MbTrackCacheEntity?

    @Query("SELECT * FROM external_track_cache")
    suspend fun allExternalTrackCaches(): List<ExternalTrackCacheEntity>

    @Query("SELECT * FROM external_track_cache WHERE trackId = :trackId")
    suspend fun externalTrackCache(trackId: Long): ExternalTrackCacheEntity?

    @Query("SELECT DISTINCT ta.trackId FROM track_artist ta WHERE ta.artistId IN (:artistIds)")
    suspend fun trackIdsOfArtists(artistIds: List<Long>): List<Long>

    /** Canciones donde este artista es el artista principal (para propagación manual por artista). */
    @Query(
        """SELECT t.id FROM track t
           WHERE (SELECT ta.artistId FROM track_artist ta WHERE ta.trackId = t.id
                  ORDER BY CASE WHEN ta.role = 'MAIN' THEN 0 ELSE 1 END, ta.artistId LIMIT 1) = :artistId"""
    )
    suspend fun mainArtistTrackIds(artistId: Long): List<Long>

    @Query(
        """SELECT COUNT(*) FROM track t
           WHERE (SELECT ta.artistId FROM track_artist ta WHERE ta.trackId = t.id
                  ORDER BY CASE WHEN ta.role = 'MAIN' THEN 0 ELSE 1 END, ta.artistId LIMIT 1) = :artistId"""
    )
    fun observeMainArtistTrackCount(artistId: Long): Flow<Int>

    @Query("SELECT * FROM track WHERE id IN (:ids)")
    suspend fun tracksByIds(ids: List<Long>): List<TrackEntity>

    // ---------- Escrituras ----------

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackClassifications(items: List<TrackClassificationEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtistClassification(item: ArtistClassificationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMbTrackCache(item: MbTrackCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExternalTrackCache(item: ExternalTrackCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTrackManual(item: TrackManualEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertArtistManual(item: ArtistManualEntity)

    @Query("DELETE FROM track_manual WHERE trackId = :trackId")
    suspend fun deleteTrackManual(trackId: Long)

    @Query("DELETE FROM artist_manual WHERE artistId = :artistId")
    suspend fun deleteArtistManual(artistId: Long)

    @Query("UPDATE track_classification SET needsReview = 0, isDifficult = 0, reviewReasons = '' WHERE trackId IN (:ids)")
    suspend fun markTracksAsReviewed(ids: List<Long>)

    @Query("UPDATE track SET decadeConfirmed = 1, decadeReview = NULL WHERE id IN (:ids)")
    suspend fun markDecadeConfirmed(ids: List<Long>)

    @Query("DELETE FROM track_classification WHERE trackId NOT IN (SELECT id FROM track)")
    suspend fun pruneOrphanTrackClass()

    @Query("DELETE FROM artist_classification WHERE artistId NOT IN (SELECT id FROM artist)")
    suspend fun pruneOrphanArtistClass()
}
