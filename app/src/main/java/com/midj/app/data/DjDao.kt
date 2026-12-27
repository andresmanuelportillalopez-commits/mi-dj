package com.midj.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DjDao {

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
           ORDER BY t.title COLLATE NOCASE"""
    )
    fun allTracksWithClass(): Flow<List<TrackWithClass>>

    @Query(
        """SELECT ta.trackId AS trackId, a.id AS artistId, a.name AS artistName
           FROM track_artist ta JOIN artist a ON a.id = ta.artistId"""
    )
    fun allArtistLinksFlow(): Flow<List<MainArtistLink>>

    // ---------- Exclusiones ----------
    @Query("SELECT * FROM exclusion ORDER BY createdAt DESC")
    fun exclusions(): Flow<List<ExclusionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertExclusion(e: ExclusionEntity): Long

    @Query("DELETE FROM exclusion WHERE id = :id")
    suspend fun deleteExclusion(id: Long)

    @Query("DELETE FROM exclusion WHERE type = :type AND value = :value")
    suspend fun deleteExclusionByKey(type: String, value: String)

    @Query("DELETE FROM exclusion WHERE scope = 'TODAY' AND activeDate != :todayIso")
    suspend fun deleteExpiredToday(todayIso: String)

    @Query("DELETE FROM exclusion")
    suspend fun clearAllExclusions()

    // ---------- Listas guardadas ----------
    @Query("SELECT * FROM saved_list ORDER BY createdAt DESC")
    fun savedLists(): Flow<List<SavedListEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSavedList(list: SavedListEntity): Long

    @Query("DELETE FROM saved_list WHERE id = :id")
    suspend fun deleteSavedList(id: Long)
}
