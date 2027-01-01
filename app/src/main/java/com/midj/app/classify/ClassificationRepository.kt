package com.midj.app.classify

import androidx.room.withTransaction
import com.midj.app.BuildConfig
import com.midj.app.data.AppDatabase
import com.midj.app.data.ArtistClassificationEntity
import com.midj.app.data.ArtistManualEntity
import com.midj.app.data.ExternalTrackCacheEntity
import com.midj.app.data.MbTrackCacheEntity
import com.midj.app.data.SettingsRepository
import com.midj.app.data.SourcedJson
import com.midj.app.data.TrackClassificationEntity
import com.midj.app.data.TrackEntity
import com.midj.app.data.TrackManualEntity
import com.midj.core.Taxonomy
import com.midj.core.TextNorm
import com.midj.core.classify.AiBatchResult
import com.midj.core.classify.AiResultMerger
import com.midj.core.classify.AiTrackPrompt
import com.midj.core.classify.ArtistClassification
import com.midj.core.classify.ArtistCorrectionItem
import com.midj.core.classify.BulkArtistExportItem
import com.midj.core.classify.BulkCatalogArtist
import com.midj.core.classify.BulkCatalogTrack
import com.midj.core.classify.BulkExportMode
import com.midj.core.classify.BulkImportPreview
import com.midj.core.classify.BulkLibraryCatalog
import com.midj.core.classify.BulkTextClassifier
import com.midj.core.classify.CorrectionsCodec
import com.midj.core.classify.CorrectionsExport
import com.midj.core.classify.Countries
import com.midj.core.classify.DataSource
import com.midj.core.classify.ExternalTrackInfo
import com.midj.core.classify.Languages
import com.midj.core.classify.ManualArtistOverride
import com.midj.core.classify.ManualTrackOverride
import com.midj.core.classify.MbArtistInfo
import com.midj.core.classify.MbTrackInfo
import com.midj.core.classify.Mood
import com.midj.core.classify.ReviewReason
import com.midj.core.classify.RuleClassifier
import com.midj.core.classify.SourcedValue
import com.midj.core.classify.TrackClassification
import com.midj.core.classify.TrackCorrectionItem
import com.midj.core.classify.TrackInput

data class BackupExportResult(
    val json: String,
    val artistCount: Int,
    val trackCount: Int,
)

data class BulkApplyResult(
    val artistsUpdated: Int,
    val tracksUpdated: Int,
    val exceptionsApplied: Int,
)

data class OfflineReevalResult(
    val totalTracks: Int,
    val withLanguage: Int,
    val withMoods: Int,
    val reviewTracks: Int,
)

/**
 * Puente entre Room y `:core`:
 * - Cascada gratuita (MusicBrainz → Deezer → iTunes → Wikidata) + Moods + Gemini opcional.
 * - Clasificación de 1 sola canción con diagnóstico completo (HTTP, latencia, raw → mapeo, motivo exacto).
 * - Propagación manual por artista (país + género base + estado de ánimo opcional).
 * - Exportación e importación de correcciones en JSON.
 */
class ClassificationRepository(private val db: AppDatabase) {

    private val dao = db.classification()

    fun toEntity(c: TrackClassification, analysisLog: String? = null): TrackClassificationEntity =
        TrackClassificationEntity(
            trackId = c.trackId,
            genresJson = SourcedJson.encode(c.genres),
            subgenresJson = SourcedJson.encode(c.subgenres),
            moodsJson = SourcedJson.encode(c.moods),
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
            analysisLog = analysisLog,
        )

    fun toArtistEntity(
        ac: ArtistClassification,
        prevMbQueriedAt: Long,
        prevWdQueriedAt: Long,
    ): ArtistClassificationEntity =
        ArtistClassificationEntity(
            artistId = ac.artistId,
            mbid = ac.mbid,
            country = ac.country?.value,
            countrySource = ac.country?.source?.name,
            mbGenres = ac.mbGenres.joinToString("\u001F"),
            mbAmbiguous = ac.ambiguous,
            mbQueriedAt = prevMbQueriedAt,
            wdCountry = ac.wdCountry,
            wdGenres = ac.wdGenres.joinToString("\u001F"),
            wdQueriedAt = prevWdQueriedAt,
            wdEntityId = ac.wdEntityId,
        )

    fun parseManualTrack(e: TrackManualEntity?): ManualTrackOverride? {
        if (e == null) return null
        val rawG = e.genres.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val rawS = e.subgenres.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val (migG, migS) = Taxonomy.migrateLegacy(rawG, rawS)
        val moods = e.moods.split(',').mapNotNull { Mood.fromId(it)?.id }.distinct()
        return ManualTrackOverride(
            genres = migG,
            subgenres = migS,
            language = e.language,
            decade = e.decade,
            moods = moods,
        )
    }

    fun parseMbTrack(e: MbTrackCacheEntity?): MbTrackInfo? {
        if (e == null) return null
        return MbTrackInfo(
            recordingGenres = e.recordingGenres.split('\u001F').filter { it.isNotBlank() },
            mainArtistMbid = e.mainArtistMbid,
        )
    }

    fun parseExternalTrack(e: ExternalTrackCacheEntity?): ExternalTrackInfo? {
        if (e == null) return null
        return ExternalTrackInfo(
            deezerGenres = e.deezerGenres.split('\u001F').filter { it.isNotBlank() },
            deezerYear = e.deezerYear,
            itunesGenres = e.itunesGenres.split('\u001F').filter { it.isNotBlank() },
            itunesYear = e.itunesYear,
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
            wikidataCountry = e.wdCountry,
            wikidataGenres = e.wdGenres.split('\u001F').filter { it.isNotBlank() },
            wikidataEntityId = e.wdEntityId,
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

    fun summarizeResult(c: TrackClassification): String {
        val parts = buildList {
            if (c.genres.isNotEmpty()) {
                add("Género=" + c.genres.joinToString("+") { "${Taxonomy.genre(it.value)?.name ?: it.value} [${it.source.label}]" })
            }
            if (c.subgenres.isNotEmpty()) {
                add("Subgénero=" + c.subgenres.joinToString("+") { "${Taxonomy.subgenreName(it.value) ?: it.value} [${it.source.label}]" })
            }
            if (c.moods.isNotEmpty()) {
                add("Mood=" + c.moods.joinToString("+") { "${Mood.fromId(it.value)?.label ?: it.value} [${it.source.label}]" })
            }
            c.country?.let { add("País=${Countries.name(it.value) ?: it.value} [${it.source.label}]") }
            c.language?.let { add("Idioma=${Languages.name(it.value)} [${it.source.label}]") }
            c.decade?.let { add("Década=${it.value}s [${it.source.label}]") }
        }
        val base = if (parts.isEmpty()) "Sin campos confirmados" else parts.joinToString(" · ")
        if (c.reviewReasons.isEmpty()) return "Mapeo: $base."
        val missing = buildList {
            if (c.genres.isEmpty()) add("género")
            if (c.country == null) add("país")
            if (c.decade == null) add("década")
        }
        val missingTxt = if (missing.isNotEmpty()) " (faltan: ${missing.joinToString(", ")})" else ""
        return "Mapeo: $base. Por revisar$missingTxt: ${c.reviewReasons.joinToString(", ") { it.label }}."
    }

    /**
     * Clasifica UNA sola canción con la cascada gratuita completa + diagnóstico HTTP detallado.
     */
    suspend fun classifySingleTrack(
        trackId: Long,
        settings: SettingsRepository,
        isOnline: Boolean,
        runLog: AnalysisRunLog,
    ): String {
        val track = db.library().track(trackId) ?: return "Canción no encontrada."
        val links = dao.allArtistLinks().filter { it.trackId == trackId }
        val main = links.firstOrNull()
        val aiSettings = settings.aiNow()
        val lines = ArrayList<String>(8)
        val counter = StageCounter()

        runLog.startNewRun("Análisis individual: ${track.title} — ${track.artistDisplay}")
        runLog.append("App v${BuildConfig.VERSION_NAME} · Room v${AppDatabase.SCHEMA_VERSION} · Gemini=${if (aiSettings.enabled) "ACTIVA (${aiSettings.model})" else "DESACTIVADA"}")

        var mbTrackEntity = dao.mbTrackCache(trackId)
        var extTrackEntity = dao.externalTrackCache(trackId)
        var artistEntity = main?.artistId?.let { dao.artistClass(it) }
        var discoveredMbid = mbTrackEntity?.mainArtistMbid
        val manualTrack = parseManualTrack(dao.trackManual(trackId))
        val manualArtist = main?.artistId?.let { dao.artistManual(it) }?.let { ManualArtistOverride(it.country) }
        val input = buildTrackInput(track, main?.artistId, main?.artistName, links.map { it.artistName })

        fun currentArtistClass(): ArtistClassification? = main?.artistId?.let { aid ->
            var ac = RuleClassifier.classifyArtist(aid, manualArtist, parseMbArtist(artistEntity))
            if (ac.country == null && artistEntity?.country != null && artistEntity?.countrySource == DataSource.AI.name) {
                ac = ac.copy(country = SourcedValue(artistEntity!!.country!!, DataSource.AI))
            }
            ac
        }

        if (isOnline) {
            // 1.º MusicBrainz (ISRC inc=artist-credits + Artista)
            val mb = MusicBrainzClient(aiSettings.mbContact)
            if (!track.isrc.isNullOrBlank()) {
                val res = mb.lookupIsrc(track.isrc)
                counter.record(res.stats)
                lines += res.trace; runLog.append(res.trace)
                if (res.data != null) {
                    mbTrackEntity = MbTrackCacheEntity(
                        trackId = trackId,
                        recordingGenres = res.data.recordingGenres.joinToString("\u001F"),
                        mainArtistMbid = res.data.mainArtistMbid,
                        queriedAt = System.currentTimeMillis(),
                    )
                    dao.upsertMbTrackCache(mbTrackEntity)
                    discoveredMbid = res.data.mainArtistMbid
                }
            }
            if (main != null) {
                val aRes = if (discoveredMbid != null) mb.lookupArtistByMbid(discoveredMbid, main.artistName)
                else mb.searchArtistByName(main.artistName)
                counter.record(aRes.stats)
                lines += aRes.trace; runLog.append(aRes.trace)
                if (aRes.data != null) {
                    artistEntity = ArtistClassificationEntity(
                        artistId = main.artistId,
                        mbid = aRes.data.mbid ?: discoveredMbid ?: artistEntity?.mbid,
                        country = aRes.data.country ?: artistEntity?.country,
                        countrySource = if (aRes.data.country != null) DataSource.MUSICBRAINZ.name else artistEntity?.countrySource,
                        mbGenres = aRes.data.genres.joinToString("\u001F"),
                        mbAmbiguous = aRes.data.ambiguous,
                        mbQueriedAt = System.currentTimeMillis(),
                        wdCountry = artistEntity?.wdCountry,
                        wdGenres = artistEntity?.wdGenres ?: "",
                        wdQueriedAt = artistEntity?.wdQueriedAt ?: 0L,
                        wdEntityId = artistEntity?.wdEntityId,
                    )
                    dao.upsertArtistClassification(artistEntity)
                }
            }

            var preview = RuleClassifier.classifyTrack(
                input, manualTrack, currentArtistClass(), parseMbTrack(mbTrackEntity), parseExternalTrack(extTrackEntity)
            )

            // 2.º Deezer
            if (preview.genres.isEmpty() || preview.decade == null) {
                val dz = DeezerClient().lookupTrack(track.isrc, main?.artistName ?: track.artistDisplay, track.title)
                counter.record(dz.stats)
                lines += dz.trace; runLog.append(dz.trace)
                extTrackEntity = ExternalTrackCacheEntity(
                    trackId = trackId,
                    deezerGenres = dz.genres.joinToString("\u001F"),
                    deezerYear = dz.year,
                    deezerQueriedAt = System.currentTimeMillis(),
                    itunesGenres = extTrackEntity?.itunesGenres ?: "",
                    itunesYear = extTrackEntity?.itunesYear,
                    itunesQueriedAt = extTrackEntity?.itunesQueriedAt ?: 0L,
                )
                dao.upsertExternalTrackCache(extTrackEntity)
                preview = RuleClassifier.classifyTrack(
                    input, manualTrack, currentArtistClass(), parseMbTrack(mbTrackEntity), parseExternalTrack(extTrackEntity)
                )
            }

            // 3.º iTunes
            if (preview.genres.isEmpty() || preview.decade == null) {
                val itRes = ItunesClient().lookupTrack(main?.artistName ?: track.artistDisplay, track.title)
                counter.record(itRes.stats)
                lines += itRes.trace; runLog.append(itRes.trace)
                extTrackEntity = ExternalTrackCacheEntity(
                    trackId = trackId,
                    deezerGenres = extTrackEntity?.deezerGenres ?: "",
                    deezerYear = extTrackEntity?.deezerYear,
                    deezerQueriedAt = extTrackEntity?.deezerQueriedAt ?: 0L,
                    itunesGenres = itRes.genres.joinToString("\u001F"),
                    itunesYear = itRes.year,
                    itunesQueriedAt = System.currentTimeMillis(),
                )
                dao.upsertExternalTrackCache(extTrackEntity)
                preview = RuleClassifier.classifyTrack(
                    input, manualTrack, currentArtistClass(), parseMbTrack(mbTrackEntity), parseExternalTrack(extTrackEntity)
                )
            }

            // 4.º Wikidata
            if (main != null && (preview.country == null || preview.genres.isEmpty())) {
                val wd = WikidataClient(aiSettings.mbContact).lookupArtist(main.artistName)
                counter.record(wd.stats)
                lines += wd.trace; runLog.append(wd.trace)
                val prev = artistEntity
                val chosenCountry = if (prev?.country != null && prev.countrySource == DataSource.MUSICBRAINZ.name) {
                    prev.country
                } else wd.country ?: prev?.country
                val chosenSrc = if (prev?.country != null && prev.countrySource == DataSource.MUSICBRAINZ.name) {
                    prev.countrySource
                } else if (wd.country != null) DataSource.WIKIDATA.name else prev?.countrySource

                artistEntity = ArtistClassificationEntity(
                    artistId = main.artistId,
                    mbid = prev?.mbid,
                    country = chosenCountry,
                    countrySource = chosenSrc,
                    mbGenres = prev?.mbGenres ?: "",
                    mbAmbiguous = prev?.mbAmbiguous == true,
                    mbQueriedAt = prev?.mbQueriedAt ?: 0L,
                    wdCountry = wd.country,
                    wdGenres = wd.genres.joinToString("\u001F"),
                    wdQueriedAt = System.currentTimeMillis(),
                    wdEntityId = wd.entityId,
                )
                dao.upsertArtistClassification(artistEntity)
            }
        } else {
            val note = "CACHÉ · Sin internet: solo reglas locales, Moods y caché previa."
            lines += note; runLog.append(note)
        }

        val artistClass = currentArtistClass()
        if (artistClass != null) {
            dao.upsertArtistClassification(
                toArtistEntity(artistClass, artistEntity?.mbQueriedAt ?: 0L, artistEntity?.wdQueriedAt ?: 0L)
            )
        }
        var cls = RuleClassifier.classifyTrack(
            input, manualTrack, artistClass, parseMbTrack(mbTrackEntity), parseExternalTrack(extTrackEntity)
        )

        // 5.º Gemini (opcional)
        if (cls.isDifficult) {
            val apiKey = if (aiSettings.enabled && isOnline) settings.getGeminiApiKey() else null
            when {
                !aiSettings.enabled -> {
                    val note = "Gemini: omitido (IA desactivada)."
                    lines += note; runLog.append(note)
                }
                !isOnline -> {
                    val note = "Gemini: omitido (sin internet)."
                    lines += note; runLog.append(note)
                }
                apiKey.isNullOrBlank() -> {
                    val note = "Gemini: omitido (sin clave API)."
                    lines += note; runLog.append(note)
                }
                else -> {
                    val prompt = AiTrackPrompt(
                        trackId = trackId,
                        title = track.title,
                        artist = main?.artistName ?: track.artistDisplay,
                        album = track.album,
                        year = track.year,
                        tagGenres = input.tagGenres,
                        candidateGenres = cls.genreHints,
                        confirmedGenres = cls.genres.map { it.value },
                        confirmedCountry = cls.country?.value,
                        missingGenre = cls.genres.isEmpty(),
                        missingCountry = cls.country == null,
                    )
                    when (val resp = GeminiClient(apiKey, aiSettings.model).classifyBatch(listOf(prompt))) {
                        is AiBatchResult.Success -> {
                            val pred = resp.predictions.firstOrNull { it.trackId == trackId }
                            val (merged, newArtistCountry) = AiResultMerger.merge(cls, pred, manualTrack, manualArtist)
                            cls = merged
                            if (newArtistCountry != null && artistClass != null) {
                                dao.upsertArtistClassification(
                                    toArtistEntity(
                                        artistClass.copy(country = newArtistCountry, ambiguous = false),
                                        artistEntity?.mbQueriedAt ?: 0L,
                                        artistEntity?.wdQueriedAt ?: 0L,
                                    )
                                )
                            }
                            val aiNote = when {
                                pred == null -> "Gemini (${aiSettings.model}): sin predicción."
                                pred.confidence < AiResultMerger.MIN_CONFIDENCE ->
                                    "Gemini (${aiSettings.model}): baja confianza (${"%.2f".format(pred.confidence)})."
                                else -> "Gemini (${aiSettings.model}): aplicado (confianza ${"%.2f".format(pred.confidence)})."
                            }
                            lines += aiNote; runLog.append(aiNote)
                        }
                        is AiBatchResult.RateLimited -> {
                            cls = cls.copy(reviewReasons = cls.reviewReasons + ReviewReason.AI_RATE_LIMITED)
                            val aiNote = "Gemini: HTTP 429 (reintento en ${resp.retryAfterSeconds ?: 30}s)."
                            lines += aiNote; runLog.append(aiNote)
                        }
                        is AiBatchResult.Error -> {
                            lines += "Gemini: ${resp.message}"; runLog.append("Gemini: ${resp.message}")
                        }
                    }
                }
            }
        }

        val summaryLine = summarizeResult(cls)
        lines += summaryLine
        runLog.append(summaryLine)
        runLog.append(counter.summaryLine("Análisis individual"))

        val logText = lines.takeLast(7).joinToString("\n")
        dao.upsertTrackClassifications(listOf(toEntity(cls, analysisLog = logText)))

        if (main != null && cls.country != null) {
            val siblingIds = dao.trackIdsOfArtists(listOf(main.artistId)).filter { it != trackId }
            if (siblingIds.isNotEmpty()) recomputeRulesOnly(siblingIds)
        }
        return summaryLine
    }

    /**
     * Propagación manual por artista (100 % sin conexión):
     * Aplica país del artista + género(s) base + estado(s) de ánimo (si se marcaron) a todas las
     * canciones del artista principal, conservando década y subgénero individual de cada pista.
     */
    suspend fun saveTrackManualWithArtistPropagation(
        trackId: Long,
        artistId: Long?,
        genres: List<String>?,
        subgenres: List<String>?,
        language: String?,
        decade: Int?,
        artistCountry: String?,
        moods: List<String>? = null,
    ): Int {
        saveBatchTrackCorrection(listOf(trackId), genres, subgenres, language, decade, artistCountry, moods)
        if (artistId == null) return 1

        val now = System.currentTimeMillis()
        val normCountry = Countries.normalize(artistCountry)
        val baseGenres = buildList {
            genres.orEmpty().filter { Taxonomy.genre(it) != null }.forEach { add(it) }
            subgenres.orEmpty().mapNotNull { Taxonomy.parentOf(it) }.forEach { add(it) }
        }.distinct()
        val validMoods = moods?.mapNotNull { Mood.fromId(it)?.id }?.distinct()

        val siblingIds = dao.mainArtistTrackIds(artistId).filter { it != trackId }

        db.withTransaction {
            if (normCountry != null) {
                dao.upsertArtistManual(ArtistManualEntity(artistId, normCountry, now))
            }
            if (baseGenres.isNotEmpty() || !validMoods.isNullOrEmpty()) {
                val baseGenresCsv = baseGenres.joinToString(",")
                val moodsCsv = validMoods?.joinToString(",")
                for (sid in siblingIds) {
                    val prev = dao.trackManual(sid)
                    val nextGenres = if (baseGenresCsv.isNotEmpty()) baseGenresCsv else prev?.genres ?: ""
                    val keptSubs = if (baseGenres.isNotEmpty()) {
                        prev?.subgenres.orEmpty().split(',').filter { s ->
                            s.isNotBlank() && Taxonomy.parentOf(s) in baseGenres
                        }.joinToString(",")
                    } else prev?.subgenres ?: ""
                    val nextMoods = if (!moodsCsv.isNullOrEmpty()) moodsCsv else prev?.moods ?: ""
                    dao.upsertTrackManual(
                        TrackManualEntity(
                            trackId = sid,
                            genres = nextGenres,
                            subgenres = keptSubs,
                            language = prev?.language,
                            decade = prev?.decade,
                            updatedAt = now,
                            moods = nextMoods,
                        )
                    )
                }
            }
        }

        val allAffected = (siblingIds + dao.trackIdsOfArtists(listOf(artistId)) + trackId).distinct()
        recomputeRulesOnly(allAffected, listOf(artistId))
        return siblingIds.size + 1
    }

    /** Aplica una corrección manual a una o varias canciones a la vez. */
    suspend fun saveBatchTrackCorrection(
        trackIds: List<Long>,
        genres: List<String>? = null,
        subgenres: List<String>? = null,
        language: String? = null,
        decade: Int? = null,
        artistCountry: String? = null,
        moods: List<String>? = null,
    ) {
        if (trackIds.isEmpty()) return
        val now = System.currentTimeMillis()
        val normCountry = Countries.normalize(artistCountry)
        val normLang = Languages.normalize(language)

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

                val newMoods = if (moods != null) {
                    moods.mapNotNull { Mood.fromId(it)?.id }.distinct().joinToString(",")
                } else prev?.moods ?: ""

                val newLang = normLang ?: prev?.language
                val newDecade = decade ?: prev?.decade

                if (newGenres.isNotEmpty() || newSubs.isNotEmpty() || newMoods.isNotEmpty() ||
                    newLang != null || newDecade != null
                ) {
                    dao.upsertTrackManual(
                        TrackManualEntity(tid, newGenres, newSubs, newLang, newDecade, now, newMoods)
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

    suspend fun clearTrackManual(trackId: Long) {
        dao.deleteTrackManual(trackId)
        recomputeRulesOnly(listOf(trackId))
    }

    /** Recalcula localmente (sin internet ni IA): reglas + Moods + migración Metal/Rock. */
    suspend fun recomputeRulesOnly(trackIds: List<Long>? = null, extraArtistIds: List<Long> = emptyList()) {
        val tracks = if (trackIds == null) dao.allTracks() else dao.tracksByIds(trackIds)
        val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
        val manualTracks = dao.allTrackManuals().associateBy { it.trackId }
        val manualArtists = dao.allArtistManuals().associateBy { it.artistId }
        val existingArtists = dao.allArtistClasses().associateBy { it.artistId }
        val mbTracks = dao.allMbTrackCaches().associateBy { it.trackId }
        val extTracks = dao.allExternalTrackCaches().associateBy { it.trackId }
        val prevTrackClasses = dao.allTrackClasses().associateBy { it.trackId }

        val artistIds = (tracks.mapNotNull { linksByTrack[it.id]?.firstOrNull()?.artistId } + extraArtistIds).distinct()
        val artistClasses = LinkedHashMap<Long, ArtistClassification>()
        for (aid in artistIds) {
            val prev = existingArtists[aid]
            val manual = manualArtists[aid]?.let { ManualArtistOverride(it.country) }
            val mb = parseMbArtist(prev)
            var ac = RuleClassifier.classifyArtist(aid, manual, mb)
            if (ac.country == null && prev?.country != null && prev.countrySource == DataSource.AI.name) {
                ac = ac.copy(country = SourcedValue(prev.country, DataSource.AI))
            }
            artistClasses[aid] = ac
            dao.upsertArtistClassification(
                toArtistEntity(ac, prev?.mbQueriedAt ?: 0L, prev?.wdQueriedAt ?: 0L)
            )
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
                externalTrack = parseExternalTrack(extTracks[t.id]),
            )
            val prevLog = prevTrackClasses[t.id]?.analysisLog
            toEntity(res, analysisLog = prevLog ?: "Reglas locales: ${summarizeResult(res)}")
        }
        if (updated.isNotEmpty()) dao.upsertTrackClassifications(updated)
    }

    /**
     * Re-evaluación 100 % offline (Fase 6): aplica reglas locales, LanguageDetector y MoodClassifier
     * refinado (usando etiquetas crudas ya cacheadas) sobre toda la biblioteca sin tocar [Manual].
     */
    suspend fun reevaluateOfflineRulesAndMoods(runLog: AnalysisRunLog? = null): OfflineReevalResult {
        val startedAt = System.currentTimeMillis()
        recomputeRulesOnly(null)
        val classes = dao.allTrackClasses()
        val withLang = classes.count { !it.language.isNullOrBlank() }
        val withMoods = classes.count { SourcedJson.decode(it.moodsJson).isNotEmpty() }
        val review = classes.count { it.needsReview }
        val elapsedMs = System.currentTimeMillis() - startedAt
        runLog?.startNewRun("Re-evaluación offline (reglas + idioma + estados de ánimo)")
        runLog?.append(
            "Evaluadas ${classes.size} canciones en ${elapsedMs}ms (sin internet, [Manual] intacto) · " +
                "Idioma=$withLang · Mood=$withMoods · Por revisar=$review"
        )
        return OfflineReevalResult(
            totalTracks = classes.size,
            withLanguage = withLang,
            withMoods = withMoods,
            reviewTracks = review,
        )
    }

    /**
     * Genera lista compacta de artistas con hasta 2 títulos de ejemplo para clasificar con cualquier IA.
     */
    suspend fun exportCompactArtistsForAi(mode: BulkExportMode): Pair<String, Int> {
        val artists = dao.allArtists()
        val tracksById = dao.allTracks().associateBy { it.id }
        val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
        val artistClasses = dao.allArtistClasses().associateBy { it.artistId }
        val trackClasses = dao.allTrackClasses().associateBy { it.trackId }

        val mainTrackIdsByArtist = LinkedHashMap<Long, MutableList<Long>>()
        for ((trackId, links) in linksByTrack) {
            val mainArtistId = links.firstOrNull()?.artistId ?: continue
            mainTrackIdsByArtist.getOrPut(mainArtistId) { ArrayList() }.add(trackId)
        }

        val items = artists.mapNotNull { artist ->
            val trackIds = mainTrackIdsByArtist[artist.id].orEmpty()
            if (trackIds.isEmpty()) return@mapNotNull null
            val sampleTitles = trackIds.mapNotNull { tracksById[it]?.title }
            val aCls = artistClasses[artist.id]
            val missingCountry = aCls?.country.isNullOrBlank()
            val anyTrackIncomplete = trackIds.any { tid ->
                val tc = trackClasses[tid]
                tc == null ||
                    SourcedJson.decode(tc.genresJson).isEmpty() ||
                    SourcedJson.decode(tc.moodsJson).isEmpty() ||
                    tc.language.isNullOrBlank() ||
                    tc.needsReview
            }
            BulkArtistExportItem(
                artistId = artist.id,
                artistName = artist.name,
                sampleTitles = sampleTitles,
                isIncomplete = missingCountry || anyTrackIncomplete,
            )
        }

        val text = BulkTextClassifier.exportCompactArtistList(items, mode)
        val count = if (text.isBlank()) 0 else text.count { it == '\n' } + 1
        return text to count
    }

    /** Analiza texto plano pegado y genera vista previa obligatoria antes de escribir en Room. */
    suspend fun previewBulkTextImport(rawText: String, overwriteManual: Boolean): BulkImportPreview {
        val artists = dao.allArtists()
        val tracks = dao.allTracks()
        val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
        val manualArtists = dao.allArtistManuals().associateBy { it.artistId }
        val manualTracks = dao.allTrackManuals().associateBy { it.trackId }

        val catalog = BulkLibraryCatalog(
            artists = artists.map { a ->
                BulkCatalogArtist(
                    artistId = a.id,
                    name = a.name,
                    hasManualCountry = !manualArtists[a.id]?.country.isNullOrBlank(),
                )
            },
            tracks = tracks.map { t ->
                val links = linksByTrack[t.id].orEmpty()
                val main = links.firstOrNull()
                val tm = manualTracks[t.id]
                BulkCatalogTrack(
                    trackId = t.id,
                    title = t.title,
                    mainArtistId = main?.artistId,
                    mainArtistName = main?.artistName ?: t.artistDisplay,
                    allArtistIds = links.map { it.artistId }.toSet(),
                    hasManualGenres = !tm?.genres.isNullOrBlank() || !tm?.subgenres.isNullOrBlank(),
                    hasManualLanguage = !tm?.language.isNullOrBlank(),
                    hasManualMoods = !tm?.moods.isNullOrBlank(),
                )
            },
        )
        return BulkTextClassifier.previewImport(rawText, catalog, overwriteManual)
    }

    /**
     * Aplica la vista previa confirmada guardando todo con origen [Manual] (protegido contra
     * sobrescrituras de MusicBrainz/Deezer/iTunes/Wikidata). Excepciones `::` tienen prioridad sobre artista.
     */
    suspend fun applyBulkTextImport(
        preview: BulkImportPreview,
        overwriteManual: Boolean,
        markAsReviewed: Boolean = true,
        runLog: AnalysisRunLog? = null,
    ): BulkApplyResult {
        if (!preview.hasApplicableChanges) return BulkApplyResult(0, 0, 0)
        val now = System.currentTimeMillis()
        val exceptionTrackIds = preview.trackExceptions.map { it.trackId }.toSet()
        val touchedTrackIds = LinkedHashSet<Long>()
        val touchedArtistIds = LinkedHashSet<Long>()

        db.withTransaction {
            // 1. Reglas por artista
            for (rule in preview.artistRules) {
                var artistTouched = false
                if (rule.country != null) {
                    val prevArtist = dao.artistManual(rule.artistId)
                    if (prevArtist?.country.isNullOrBlank() || overwriteManual) {
                        dao.upsertArtistManual(ArtistManualEntity(rule.artistId, rule.country, now))
                        touchedArtistIds += rule.artistId
                        artistTouched = true
                    }
                }

                val wantsTrackFields = rule.genres != null || rule.subgenres != null ||
                    rule.language != null || rule.moods != null
                if (wantsTrackFields) {
                    val mainTracks = dao.mainArtistTrackIds(rule.artistId)
                    for (tid in mainTracks) {
                        if (tid in exceptionTrackIds) continue // Excepción por pista tiene prioridad
                        val changed = mergeTrackManual(
                            trackId = tid,
                            genres = rule.genres,
                            subgenres = rule.subgenres,
                            language = rule.language,
                            moods = rule.moods,
                            overwriteManual = overwriteManual,
                            now = now,
                        )
                        if (changed) {
                            touchedTrackIds += tid
                            artistTouched = true
                        }
                    }
                }
                if (artistTouched) touchedArtistIds += rule.artistId
            }

            // 2. Excepciones por canción específica (prioridad sobre artista)
            for (ex in preview.trackExceptions) {
                val exArtistId = ex.artistId
                if (ex.country != null && exArtistId != null) {
                    val prevArtist = dao.artistManual(exArtistId)
                    if (prevArtist?.country.isNullOrBlank() || overwriteManual) {
                        dao.upsertArtistManual(ArtistManualEntity(exArtistId, ex.country, now))
                        touchedArtistIds += exArtistId
                    }
                }
                val changed = mergeTrackManual(
                    trackId = ex.trackId,
                    genres = ex.genres,
                    subgenres = ex.subgenres,
                    language = ex.language,
                    moods = ex.moods,
                    overwriteManual = overwriteManual,
                    now = now,
                )
                if (changed || ex.country != null) {
                    touchedTrackIds += ex.trackId
                    ex.artistId?.let { touchedArtistIds += it }
                }
            }
        }

        val reviewTargets = LinkedHashSet<Long>(touchedTrackIds)
        reviewTargets += preview.matchedTrackIds
        if (touchedArtistIds.isNotEmpty()) {
            val byArtists = dao.trackIdsOfArtists(touchedArtistIds.toList())
            touchedTrackIds += byArtists
            reviewTargets += byArtists
        }
        val allToRecompute = (touchedTrackIds + reviewTargets).toList()
        if (allToRecompute.isNotEmpty() || touchedArtistIds.isNotEmpty()) {
            recomputeRulesOnly(allToRecompute, touchedArtistIds.toList())
        }

        // Si el usuario dejó activo «Marcar canciones importadas como revisadas», limpia «Por revisar»
        // en todas las pistas que coincidieron con artistas o excepciones importadas.
        if (markAsReviewed && reviewTargets.isNotEmpty()) {
            db.withTransaction {
                reviewTargets.chunked(500).forEach { chunk ->
                    dao.markTracksAsReviewed(chunk)
                    dao.markDecadeConfirmed(chunk)
                }
            }
        }

        val result = BulkApplyResult(
            artistsUpdated = touchedArtistIds.size,
            tracksUpdated = touchedTrackIds.size,
            exceptionsApplied = preview.trackExceptions.size,
        )
        runLog?.startNewRun("Importación masiva en texto plano")
        runLog?.append(
            "Aplicado con origen [Manual] (sobrescribir=${if (overwriteManual) "SÍ" else "NO"}): " +
                "${result.artistsUpdated} artistas, ${result.tracksUpdated} canciones (${result.exceptionsApplied} excepciones)."
        )
        return result
    }

    private suspend fun mergeTrackManual(
        trackId: Long,
        genres: List<String>?,
        subgenres: List<String>?,
        language: String?,
        moods: List<String>?,
        overwriteManual: Boolean,
        now: Long,
    ): Boolean {
        val prev = dao.trackManual(trackId)
        val prevHasGenres = !prev?.genres.isNullOrBlank() || !prev?.subgenres.isNullOrBlank()
        val prevHasLang = !prev?.language.isNullOrBlank()
        val prevHasMoods = !prev?.moods.isNullOrBlank()

        val canApplyGenres = (genres != null || subgenres != null) && (!prevHasGenres || overwriteManual)
        val canApplyLang = language != null && (!prevHasLang || overwriteManual)
        val canApplyMoods = moods != null && (!prevHasMoods || overwriteManual)
        if (!canApplyGenres && !canApplyLang && !canApplyMoods) return false

        val nextGenres = if (canApplyGenres) {
            val gSet = LinkedHashSet<String>()
            genres.orEmpty().filter { Taxonomy.genre(it) != null }.forEach { gSet += it }
            subgenres.orEmpty().forEach { s -> Taxonomy.parentOf(s)?.let { gSet += it } }
            gSet.joinToString(",")
        } else prev?.genres ?: ""

        val nextSubs = if (canApplyGenres) {
            subgenres.orEmpty().filter { Taxonomy.parentOf(it) != null }.distinct().joinToString(",")
        } else prev?.subgenres ?: ""

        val nextLang = if (canApplyLang) Languages.normalize(language) else prev?.language
        val nextMoods = if (canApplyMoods) {
            moods.orEmpty().mapNotNull { Mood.fromId(it)?.id }.distinct().joinToString(",")
        } else prev?.moods ?: ""

        dao.upsertTrackManual(
            TrackManualEntity(
                trackId = trackId,
                genres = nextGenres,
                subgenres = nextSubs,
                language = nextLang,
                decade = prev?.decade,
                updatedAt = now,
                moods = nextMoods,
            )
        )
        return true
    }

    suspend fun exportCorrectionsJson(): BackupExportResult {
        val artistsById = dao.allArtists().associateBy { it.id }
        val tracksById = dao.allTracks().associateBy { it.id }
        val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
        val manualArtistsById = dao.allArtistManuals().associateBy { it.artistId }

        val artistItems = manualArtistsById.values.mapNotNull { m ->
            val a = artistsById[m.artistId] ?: return@mapNotNull null
            val country = m.country ?: return@mapNotNull null
            ArtistCorrectionItem(a.normalized, a.name, country)
        }
        val trackItems = dao.allTrackManuals().mapNotNull { m ->
            val t = tracksById[m.trackId] ?: return@mapNotNull null
            val (migG, migS) = Taxonomy.migrateLegacy(
                m.genres.split(',').filter { it.isNotBlank() },
                m.subgenres.split(',').filter { it.isNotBlank() },
            )
            val mainArtistId = linksByTrack[t.id]?.firstOrNull()?.artistId
            val artistCountry = mainArtistId?.let { manualArtistsById[it]?.country }
            TrackCorrectionItem(
                isrc = t.isrc,
                fileName = t.fileName,
                titleNormalized = TextNorm.normalize(t.title),
                artistNormalized = TextNorm.normalize(t.artistDisplay),
                genres = migG,
                subgenres = migS,
                language = m.language,
                decade = m.decade,
                moods = m.moods.split(',').mapNotNull { Mood.fromId(it)?.id }.distinct(),
                country = artistCountry,
            )
        }
        val json = CorrectionsCodec.encode(
            CorrectionsExport(
                version = 1,
                exportedAt = System.currentTimeMillis(),
                artists = artistItems,
                tracks = trackItems,
            )
        )
        return BackupExportResult(
            json = json,
            artistCount = artistItems.size,
            trackCount = trackItems.size,
        )
    }

    suspend fun importCorrectionsJson(raw: String): Pair<Int, Int> {
        val data = CorrectionsCodec.decode(raw)
        val artistsByNorm = dao.allArtists().associateBy { it.normalized }
        val allTracks = dao.allTracks()
        val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
        val byIsrc = allTracks.filter { !it.isrc.isNullOrBlank() }.associateBy { it.isrc!!.trim().uppercase() }
        val byFile = allTracks.associateBy { it.fileName.lowercase() }
        val byTitleArtist = allTracks.associateBy {
            TextNorm.normalize(it.title) + "|" + TextNorm.normalize(it.artistDisplay)
        }

        val now = System.currentTimeMillis()
        val appliedArtistIds = LinkedHashSet<Long>()
        var tracksApplied = 0

        db.withTransaction {
            for (a in data.artists) {
                val target = artistsByNorm[a.artistNormalized] ?: continue
                val country = Countries.normalize(a.country) ?: continue
                dao.upsertArtistManual(ArtistManualEntity(target.id, country, now))
                appliedArtistIds += target.id
            }
            for (t in data.tracks) {
                val target = t.isrc?.trim()?.uppercase()?.let { byIsrc[it] }
                    ?: byFile[t.fileName.lowercase()]
                    ?: byTitleArtist[t.titleNormalized + "|" + t.artistNormalized]
                    ?: continue
                val (genres, subs) = Taxonomy.migrateLegacy(t.genres, t.subgenres)
                val moods = t.moods.mapNotNull { Mood.fromId(it)?.id }.distinct()
                dao.upsertTrackManual(
                    TrackManualEntity(
                        trackId = target.id,
                        genres = genres.joinToString(","),
                        subgenres = subs.joinToString(","),
                        language = Languages.normalize(t.language),
                        decade = t.decade,
                        updatedAt = now,
                        moods = moods.joinToString(","),
                    )
                )
                tracksApplied++
                val trackCountry = Countries.normalize(t.country)
                if (trackCountry != null) {
                    val mainArtistId = linksByTrack[target.id]?.firstOrNull()?.artistId
                    if (mainArtistId != null && mainArtistId !in appliedArtistIds) {
                        dao.upsertArtistManual(ArtistManualEntity(mainArtistId, trackCountry, now))
                        appliedArtistIds += mainArtistId
                    }
                }
            }
        }
        recomputeRulesOnly(null)
        return appliedArtistIds.size to tracksApplied
    }
}
