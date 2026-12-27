package com.midj.app.classify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.midj.app.BuildConfig
import com.midj.app.MiDjApp
import com.midj.app.data.AppDatabase
import com.midj.app.data.ArtistClassificationEntity
import com.midj.app.data.ExternalTrackCacheEntity
import com.midj.app.data.MbTrackCacheEntity
import com.midj.core.classify.ClassificationConfig
import com.midj.core.classify.ClassificationOrchestrator
import com.midj.core.classify.DataSource
import com.midj.core.classify.ExternalTrackInfo
import com.midj.core.classify.ManualArtistOverride
import com.midj.core.classify.MbArtistInfo
import com.midj.core.classify.MbTrackInfo
import com.midj.core.classify.ReviewReason
import com.midj.core.classify.RuleClassifier
import com.midj.core.classify.TrackClassification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Worker reanudable de clasificación con cascada gratuita y diagnóstico estructurado en 5 etapas (Fase 5):
 *  - Etapa 1/5: Reglas locales + Moods
 *  - Etapa 2/5: MusicBrainz (ISRC inc=artist-credits + Artista)
 *  - Etapa 3/5: Deezer
 *  - Etapa 4/5: iTunes
 *  - Etapa 5/5: Wikidata (por artista)
 *  + Gemini opcional (desactivado por defecto) + Resumen final completo por fuente y por motivo de revisión.
 */
class ClassifyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as MiDjApp
        val dao = app.db.classification()
        val repo = app.classifier
        val runLog = app.runLog
        val useNetwork = inputData.getBoolean(KEY_USE_NETWORK, true) && isOnline()
        val totalCounter = StageCounter()
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

        runCatching { setForeground(foregroundInfo("Preparando clasificación…", 0, 0)) }
        runLog.startNewRun(
            if (useNetwork) "Corrida de clasificación (cascada gratuita)"
            else "Corrida solo reglas locales + Moods (sin internet)"
        )

        return try {
            dao.pruneOrphanTrackClass()
            dao.pruneOrphanArtistClass()

            val tracks = dao.allTracks()
            if (tracks.isEmpty()) {
                runLog.append("Biblioteca vacía (0 canciones).")
                return Result.success(workDataOf(KEY_MESSAGE to "No hay canciones en la biblioteca todavía."))
            }

            val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
            val manualTracks = dao.allTrackManuals().associate { it.trackId to repo.parseManualTrack(it)!! }
            val manualArtists = dao.allArtistManuals().associate { it.artistId to ManualArtistOverride(it.country) }
            val existingArtists = dao.allArtistClasses().associateByTo(LinkedHashMap()) { it.artistId }
            val existingMbTracks = dao.allMbTrackCaches().associateByTo(LinkedHashMap()) { it.trackId }
            val existingExtTracks = dao.allExternalTrackCaches().associateByTo(LinkedHashMap()) { it.trackId }
            val prevTrackLogs = dao.allTrackClasses().associate { it.trackId to it.analysisLog }

            val aiSettings = app.settings.aiNow()
            val uniqueArtists = linksByTrack.values.mapNotNull { it.firstOrNull() }.distinctBy { it.artistId }

            // Encabezado inicial de diagnóstico
            runLog.appendRaw("Fecha/hora: ${dateFmt.format(Date())} · App v${BuildConfig.VERSION_NAME} · Room v${AppDatabase.SCHEMA_VERSION}")
            runLog.appendRaw(
                "Biblioteca: ${tracks.size} canciones · ${uniqueArtists.size} artistas principales · " +
                    "Caché previa: MB-ISRC=${existingMbTracks.size}, Ext=${existingExtTracks.size}, " +
                    "MB-Art=${existingArtists.values.count { it.mbQueriedAt > 0 }}, WD-Art=${existingArtists.values.count { it.wdQueriedAt > 0 }}"
            )
            runLog.appendRaw(
                "Modo: ${if (useNetwork) "RED + CACHÉ" else "SIN INTERNET (solo reglas)"} · " +
                    "Gemini IA: ${if (aiSettings.enabled && aiSettings.hasApiKey) "ACTIVA (${aiSettings.model})" else "DESACTIVADA"}"
            )

            val trackTraces = HashMap<Long, MutableList<String>>()
            val artistTraces = HashMap<Long, MutableList<String>>()
            fun addTrackTrace(id: Long, line: String) { trackTraces.getOrPut(id) { mutableListOf() }.add(line) }
            fun addArtistTrace(id: Long, line: String) { artistTraces.getOrPut(id) { mutableListOf() }.add(line) }

            val inputs = tracks.map { t ->
                val links = linksByTrack[t.id].orEmpty()
                val main = links.firstOrNull()
                repo.buildTrackInput(t, main?.artistId, main?.artistName, links.map { it.artistName })
            }
            val inputById = inputs.associateBy { it.trackId }

            fun currentPreview(trackId: Long): TrackClassification = RuleClassifier.classifyTrack(
                input = inputById[trackId]!!,
                manualTrack = manualTracks[trackId],
                artistClass = inputById[trackId]!!.mainArtistId?.let { aid ->
                    RuleClassifier.classifyArtist(aid, manualArtists[aid], repo.parseMbArtist(existingArtists[aid]))
                },
                mbTrack = repo.parseMbTrack(existingMbTracks[trackId]),
                externalTrack = repo.parseExternalTrack(existingExtTracks[trackId]),
            )

            // ---------- Etapa 1/5: Reglas locales + Moods ----------
            val st1 = StageCounter()
            runLog.appendRaw("")
            runLog.append("=== Etapa 1/5: Reglas locales + Moods ===")
            report("Etapa 1/5: Reglas + Moods", 0, tracks.size)
            var resolvedByRules = 0
            var moodsResolved = 0
            tracks.forEach { t ->
                val p = currentPreview(t.id)
                if (!p.isDifficult) resolvedByRules++
                if (p.moods.isNotEmpty()) moodsResolved++
            }
            st1.cacheHits = resolvedByRules
            runLog.append("Resueltas sin red (manual/etiquetas/caché): $resolvedByRules/${tracks.size} · Con estado de ánimo: $moodsResolved/${tracks.size} · Pendientes de red: ${tracks.size - resolvedByRules}")
            runLog.append(st1.summaryLine("Etapa 1/5"))
            totalCounter.mergeFrom(st1)

            val discoveredMbids = HashMap<Long, String>()

            if (useNetwork) {
                // ---------- Etapa 2/5: MusicBrainz (ISRC + Artista) ----------
                val st2 = StageCounter()
                runLog.appendRaw("")
                runLog.append("=== Etapa 2/5: MusicBrainz (ISRC + Artista) ===")
                val mb = MusicBrainzClient(aiSettings.mbContact)
                val isrcWithTag = tracks.filter { !it.isrc.isNullOrBlank() }
                val isrcTargets = isrcWithTag.filter { it.id !in existingMbTracks }
                st2.cacheHits += (isrcWithTag.size - isrcTargets.size)
                runLog.append("ISRC por consultar: ${isrcTargets.size} (en caché: ${isrcWithTag.size - isrcTargets.size})")

                isrcTargets.forEachIndexed { i, t ->
                    if (isStopped) return paused(runLog, totalCounter)
                    report("Etapa 2/5: MusicBrainz ISRC", i + 1, isrcTargets.size)
                    val outcome = mb.lookupIsrc(t.isrc!!)
                    st2.record(outcome.stats)
                    addTrackTrace(t.id, outcome.trace)
                    runLog.append("[${i + 1}/${isrcTargets.size}] ${t.title} · ${outcome.trace}")
                    val info = outcome.data
                    val entity = MbTrackCacheEntity(
                        trackId = t.id,
                        recordingGenres = info?.recordingGenres.orEmpty().joinToString("\u001F"),
                        mainArtistMbid = info?.mainArtistMbid,
                        queriedAt = System.currentTimeMillis(),
                    )
                    dao.upsertMbTrackCache(entity)
                    existingMbTracks[t.id] = entity
                    val mainAid = linksByTrack[t.id]?.firstOrNull()?.artistId
                    if (mainAid != null && info?.mainArtistMbid != null) {
                        discoveredMbids.putIfAbsent(mainAid, info.mainArtistMbid!!)
                    }
                }
                for (t in tracks) {
                    val mainAid = linksByTrack[t.id]?.firstOrNull()?.artistId ?: continue
                    val cachedMbid = existingMbTracks[t.id]?.mainArtistMbid ?: continue
                    discoveredMbids.putIfAbsent(mainAid, cachedMbid)
                }

                val mbArtistTargets = uniqueArtists.filter { (existingArtists[it.artistId]?.mbQueriedAt ?: 0L) == 0L }
                st2.cacheHits += (uniqueArtists.size - mbArtistTargets.size)
                runLog.append("Artistas MB por consultar: ${mbArtistTargets.size} (en caché: ${uniqueArtists.size - mbArtistTargets.size})")

                mbArtistTargets.forEachIndexed { i, link ->
                    if (isStopped) return paused(runLog, totalCounter)
                    report("Etapa 2/5: MusicBrainz Artistas", i + 1, mbArtistTargets.size)
                    val mbid = discoveredMbids[link.artistId]
                    val outcome = if (mbid != null) mb.lookupArtistByMbid(mbid, link.artistName)
                    else mb.searchArtistByName(link.artistName)
                    st2.record(outcome.stats)
                    addArtistTrace(link.artistId, outcome.trace)
                    runLog.append("[${i + 1}/${mbArtistTargets.size}] ${outcome.trace}")
                    val info = outcome.data
                    val prev = existingArtists[link.artistId]
                    val saved = ArtistClassificationEntity(
                        artistId = link.artistId,
                        mbid = info?.mbid ?: mbid ?: prev?.mbid,
                        country = info?.country ?: prev?.country,
                        countrySource = if (info?.country != null) DataSource.MUSICBRAINZ.name else prev?.countrySource,
                        mbGenres = info?.genres.orEmpty().joinToString("\u001F"),
                        mbAmbiguous = info?.ambiguous == true,
                        mbQueriedAt = System.currentTimeMillis(),
                        wdCountry = prev?.wdCountry,
                        wdGenres = prev?.wdGenres ?: "",
                        wdQueriedAt = prev?.wdQueriedAt ?: 0L,
                        wdEntityId = prev?.wdEntityId,
                    )
                    dao.upsertArtistClassification(saved)
                    existingArtists[link.artistId] = saved
                }
                runLog.append(st2.summaryLine("Etapa 2/5: MusicBrainz"))
                totalCounter.mergeFrom(st2)

                // ---------- Etapa 3/5: Deezer ----------
                val st3 = StageCounter()
                runLog.appendRaw("")
                runLog.append("=== Etapa 3/5: Deezer ===")
                val dzCandidates = tracks.filter { t ->
                    val p = currentPreview(t.id)
                    p.genres.isEmpty() || p.decade == null
                }
                val dzTargets = dzCandidates.filter { t -> (existingExtTracks[t.id]?.deezerQueriedAt ?: 0L) == 0L }
                st3.cacheHits += (dzCandidates.size - dzTargets.size)
                runLog.append("Canciones para Deezer: ${dzTargets.size} (en caché: ${dzCandidates.size - dzTargets.size})")

                if (dzTargets.isNotEmpty()) {
                    val deezer = DeezerClient()
                    dzTargets.forEachIndexed { i, t ->
                        if (isStopped) return paused(runLog, totalCounter)
                        report("Etapa 3/5: Deezer", i + 1, dzTargets.size)
                        val artistName = linksByTrack[t.id]?.firstOrNull()?.artistName ?: t.artistDisplay
                        val res = deezer.lookupTrack(t.isrc, artistName, t.title)
                        st3.record(res.stats)
                        val prev = existingExtTracks[t.id]
                        val ent = ExternalTrackCacheEntity(
                            trackId = t.id,
                            deezerGenres = res.genres.joinToString("\u001F"),
                            deezerYear = res.year,
                            deezerQueriedAt = System.currentTimeMillis(),
                            itunesGenres = prev?.itunesGenres ?: "",
                            itunesYear = prev?.itunesYear,
                            itunesQueriedAt = prev?.itunesQueriedAt ?: 0L,
                        )
                        dao.upsertExternalTrackCache(ent)
                        existingExtTracks[t.id] = ent
                        val after = currentPreview(t.id)
                        val line = "${res.trace} → ${repo.summarizeResult(after)}"
                        addTrackTrace(t.id, line)
                        runLog.append("[${i + 1}/${dzTargets.size}] ${t.title} · $line")
                    }
                }
                runLog.append(st3.summaryLine("Etapa 3/5: Deezer"))
                totalCounter.mergeFrom(st3)

                // ---------- Etapa 4/5: iTunes ----------
                val st4 = StageCounter()
                runLog.appendRaw("")
                runLog.append("=== Etapa 4/5: iTunes ===")
                val itCandidates = tracks.filter { t ->
                    val p = currentPreview(t.id)
                    p.genres.isEmpty() || p.decade == null
                }
                val itTargets = itCandidates.filter { t -> (existingExtTracks[t.id]?.itunesQueriedAt ?: 0L) == 0L }
                st4.cacheHits += (itCandidates.size - itTargets.size)
                runLog.append("Canciones de respaldo para iTunes: ${itTargets.size} (en caché: ${itCandidates.size - itTargets.size})")

                if (itTargets.isNotEmpty()) {
                    val itunes = ItunesClient()
                    itTargets.forEachIndexed { i, t ->
                        if (isStopped) return paused(runLog, totalCounter)
                        report("Etapa 4/5: iTunes", i + 1, itTargets.size)
                        val artistName = linksByTrack[t.id]?.firstOrNull()?.artistName ?: t.artistDisplay
                        val res = itunes.lookupTrack(artistName, t.title)
                        st4.record(res.stats)
                        val prev = existingExtTracks[t.id]
                        val ent = ExternalTrackCacheEntity(
                            trackId = t.id,
                            deezerGenres = prev?.deezerGenres ?: "",
                            deezerYear = prev?.deezerYear,
                            deezerQueriedAt = prev?.deezerQueriedAt ?: 0L,
                            itunesGenres = res.genres.joinToString("\u001F"),
                            itunesYear = res.year,
                            itunesQueriedAt = System.currentTimeMillis(),
                        )
                        dao.upsertExternalTrackCache(ent)
                        existingExtTracks[t.id] = ent
                        val after = currentPreview(t.id)
                        val line = "${res.trace} → ${repo.summarizeResult(after)}"
                        addTrackTrace(t.id, line)
                        runLog.append("[${i + 1}/${itTargets.size}] ${t.title} · $line")
                    }
                }
                runLog.append(st4.summaryLine("Etapa 4/5: iTunes"))
                totalCounter.mergeFrom(st4)

                // ---------- Etapa 5/5: Wikidata (1 vez por artista) ----------
                val st5 = StageCounter()
                runLog.appendRaw("")
                runLog.append("=== Etapa 5/5: Wikidata (por artista) ===")
                val wdCandidates = uniqueArtists.filter { link ->
                    val prev = existingArtists[link.artistId]
                    val ac = RuleClassifier.classifyArtist(link.artistId, manualArtists[link.artistId], repo.parseMbArtist(prev))
                    val missingCountry = ac.country == null
                    val anyMissingGenre = tracks.any { t ->
                        linksByTrack[t.id]?.firstOrNull()?.artistId == link.artistId && currentPreview(t.id).genres.isEmpty()
                    }
                    missingCountry || anyMissingGenre
                }
                val wdTargets = wdCandidates.filter { link -> (existingArtists[link.artistId]?.wdQueriedAt ?: 0L) == 0L }
                st5.cacheHits += (wdCandidates.size - wdTargets.size)
                runLog.append("Artistas para Wikidata: ${wdTargets.size} (en caché: ${wdCandidates.size - wdTargets.size})")

                if (wdTargets.isNotEmpty()) {
                    val wdClient = WikidataClient(aiSettings.mbContact)
                    wdTargets.forEachIndexed { i, link ->
                        if (isStopped) return paused(runLog, totalCounter)
                        report("Etapa 5/5: Wikidata", i + 1, wdTargets.size)
                        val wd = wdClient.lookupArtist(link.artistName)
                        st5.record(wd.stats)
                        addArtistTrace(link.artistId, wd.trace)
                        runLog.append("[${i + 1}/${wdTargets.size}] ${wd.trace}")
                        val prev = existingArtists[link.artistId]
                        val keepMbCountry = prev?.country != null && prev.countrySource == DataSource.MUSICBRAINZ.name
                        val saved = ArtistClassificationEntity(
                            artistId = link.artistId,
                            mbid = prev?.mbid,
                            country = if (keepMbCountry) prev!!.country else (wd.country ?: prev?.country),
                            countrySource = if (keepMbCountry) prev!!.countrySource
                            else if (wd.country != null) DataSource.WIKIDATA.name else prev?.countrySource,
                            mbGenres = prev?.mbGenres ?: "",
                            mbAmbiguous = prev?.mbAmbiguous == true,
                            mbQueriedAt = prev?.mbQueriedAt ?: 0L,
                            wdCountry = wd.country,
                            wdGenres = wd.genres.joinToString("\u001F"),
                            wdQueriedAt = System.currentTimeMillis(),
                            wdEntityId = wd.entityId,
                        )
                        dao.upsertArtistClassification(saved)
                        existingArtists[link.artistId] = saved
                    }
                }
                runLog.append(st5.summaryLine("Etapa 5/5: Wikidata"))
                totalCounter.mergeFrom(st5)
            }

            // ---------- Consolidación final + Gemini opcional ----------
            val mbTracksMap: Map<Long, MbTrackInfo> = existingMbTracks.mapValues { repo.parseMbTrack(it.value)!! }
            val extTracksMap: Map<Long, ExternalTrackInfo> = existingExtTracks.mapValues { repo.parseExternalTrack(it.value)!! }
            val mbArtistsMap: Map<Long, MbArtistInfo> = existingArtists.mapValues { repo.parseMbArtist(it.value)!! }

            val apiKey = if (aiSettings.enabled && useNetwork) app.settings.getGeminiApiKey() else null
            val aiClient = if (!apiKey.isNullOrBlank()) GeminiClient(apiKey, aiSettings.model) else null
            val config = ClassificationConfig(
                aiEnabled = aiSettings.enabled,
                hasApiKey = !apiKey.isNullOrBlank(),
                isOnline = useNetwork,
                batchSize = 20,
            )

            val finalResults = LinkedHashMap<Long, TrackClassification>()
            val summary = ClassificationOrchestrator(aiClient).run(
                tracks = inputs,
                manualTracks = manualTracks,
                manualArtists = manualArtists,
                mbTracks = mbTracksMap,
                mbArtists = mbArtistsMap,
                config = config,
                externalTracks = extTracksMap,
                onSaveArtist = { ac ->
                    val prev = existingArtists[ac.artistId]
                    val ent = repo.toArtistEntity(ac, prev?.mbQueriedAt ?: 0L, prev?.wdQueriedAt ?: 0L)
                    dao.upsertArtistClassification(ent)
                    existingArtists[ac.artistId] = ent
                },
                onSaveTracks = { list ->
                    val entities = list.map { c ->
                        finalResults[c.trackId] = c
                        val lines = buildList {
                            trackTraces[c.trackId]?.forEach { add(it) }
                            c.mainArtistId?.let { artistTraces[it] }?.forEach { add(it) }
                            add(repo.summarizeResult(c))
                        }
                        val logText = if (lines.size > 1) lines.takeLast(6).joinToString("\n")
                        else prevTrackLogs[c.trackId]?.takeIf { it.isNotBlank() }?.let {
                            val old = it.lines().filterNot { l -> l.startsWith("Mapeo:") || l.startsWith("Resultado:") }.takeLast(4)
                            (old + lines.first()).joinToString("\n")
                        } ?: lines.first()
                        repo.toEntity(c, analysisLog = logText)
                    }
                    dao.upsertTrackClassifications(entities)
                },
                onProgress = { phase, done, total ->
                    report(phase, done, total)
                    if (phase.startsWith("IA")) runLog.append("$phase ($done/$total)")
                },
            )

            // ---------- Resumen final detallado ----------
            val sourceCounts = LinkedHashMap<DataSource, Int>().apply { DataSource.entries.forEach { put(it, 0) } }
            val reasonCounts = LinkedHashMap<ReviewReason, Int>()
            var withMoodCount = 0
            for (c in finalResults.values) {
                val trackSources = LinkedHashSet<DataSource>()
                c.genres.forEach { trackSources += it.source }
                c.subgenres.forEach { trackSources += it.source }
                c.moods.forEach { trackSources += it.source }
                c.country?.let { trackSources += it.source }
                c.language?.let { trackSources += it.source }
                c.decade?.let { trackSources += it.source }
                trackSources.forEach { s -> sourceCounts[s] = (sourceCounts[s] ?: 0) + 1 }
                if (c.moods.isNotEmpty()) withMoodCount++
                c.reviewReasons.forEach { r -> reasonCounts[r] = (reasonCounts[r] ?: 0) + 1 }
            }

            runLog.appendRaw("")
            runLog.append("=== Resumen final ===")
            runLog.appendRaw("Duración total: ${totalCounter.elapsedLabel()} · Procesadas: ${summary.totalTracks} · Con Mood: $withMoodCount")
            runLog.appendRaw(
                "Canciones con datos por fuente: " +
                    sourceCounts.entries.filter { it.value > 0 }.joinToString(" · ") { "${it.key.label}=${it.value}" }
            )
            runLog.appendRaw(totalCounter.summaryLine("Totales de red y caché"))
            if (reasonCounts.isEmpty()) {
                runLog.appendRaw("Por revisar: 0 canciones.")
            } else {
                runLog.appendRaw(
                    "Por revisar (${summary.reviewCount} canciones) por motivo: " +
                        reasonCounts.entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key.label}=${it.value}" }
                )
            }

            if (summary.rateLimited) {
                runLog.append("Gemini devolvió HTTP 429 (reintento en ${summary.retryAfterSeconds ?: 30}s).")
                if (runAttemptCount < 3) return Result.retry()
            } else if (summary.errorMessage != null) {
                runLog.append("Aviso IA: ${summary.errorMessage}")
            }

            val msg = buildString {
                append("Clasificación lista (${totalCounter.elapsedLabel()}): ${summary.totalTracks} canciones, ")
                append("$withMoodCount con ambiente, ${summary.reviewCount} por revisar.")
                if (summary.rateLimited) append(" Gemini devolvió límite 429; lo confirmado se conservó.")
                else if (summary.errorMessage != null) append(" Aviso IA: ${summary.errorMessage}")
            }
            Result.success(workDataOf(KEY_MESSAGE to msg, KEY_REVIEW_COUNT to summary.reviewCount))
        } catch (e: Exception) {
            val err = "Error al clasificar: ${e.message ?: e.javaClass.simpleName}"
            runLog.append(err)
            Result.failure(workDataOf(KEY_MESSAGE to err))
        }
    }

    private fun paused(runLog: AnalysisRunLog, counter: StageCounter): Result {
        runLog.append("Clasificación detenida por el usuario (progreso y cachés guardados).")
        runLog.appendRaw(counter.summaryLine("Parcial hasta pausa"))
        return Result.success(workDataOf(KEY_MESSAGE to "Clasificación detenida (progreso guardado)."))
    }

    private suspend fun report(phase: String, done: Int, total: Int) {
        setProgress(workDataOf(KEY_PHASE to phase, KEY_DONE to done, KEY_TOTAL to total))
        if (done == 0 || done == total || done % 5 == 0) {
            runCatching { setForeground(foregroundInfo(phase, done, total)) }
        }
    }

    private fun isOnline(): Boolean {
        val cm = applicationContext.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Clasificando música…", 0, 0)

    private fun foregroundInfo(phase: String, done: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Clasificación de música", NotificationManager.IMPORTANCE_LOW))
        }
        val text = if (total > 0) "$phase: $done de $total" else phase
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Clasificando biblioteca")
            .setContentText(text)
            .setProgress(total, done, total == 0)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(NOTIF_ID, n)
    }

    companion object {
        const val NAME = "clasificacion"
        const val KEY_USE_NETWORK = "use_network"
        const val KEY_PHASE = "phase"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_MESSAGE = "message"
        const val KEY_REVIEW_COUNT = "review_count"
        private const val CHANNEL = "classify"
        private const val NOTIF_ID = 4202

        fun start(context: Context, useNetwork: Boolean = true) {
            val req = OneTimeWorkRequestBuilder<ClassifyWorker>()
                .setInputData(workDataOf(KEY_USE_NETWORK to useNetwork))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
