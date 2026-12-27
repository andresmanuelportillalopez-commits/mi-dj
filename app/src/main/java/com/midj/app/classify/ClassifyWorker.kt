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
import com.midj.app.data.MbTrackCacheEntity
import com.midj.core.classify.ClassificationConfig
import com.midj.core.classify.ClassificationOrchestrator
import com.midj.core.classify.DataSource
import com.midj.core.classify.ManualArtistOverride
import com.midj.core.classify.MbArtistInfo
import com.midj.core.classify.MbTrackInfo
import java.util.concurrent.TimeUnit

/**
 * Worker reanudable de clasificación (Fase 2 + trazas ligeras de Fase 3):
 *  1. MusicBrainz (si hay internet y no está en caché; 1 req cada 1,1 s; guarda cada consulta).
 *  2. Reglas locales (Manual > Etiquetas > MusicBrainz).
 *  3. Gemini REST SOLO para canciones difíciles y SOLO si "Usar IA" + clave + internet.
 *  4. Registra los últimos 200 eventos en `AnalysisRunLog` y un resumen corto por canción.
 */
class ClassifyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as MiDjApp
        val dao = app.db.classification()
        val repo = app.classifier
        val runLog = app.runLog
        val useNetwork = inputData.getBoolean(KEY_USE_NETWORK, true) && isOnline()

        runCatching { setForeground(foregroundInfo("Preparando clasificación…", 0, 0)) }
        runLog.startNewRun(if (useNetwork) "Clasificación completa (MusicBrainz + reglas)" else "Clasificación solo reglas (sin internet)")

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
            val prevTrackLogs = dao.allTrackClasses().associate { it.trackId to it.analysisLog }

            // Trazas ligeras acumuladas durante esta corrida (por canción y por artista).
            val isrcTraces = HashMap<Long, String>()
            val artistTraces = HashMap<Long, String>()

            val aiSettings = app.settings.aiNow()
            val discoveredMbids = HashMap<Long, String>()

            // ---------- Paso 1: MusicBrainz ----------
            if (useNetwork) {
                val mb = MusicBrainzClient(aiSettings.mbContact)

                val isrcTargets = tracks.filter { !it.isrc.isNullOrBlank() && it.id !in existingMbTracks }
                if (isrcTargets.isNotEmpty()) runLog.append("MusicBrainz: consultando ${isrcTargets.size} ISRC nuevos…")
                isrcTargets.forEachIndexed { i, t ->
                    if (isStopped) {
                        runLog.append("Clasificación detenida por el usuario (progreso guardado).")
                        return Result.success(workDataOf(KEY_MESSAGE to "Clasificación pausada (progreso guardado)."))
                    }
                    report("MusicBrainz (ISRC)", i + 1, isrcTargets.size)
                    val outcome = mb.lookupIsrc(t.isrc!!)
                    isrcTraces[t.id] = outcome.trace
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
                val artistTargets = uniqueArtists.filter { (existingArtists[it.artistId]?.mbQueriedAt ?: 0L) == 0L }
                if (artistTargets.isNotEmpty()) runLog.append("MusicBrainz: consultando ${artistTargets.size} artistas nuevos…")
                artistTargets.forEachIndexed { i, link ->
                    if (isStopped) {
                        runLog.append("Clasificación detenida por el usuario (progreso guardado).")
                        return Result.success(workDataOf(KEY_MESSAGE to "Clasificación pausada (progreso guardado)."))
                    }
                    report("MusicBrainz (artistas)", i + 1, artistTargets.size)
                    val mbid = discoveredMbids[link.artistId]
                    val outcome = if (mbid != null) mb.lookupArtistByMbid(mbid, link.artistName)
                    else mb.searchArtistByName(link.artistName)
                    artistTraces[link.artistId] = outcome.trace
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
                    )
                    dao.upsertArtistClassification(saved)
                    existingArtists[link.artistId] = saved
                }
            }

            // ---------- Paso 2 y 3: Reglas + Gemini opcional ----------
            val inputs = tracks.map { t ->
                val links = linksByTrack[t.id].orEmpty()
                val main = links.firstOrNull()
                repo.buildTrackInput(t, main?.artistId, main?.artistName, links.map { it.artistName })
            }
            val mbTracksMap: Map<Long, MbTrackInfo> = existingMbTracks.mapValues { repo.parseMbTrack(it.value)!! }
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
                if (config.canCallAi) "IA activa (${aiSettings.model}): se enviarán solo canciones difíciles."
                else "IA inactiva (${if (!aiSettings.enabled) "interruptor apagado" else if (apiKey.isNullOrBlank()) "sin clave" else "sin internet"})."
            )

            val summary = ClassificationOrchestrator(aiClient).run(
                tracks = inputs,
                manualTracks = manualTracks,
                manualArtists = manualArtists,
                mbTracks = mbTracksMap,
                mbArtists = mbArtistsMap,
                config = config,
                onSaveArtist = { ac ->
                    val prev = existingArtists[ac.artistId]
                    val ent = repo.toArtistEntity(ac, prev?.mbQueriedAt ?: 0L)
                    dao.upsertArtistClassification(ent)
                    existingArtists[ac.artistId] = ent
                },
                onSaveTracks = { list ->
                    val entities = list.map { c ->
                        val lines = buildList {
                            isrcTraces[c.trackId]?.let { add(it) }
                            c.mainArtistId?.let { artistTraces[it] }?.let { add(it) }
                            add(repo.summarizeResult(c))
                        }
                        val logText = if (lines.size > 1) lines.takeLast(5).joinToString("\n")
                        else prevTrackLogs[c.trackId]?.takeIf { it.isNotBlank() }?.let {
                            // Actualiza la última línea de resultado conservando la traza de MB previa.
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
                runLog.append("Gemini devolvió HTTP 429 (reintento en ${summary.retryAfterSeconds ?: 30} s). Se conservó lo confirmado.")
                if (runAttemptCount < 3) return Result.retry()
            } else if (summary.errorMessage != null) {
                runLog.append("Aviso IA: ${summary.errorMessage}")
            }

            val msg = buildString {
                append("Clasificación lista: ${summary.totalTracks} canciones")
                if (summary.aiBatchesSent > 0) append(", IA actualizó ${summary.aiUpdatedTracks}")
                append(", ${summary.reviewCount} por revisar.")
                if (summary.rateLimited) {
                    append(" Gemini devolvió límite 429; se conservó lo confirmado y el resto quedó en Por revisar.")
                } else if (summary.errorMessage != null) {
                    append(" Aviso IA: ${summary.errorMessage}")
                }
            }
            runLog.append(msg)
            Result.success(workDataOf(KEY_MESSAGE to msg, KEY_REVIEW_COUNT to summary.reviewCount))
        } catch (e: Exception) {
            val err = "Error al clasificar: ${e.message ?: e.javaClass.simpleName}"
            runLog.append(err)
            Result.failure(workDataOf(KEY_MESSAGE to err))
        }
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
