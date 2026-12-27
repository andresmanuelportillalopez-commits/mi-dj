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
            val (migG, migS) = Taxonomy.migrateLegacy(
                m.genres.split(',').filter { it.isNotBlank() },
                m.subgenres.split(',').filter { it.isNotBlank() },
            )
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
            }
        }
        recomputeRulesOnly(null)
        return artistsApplied to tracksApplied
    }
}
