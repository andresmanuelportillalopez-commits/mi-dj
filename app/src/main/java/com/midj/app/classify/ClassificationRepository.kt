package com.midj.app.classify

import androidx.room.withTransaction
import com.midj.app.data.AppDatabase
import com.midj.app.data.ArtistClassificationEntity
import com.midj.app.data.ArtistManualEntity
import com.midj.app.data.MbTrackCacheEntity
import com.midj.app.data.SourcedJson
import com.midj.app.data.TrackClassificationEntity
import com.midj.app.data.TrackEntity
import com.midj.app.data.TrackManualEntity
import com.midj.core.Taxonomy
import com.midj.core.TextNorm
import com.midj.core.classify.ArtistClassification
import com.midj.core.classify.ArtistCorrectionItem
import com.midj.core.classify.CorrectionsCodec
import com.midj.core.classify.CorrectionsExport
import com.midj.core.classify.Countries
import com.midj.core.classify.DataSource
import com.midj.core.classify.Languages
import com.midj.core.classify.ManualArtistOverride
import com.midj.core.classify.ManualTrackOverride
import com.midj.core.classify.MbArtistInfo
import com.midj.core.classify.MbTrackInfo
import com.midj.core.classify.RuleClassifier
import com.midj.core.classify.SourcedValue
import com.midj.core.classify.TrackClassification
import com.midj.core.classify.TrackCorrectionItem
import com.midj.core.classify.TrackInput

/**
 * Puente entre Room y el motor puro de `:core`:
 * - Correcciones manuales (individuales o en lote por canciones/artistas).
 * - Recálculo inmediato sin red tras cualquier edición manual.
 * - Exportación e importación de correcciones en JSON.
 */
class ClassificationRepository(private val db: AppDatabase) {

    private val dao = db.classification()

    fun toEntity(c: TrackClassification): TrackClassificationEntity = TrackClassificationEntity(
        trackId = c.trackId,
        genresJson = SourcedJson.encode(c.genres),
        subgenresJson = SourcedJson.encode(c.subgenres),
        language = c.language?.value,
        languageSource = c.language?.source?.name,
        decade = c.decade?.value,
        decadeSource = c.decade?.source?.name,
        country = c.country?.value,
        countrySource = c.country?.source?.name,
        reviewReasons = c.reviewReasons.joinToString(",") { it.name },
        needsReview = c.needsReview,
        isDifficult = c.isDifficult,
        updatedAt = System.currentTimeMillis(),
    )

    fun toArtistEntity(ac: ArtistClassification, prevQueriedAt: Long): ArtistClassificationEntity =
        ArtistClassificationEntity(
            artistId = ac.artistId,
            mbid = ac.mbid,
            country = ac.country?.value,
            countrySource = ac.country?.source?.name,
            mbGenres = ac.mbGenres.joinToString("\u001F"),
            mbAmbiguous = ac.ambiguous,
            mbQueriedAt = prevQueriedAt,
        )

    fun parseManualTrack(e: TrackManualEntity?): ManualTrackOverride? {
        if (e == null) return null
        return ManualTrackOverride(
            genres = e.genres.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            subgenres = e.subgenres.split(',').map { it.trim() }.filter { it.isNotEmpty() },
            language = e.language,
            decade = e.decade,
        )
    }

    fun parseMbTrack(e: MbTrackCacheEntity?): MbTrackInfo? {
        if (e == null) return null
        return MbTrackInfo(
            recordingGenres = e.recordingGenres.split('\u001F').filter { it.isNotBlank() },
            mainArtistMbid = e.mainArtistMbid,
        )
    }

    fun parseMbArtist(e: ArtistClassificationEntity?): MbArtistInfo? {
        if (e == null) return null
        val mbCountry = if (e.countrySource == DataSource.MUSICBRAINZ.name) e.country else null
        return MbArtistInfo(
            mbid = e.mbid,
            country = mbCountry,
            genres = e.mbGenres.split('\u001F').filter { it.isNotBlank() },
            ambiguous = e.mbAmbiguous,
        )
    }

    fun buildTrackInput(t: TrackEntity, mainArtistId: Long?, mainArtistName: String?, allArtists: List<String>) =
        TrackInput(
            trackId = t.id,
            title = t.title,
            album = t.album,
            albumArtist = t.albumArtist,
            date = t.date,
            year = t.year,
            decadeFromDate = t.decade,
            decadeConfirmed = t.decadeConfirmed,
            decadeReview = t.decadeReview,
            tagGenres = t.tagGenres.split('\u001F').filter { it.isNotBlank() },
            isrc = t.isrc,
            mainArtistId = mainArtistId,
            mainArtistName = mainArtistName,
            allArtists = allArtists,
        )

    /**
     * Aplica una corrección manual a una o varias canciones a la vez (regla 7 y 8).
     * Los parámetros `null` conservan el valor manual previo de cada canción.
     */
    suspend fun saveBatchTrackCorrection(
        trackIds: List<Long>,
        genres: List<String>? = null,
        subgenres: List<String>? = null,
        language: String? = null,
        decade: Int? = null,
        artistCountry: String? = null,
    ) {
        if (trackIds.isEmpty()) return
        val now = System.currentTimeMillis()
        val normCountry = Countries.normalize(artistCountry)
        val normLang = Languages.normalize(language)

        // Si se eligió país, se aplica a los artistas principales de las canciones seleccionadas (regla 2).
        val allLinks = dao.allArtistLinks().groupBy { it.trackId }
        val touchedArtistIds = LinkedHashSet<Long>()

        db.withTransaction {
            for (tid in trackIds) {
                val prev = dao.trackManual(tid)
                val newGenres = if (genres != null || subgenres != null) {
                    val gSet = LinkedHashSet<String>()
                    genres.orEmpty().filter { Taxonomy.genre(it) != null }.forEach { gSet += it }
                    subgenres.orEmpty().forEach { s -> Taxonomy.parentOf(s)?.let { gSet += it } }
                    gSet.joinToString(",")
                } else prev?.genres ?: ""

                val newSubs = if (subgenres != null) {
                    subgenres.filter { Taxonomy.parentOf(it) != null }.distinct().joinToString(",")
                } else prev?.subgenres ?: ""

                val newLang = normLang ?: prev?.language
                val newDecade = decade ?: prev?.decade

                if (newGenres.isNotEmpty() || newSubs.isNotEmpty() || newLang != null || newDecade != null) {
                    dao.upsertTrackManual(
                        TrackManualEntity(tid, newGenres, newSubs, newLang, newDecade, now)
                    )
                }

                if (normCountry != null) {
                    val mainArtistId = allLinks[tid]?.firstOrNull()?.artistId
                    if (mainArtistId != null) {
                        touchedArtistIds += mainArtistId
                        dao.upsertArtistManual(ArtistManualEntity(mainArtistId, normCountry, now))
                    }
                }
            }
        }

        val affectedTracks = LinkedHashSet<Long>(trackIds)
        if (touchedArtistIds.isNotEmpty()) {
            affectedTracks += dao.trackIdsOfArtists(touchedArtistIds.toList())
        }
        recomputeRulesOnly(affectedTracks.toList())
    }

    /** Aplica país manual a uno o varios artistas a la vez (regla 2 y 8) y recalcula sus canciones. */
    suspend fun saveBatchArtistCountry(artistIds: List<Long>, country: String) {
        val norm = Countries.normalize(country) ?: return
        if (artistIds.isEmpty()) return
        val now = System.currentTimeMillis()
        db.withTransaction {
            artistIds.forEach { aid -> dao.upsertArtistManual(ArtistManualEntity(aid, norm, now)) }
        }
        val affected = dao.trackIdsOfArtists(artistIds)
        recomputeRulesOnly(affected, artistIds)
    }

    /** Quita la corrección manual de una canción y recalcula desde reglas/caché MB. */
    suspend fun clearTrackManual(trackId: Long) {
        dao.deleteTrackManual(trackId)
        recomputeRulesOnly(listOf(trackId))
    }

    /** Recalcula localmente (sin internet ni IA) la clasificación para el subconjunto indicado (o toda la biblioteca). */
    suspend fun recomputeRulesOnly(trackIds: List<Long>? = null, extraArtistIds: List<Long> = emptyList()) {
        val tracks = if (trackIds == null) dao.allTracks() else dao.tracksByIds(trackIds)
        val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
        val manualTracks = dao.allTrackManuals().associateBy { it.trackId }
        val manualArtists = dao.allArtistManuals().associateBy { it.artistId }
        val existingArtists = dao.allArtistClasses().associateBy { it.artistId }
        val mbTracks = dao.allMbTrackCaches().associateBy { it.trackId }

        val artistIds = (tracks.mapNotNull { linksByTrack[it.id]?.firstOrNull()?.artistId } + extraArtistIds).distinct()
        val artistClasses = LinkedHashMap<Long, ArtistClassification>()
        for (aid in artistIds) {
            val prev = existingArtists[aid]
            val manual = manualArtists[aid]?.let { ManualArtistOverride(it.country) }
            val mb = parseMbArtist(prev)
            var ac = RuleClassifier.classifyArtist(aid, manual, mb)
            // Si el país venía previamente de IA y no hay manual ni MB, lo conservamos.
            if (ac.country == null && prev?.country != null && prev.countrySource == DataSource.AI.name) {
                ac = ac.copy(country = SourcedValue(prev.country, DataSource.AI))
            }
            artistClasses[aid] = ac
            dao.upsertArtistClassification(toArtistEntity(ac, prev?.mbQueriedAt ?: 0L))
        }

        val updated = tracks.map { t ->
            val links = linksByTrack[t.id].orEmpty()
            val main = links.firstOrNull()
            val input = buildTrackInput(t, main?.artistId, main?.artistName, links.map { it.artistName })
            val res = RuleClassifier.classifyTrack(
                input = input,
                manualTrack = parseManualTrack(manualTracks[t.id]),
                artistClass = main?.artistId?.let { artistClasses[it] },
                mbTrack = parseMbTrack(mbTracks[t.id]),
            )
            toEntity(res)
        }
        if (updated.isNotEmpty()) dao.upsertTrackClassifications(updated)
    }

    /** Exporta únicamente las correcciones manuales del usuario (regla 8). Nunca exporta claves API. */
    suspend fun exportCorrectionsJson(): String {
        val artistsById = dao.allArtists().associateBy { it.id }
        val tracksById = dao.allTracks().associateBy { it.id }

        val artistItems = dao.allArtistManuals().mapNotNull { m ->
            val a = artistsById[m.artistId] ?: return@mapNotNull null
            val country = m.country ?: return@mapNotNull null
            ArtistCorrectionItem(a.normalized, a.name, country)
        }
        val trackItems = dao.allTrackManuals().mapNotNull { m ->
            val t = tracksById[m.trackId] ?: return@mapNotNull null
            TrackCorrectionItem(
                isrc = t.isrc,
                fileName = t.fileName,
                titleNormalized = TextNorm.normalize(t.title),
                artistNormalized = TextNorm.normalize(t.artistDisplay),
                genres = m.genres.split(',').filter { it.isNotBlank() },
                subgenres = m.subgenres.split(',').filter { it.isNotBlank() },
                language = m.language,
                decade = m.decade,
            )
        }
        return CorrectionsCodec.encode(
            CorrectionsExport(
                version = 1,
                exportedAt = System.currentTimeMillis(),
                artists = artistItems,
                tracks = trackItems,
            )
        )
    }

    /**
     * Importa correcciones manuales desde JSON y recalcula las canciones afectadas.
     * Devuelve (artistas aplicados, canciones aplicadas).
     */
    suspend fun importCorrectionsJson(raw: String): Pair<Int, Int> {
        val data = CorrectionsCodec.decode(raw)
        val artistsByNorm = dao.allArtists().associateBy { it.normalized }
        val allTracks = dao.allTracks()
        val byIsrc = allTracks.filter { !it.isrc.isNullOrBlank() }.associateBy { it.isrc!!.trim().uppercase() }
        val byFile = allTracks.associateBy { it.fileName.lowercase() }
        val byTitleArtist = allTracks.associateBy {
            TextNorm.normalize(it.title) + "|" + TextNorm.normalize(it.artistDisplay)
        }

        val now = System.currentTimeMillis()
        var artistsApplied = 0
        var tracksApplied = 0

        db.withTransaction {
            for (a in data.artists) {
                val target = artistsByNorm[a.artistNormalized] ?: continue
                val country = Countries.normalize(a.country) ?: continue
                dao.upsertArtistManual(ArtistManualEntity(target.id, country, now))
                artistsApplied++
            }
            for (t in data.tracks) {
                val target = t.isrc?.trim()?.uppercase()?.let { byIsrc[it] }
                    ?: byFile[t.fileName.lowercase()]
                    ?: byTitleArtist[t.titleNormalized + "|" + t.artistNormalized]
                    ?: continue
                val genres = t.genres.filter { Taxonomy.genre(it) != null }.distinct()
                val subs = t.subgenres.filter { Taxonomy.parentOf(it) != null }.distinct()
                dao.upsertTrackManual(
                    TrackManualEntity(
                        trackId = target.id,
                        genres = genres.joinToString(","),
                        subgenres = subs.joinToString(","),
                        language = Languages.normalize(t.language),
                        decade = t.decade,
                        updatedAt = now,
                    )
                )
                tracksApplied++
            }
        }
        recomputeRulesOnly(null)
        return artistsApplied to tracksApplied
    }
}
