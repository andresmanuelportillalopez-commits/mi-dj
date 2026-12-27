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
import com.midj.app.MiDjApp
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
import com.midj.core.classify.RuleClassifier
import java.util.concurrent.TimeUnit

/**
 * Worker reanudable de clasificación con cascada gratuita (Fase 4):
 *  1.º MusicBrainz (ISRC `inc=artist-credits` + artista por MBID/nombre, cacheado).
 *  2.º Deezer API (solo canciones que siguen sin género o década, cacheado).
 *  3.º iTunes Search API (respaldo solo si siguen sin género o década, cacheado).
 *  4.º Wikidata API (1 sola vez por artista que siga sin país o género, cacheado).
 *  5.º Reglas locales + Gemini opcional (desactivado por defecto; solo difíciles si está activo).
 */
class ClassifyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as MiDjApp
        val dao = app.db.classification()
        val repo = app.classifier
        val runLog = app.runLog
        val useNetwork = inputData.getBoolean(KEY_USE_NETWORK, true) && isOnline()

        runCatching { setForeground(foregroundInfo("Preparando clasificación…", 0, 0)) }
        runLog.startNewRun(
            if (useNetwork) "Cascada gratuita (MusicBrainz → Deezer → iTunes → Wikidata)"
            else "Clasificación solo reglas (sin internet)"
        )

        return try {
            dao.pruneOrphanTrackClass()
            dao.pruneOrphanArtistClass()

            val tracks = dao.allTracks()
            if (tracks.isEmpty()) {
                runLog.append("Sin canciones en la biblioteca.")
                return Result.success(workDataOf(KEY_MESSAGE to "No hay canciones en la biblioteca todavía."))
            }
            runLog.append("Biblioteca: ${tracks.size} canciones.")

            val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
            val manualTracks = dao.allTrackManuals().associate { it.trackId to repo.parseManualTrack(it)!! }
            val manualArtists = dao.allArtistManuals().associate { it.artistId to ManualArtistOverride(it.country) }
            val existingArtists = dao.allArtistClasses().associateByTo(LinkedHashMap()) { it.artistId }
            val existingMbTracks = dao.allMbTrackCaches().associateByTo(LinkedHashMap()) { it.trackId }
            val existingExtTracks = dao.allExternalTrackCaches().associateByTo(LinkedHashMap()) { it.trackId }
            val prevTrackLogs = dao.allTrackClasses().associate { it.trackId to it.analysisLog }

            val trackTraces = HashMap<Long, MutableList<String>>()
            val artistTraces = HashMap<Long, MutableList<String>>()
            fun addTrackTrace(id: Long, line: String) { trackTraces.getOrPut(id) { mutableListOf() }.add(line) }
            fun addArtistTrace(id: Long, line: String) { artistTraces.getOrPut(id) { mutableListOf() }.add(line) }

            val aiSettings = app.settings.aiNow()
            val discoveredMbids = HashMap<Long, String>()

            val inputs = tracks.map { t ->
                val links = linksByTrack[t.id].orEmpty()
                val main = links.firstOrNull()
                repo.buildTrackInput(t, main?.artistId, main?.artistName, links.map { it.artistName })
            }
            val inputById = inputs.associateBy { it.trackId }

            fun currentPreview(trackId: Long) = RuleClassifier.classifyTrack(
                input = inputById[trackId]!!,
                manualTrack = manualTracks[trackId],
                artistClass = inputById[trackId]!!.mainArtistId?.let { aid ->
                    RuleClassifier.classifyArtist(aid, manualArtists[aid], repo.parseMbArtist(existingArtists[aid]))
                },
                mbTrack = repo.parseMbTrack(existingMbTracks[trackId]),
                externalTrack = repo.parseExternalTrack(existingExtTracks[trackId]),
            )

            if (useNetwork) {
                // ---------- 1.º MusicBrainz ----------
                val mb = MusicBrainzClient(aiSettings.mbContact)
                val isrcTargets = tracks.filter { !it.isrc.isNullOrBlank() && it.id !in existingMbTracks }
                if (isrcTargets.isNotEmpty()) runLog.append("1.º MusicBrainz: consultando ${isrcTargets.size} ISRC…")
                isrcTargets.forEachIndexed { i, t ->
                    if (isStopped) return paused(runLog)
                    report("1/4 MusicBrainz (ISRC)", i + 1, isrcTargets.size)
                    val outcome = mb.lookupIsrc(t.isrc!!)
                    addTrackTrace(t.id, outcome.trace)
                    runLog.append("[${t.title}] ${outcome.trace}")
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

                val uniqueArtists = linksByTrack.values.mapNotNull { it.firstOrNull() }.distinctBy { it.artistId }
                val mbArtistTargets = uniqueArtists.filter { (existingArtists[it.artistId]?.mbQueriedAt ?: 0L) == 0L }
                if (mbArtistTargets.isNotEmpty()) runLog.append("1.º MusicBrainz: consultando ${mbArtistTargets.size} artistas…")
                mbArtistTargets.forEachIndexed { i, link ->
                    if (isStopped) return paused(runLog)
                    report("1/4 MusicBrainz (artistas)", i + 1, mbArtistTargets.size)
                    val mbid = discoveredMbids[link.artistId]
                    val outcome = if (mbid != null) mb.lookupArtistByMbid(mbid, link.artistName)
                    else mb.searchArtistByName(link.artistName)
                    addArtistTrace(link.artistId, outcome.trace)
                    runLog.append(outcome.trace)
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

                // ---------- 2.º Deezer (solo pistas que siguen sin género o década y aún no consultadas) ----------
                val dzTargets = tracks.filter { t ->
                    val cached = existingExtTracks[t.id]
                    if (cached != null && cached.deezerQueriedAt > 0L) return@filter false
                    val p = currentPreview(t.id)
                    p.genres.isEmpty() || p.decade == null
                }
                if (dzTargets.isNotEmpty()) {
                    runLog.append("2.º Deezer: consultando ${dzTargets.size} canciones pendientes…")
                    val deezer = DeezerClient()
                    dzTargets.forEachIndexed { i, t ->
                        if (isStopped) return paused(runLog)
                        report("2/4 Deezer", i + 1, dzTargets.size)
                        val artistName = linksByTrack[t.id]?.firstOrNull()?.artistName ?: t.artistDisplay
                        val res = deezer.lookupTrack(t.isrc, artistName, t.title)
                        addTrackTrace(t.id, res.trace)
                        runLog.append("[${t.title}] ${res.trace}")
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
                    }
                }

                // ---------- 3.º iTunes (respaldo solo si siguen sin género o década tras MB + Deezer) ----------
                val itTargets = tracks.filter { t ->
                    val cached = existingExtTracks[t.id]
                    if (cached != null && cached.itunesQueriedAt > 0L) return@filter false
                    val p = currentPreview(t.id)
                    p.genres.isEmpty() || p.decade == null
                }
                if (itTargets.isNotEmpty()) {
                    runLog.append("3.º iTunes: consultando ${itTargets.size} canciones de respaldo…")
                    val itunes = ItunesClient()
                    itTargets.forEachIndexed { i, t ->
                        if (isStopped) return paused(runLog)
                        report("3/4 iTunes", i + 1, itTargets.size)
                        val artistName = linksByTrack[t.id]?.firstOrNull()?.artistName ?: t.artistDisplay
                        val res = itunes.lookupTrack(artistName, t.title)
                        addTrackTrace(t.id, res.trace)
                        runLog.append("[${t.title}] ${res.trace}")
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
                    }
                }

                // ---------- 4.º Wikidata (1 sola vez por artista que siga sin país o sin género) ----------
                val artistsNeedingWd = uniqueArtists.filter { link ->
                    val prev = existingArtists[link.artistId]
                    if (prev != null && prev.wdQueriedAt > 0L) return@filter false
                    val ac = RuleClassifier.classifyArtist(link.artistId, manualArtists[link.artistId], repo.parseMbArtist(prev))
                    val missingCountry = ac.country == null
                    val anyMissingGenre = tracks.any { t ->
                        linksByTrack[t.id]?.firstOrNull()?.artistId == link.artistId && currentPreview(t.id).genres.isEmpty()
                    }
                    missingCountry || anyMissingGenre
                }
                if (artistsNeedingWd.isNotEmpty()) {
                    runLog.append("4.º Wikidata: consultando ${artistsNeedingWd.size} artistas (1 vez c/u)…")
                    val wdClient = WikidataClient(aiSettings.mbContact)
                    artistsNeedingWd.forEachIndexed { i, link ->
                        if (isStopped) return paused(runLog)
                        report("4/4 Wikidata (artistas)", i + 1, artistsNeedingWd.size)
                        val wd = wdClient.lookupArtist(link.artistName)
                        addArtistTrace(link.artistId, wd.trace)
                        runLog.append(wd.trace)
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
            }

            // ---------- 5.º Reglas finales + Gemini opcional (desactivado por defecto) ----------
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
            runLog.append(
                if (config.canCallAi) "IA activa (${aiSettings.model}): se enviarán solo las difíciles restantes."
                else "IA desactivada o sin clave: todo resuelto con cascada gratuita y reglas."
            )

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
                        val lines = buildList {
                            trackTraces[c.trackId]?.forEach { add(it) }
                            c.mainArtistId?.let { artistTraces[it] }?.forEach { add(it) }
                            add(repo.summarizeResult(c))
                        }
                        val logText = if (lines.size > 1) lines.takeLast(5).joinToString("\n")
                        else prevTrackLogs[c.trackId]?.takeIf { it.isNotBlank() }?.let {
                            val old = it.lines().filterNot { l -> l.startsWith("Resultado:") }.takeLast(3)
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

            if (summary.rateLimited) {
                runLog.append("Gemini devolvió HTTP 429 (reintento en ${summary.retryAfterSeconds ?: 30} s).")
                if (runAttemptCount < 3) return Result.retry()
            } else if (summary.errorMessage != null) {
                runLog.append("Aviso IA: ${summary.errorMessage}")
            }

            val msg = buildString {
                append("Clasificación lista: ${summary.totalTracks} canciones")
                if (summary.aiBatchesSent > 0) append(", IA actualizó ${summary.aiUpdatedTracks}")
                append(", ${summary.reviewCount} por revisar.")
                if (summary.rateLimited) append(" Gemini devolvió límite 429; lo confirmado se conservó.")
                else if (summary.errorMessage != null) append(" Aviso IA: ${summary.errorMessage}")
            }
            runLog.append(msg)
            Result.success(workDataOf(KEY_MESSAGE to msg, KEY_REVIEW_COUNT to summary.reviewCount))
        } catch (e: Exception) {
            val err = "Error al clasificar: ${e.message ?: e.javaClass.simpleName}"
            runLog.append(err)
            Result.failure(workDataOf(KEY_MESSAGE to err))
        }
    }

    private fun paused(runLog: AnalysisRunLog): Result {
        runLog.append("Clasificación detenida por el usuario (progreso y cachés guardados).")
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
