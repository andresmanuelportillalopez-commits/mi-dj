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
 * Worker reanudable de clasificación (Fase 2):
 *  1. MusicBrainz (si hay internet y no está en caché; 1 req cada 1,1 s; guarda cada consulta).
 *  2. Reglas locales (Manual > Etiquetas > MusicBrainz).
 *  3. Gemini REST SOLO para canciones difíciles y SOLO si "Usar IA" + clave + internet.
 *  4. Ante HTTP 429: conserva lo confirmado y lotes previos, marca Por revisar y reintenta con backoff.
 */
class ClassifyWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as MiDjApp
        val dao = app.db.classification()
        val repo = app.classifier
        val useNetwork = inputData.getBoolean(KEY_USE_NETWORK, true) && isOnline()

        runCatching { setForeground(foregroundInfo("Preparando clasificación…", 0, 0)) }

        return try {
            dao.pruneOrphanTrackClass()
            dao.pruneOrphanArtistClass()

            val tracks = dao.allTracks()
            if (tracks.isEmpty()) {
                return Result.success(workDataOf(KEY_MESSAGE to "No hay canciones en la biblioteca todavía."))
            }

            val linksByTrack = dao.allArtistLinks().groupBy { it.trackId }
            val manualTracks = dao.allTrackManuals().associate { it.trackId to repo.parseManualTrack(it)!! }
            val manualArtists = dao.allArtistManuals().associate { it.artistId to ManualArtistOverride(it.country) }
            val existingArtists = dao.allArtistClasses().associateByTo(LinkedHashMap()) { it.artistId }
            val existingMbTracks = dao.allMbTrackCaches().associateByTo(LinkedHashMap()) { it.trackId }

            val aiSettings = app.settings.aiNow()
            val discoveredMbids = HashMap<Long, String>()

            // ---------- Paso 1: MusicBrainz (opcional si no hay internet; respeta caché) ----------
            if (useNetwork) {
                val mb = MusicBrainzClient(aiSettings.mbContact)

                // 1a. Consultas por ISRC (solo las canciones con ISRC aún no consultadas).
                val isrcTargets = tracks.filter { !it.isrc.isNullOrBlank() && it.id !in existingMbTracks }
                isrcTargets.forEachIndexed { i, t ->
                    if (isStopped) return Result.success(workDataOf(KEY_MESSAGE to "Clasificación pausada (progreso guardado)."))
                    report("MusicBrainz (ISRC)", i + 1, isrcTargets.size)
                    val info = mb.lookupIsrc(t.isrc!!)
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

                // También recuperar MBIDs ya cacheados en mb_track_cache.
                for (t in tracks) {
                    val mainAid = linksByTrack[t.id]?.firstOrNull()?.artistId ?: continue
                    val cachedMbid = existingMbTracks[t.id]?.mainArtistMbid ?: continue
                    discoveredMbids.putIfAbsent(mainAid, cachedMbid)
                }

                // 1b. Consultas por artista (país + géneros), solo artistas aún no consultados.
                val uniqueArtists = linksByTrack.values.mapNotNull { it.firstOrNull() }
                    .distinctBy { it.artistId }
                val artistTargets = uniqueArtists.filter { (existingArtists[it.artistId]?.mbQueriedAt ?: 0L) == 0L }
                artistTargets.forEachIndexed { i, link ->
                    if (isStopped) return Result.success(workDataOf(KEY_MESSAGE to "Clasificación pausada (progreso guardado)."))
                    report("MusicBrainz (artistas)", i + 1, artistTargets.size)
                    val mbid = discoveredMbids[link.artistId]
                    val info = if (mbid != null) mb.lookupArtistByMbid(mbid) else mb.searchArtistByName(link.artistName)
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

            // ---------- Paso 2 y 3: Reglas + Gemini opcional (solo difíciles, en lotes) ----------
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
                    dao.upsertTrackClassifications(list.map { repo.toEntity(it) })
                },
                onProgress = { phase, done, total -> report(phase, done, total) },
            )

            if (summary.rateLimited && runAttemptCount < 3) {
                return Result.retry()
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
            Result.success(workDataOf(KEY_MESSAGE to msg, KEY_REVIEW_COUNT to summary.reviewCount))
        } catch (e: Exception) {
            Result.failure(workDataOf(KEY_MESSAGE to "Error al clasificar: ${e.message ?: e.javaClass.simpleName}"))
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
