package com.midj.app.lyrics

import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LrclibCandidateScorer
import com.midj.core.lyrics.LyricsCandidate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Cliente REST nativo para LRCLIB (`https://lrclib.net/api/get` y `/api/search`) — Pulsar v1.5:
 *  - Paso 1 (`/api/get` exacto): envía `track_name`, `artist_name`, `album_name` y `duration` exacta;
 *    solo acepta automáticamente si devuelve letra sincronizada válida (`.lrc`) coherente con la duración.
 *  - Paso 2 (`/api/search` con puntaje estricto): ordena con [LrclibCandidateScorer] priorizando
 *    `syncedLyrics`, diferencia de duración (`<= 2 s` máx., `3–5 s` media, `> 6 s` penalizada)
 *    y coincidencia limpia de título y artista.
 */
class LrclibClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val USER_AGENT = "Pulsar/1.5 (Android; local music player)"
        private const val EXACT_MAX_DURATION_DRIFT_SEC = 4
    }

    /**
     * Paso 1: Consulta exacta en `/api/get` enviando `track_name`, `artist_name`, `album_name` y `duration`.
     * Devuelve el candidato únicamente si trae letra sincronizada válida y duración coherente.
     */
    fun getExactSynced(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSec: Int?,
    ): LyricsCandidate? {
        if (trackName.isBlank() || artistName.isBlank()) return null

        // 1A. Intento completo con álbum y duración exacta
        if (!albumName.isNullOrBlank()) {
            val full = queryGetEndpoint(trackName, artistName, albumName, durationSec)
            if (isValidExactSynced(full, durationSec)) return full
        }

        // 1B. Intento sin álbum (conservando duración exacta para evitar versiones En Vivo / Radio Edit)
        val noAlbum = queryGetEndpoint(trackName, artistName, null, durationSec)
        if (isValidExactSynced(noAlbum, durationSec)) return noAlbum

        return null
    }

    /**
     * Paso 2: Búsqueda en `/api/search` ordenada estrictamente con [LrclibCandidateScorer].
     */
    fun search(
        trackName: String,
        artistName: String,
        durationSec: Int? = null,
    ): List<LyricsCandidate> {
        val cleanTrack = trackName.trim()
        val cleanArtist = artistName.trim()
        if (cleanTrack.isEmpty() && cleanArtist.isEmpty()) return emptyList()

        // 1. Búsqueda estructurada track_name + artist_name
        val structured = if (cleanTrack.isNotEmpty() && cleanArtist.isNotEmpty()) {
            val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("track_name", cleanTrack)
                .addQueryParameter("artist_name", cleanArtist)
                .build()
            querySearchEndpoint(url)
        } else emptyList()

        // 2. Si no hubo resultados, respaldo con consulta libre `q`
        val rawResults = if (structured.isNotEmpty()) structured else {
            val freeQuery = listOf(cleanArtist, cleanTrack).filter { it.isNotEmpty() }.joinToString(" ")
            val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", freeQuery)
                .build()
            querySearchEndpoint(url)
        }

        return LrclibCandidateScorer.rank(
            candidates = rawResults,
            targetTitle = cleanTrack,
            targetArtist = cleanArtist,
            targetDurationSec = durationSec,
        )
    }

    /** Búsqueda manual libre desde la UI (lupa), ordenada también por duración y coincidencia limpia. */
    fun searchFree(
        query: String,
        durationSec: Int? = null,
        targetTitle: String = "",
        targetArtist: String = "",
    ): List<LyricsCandidate> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", clean)
            .build()
        val effectiveTitle = targetTitle.ifBlank { clean }
        return LrclibCandidateScorer.rank(
            candidates = querySearchEndpoint(url),
            targetTitle = effectiveTitle,
            targetArtist = targetArtist,
            targetDurationSec = durationSec,
        )
    }

    private fun isValidExactSynced(cand: LyricsCandidate?, targetDurationSec: Int?): Boolean {
        if (cand == null || !cand.hasSynced) return false
        val parsed = LrcParser.parse(cand.syncedLyrics)
        if (!parsed.isSynced || parsed.lines.isEmpty()) return false
        val dur = cand.durationSec
        if (targetDurationSec != null && targetDurationSec > 0 && dur != null && dur > 0) {
            if (abs(dur - targetDurationSec) > EXACT_MAX_DURATION_DRIFT_SEC) return false
        }
        return true
    }

    private fun queryGetEndpoint(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSec: Int?,
    ): LyricsCandidate? {
        val urlBuilder = "https://lrclib.net/api/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", trackName)
            .addQueryParameter("artist_name", artistName)
        if (!albumName.isNullOrBlank()) {
            urlBuilder.addQueryParameter("album_name", albumName)
        }
        if (durationSec != null && durationSec > 0) {
            urlBuilder.addQueryParameter("duration", durationSec.toString())
        }
        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return null
            val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
            parseCandidate(obj)
        }
    }

    private fun querySearchEndpoint(url: okhttp3.HttpUrl): List<LyricsCandidate> {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return emptyList()
            val arr: JsonArray = runCatching { json.parseToJsonElement(body).jsonArray }.getOrNull()
                ?: return emptyList()
            arr.mapNotNull { el ->
                runCatching { parseCandidate(el.jsonObject) }.getOrNull()
            }.filter { it.hasAnyLyrics }
        }
    }

    private fun parseCandidate(obj: JsonObject): LyricsCandidate? {
        val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return null
        val track = obj["trackName"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: return null
        val artist = obj["artistName"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val album = obj["albumName"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val dur = obj["duration"]?.jsonPrimitive?.doubleOrNull?.roundToInt()
        val synced = obj["syncedLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val plain = obj["plainLyrics"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val instrumental = obj["instrumental"]?.jsonPrimitive?.booleanOrNull ?: false
        return LyricsCandidate(
            id = id,
            trackName = track,
            artistName = artist,
            albumName = album,
            durationSec = dur,
            syncedLyrics = synced,
            plainLyrics = plain,
            instrumental = instrumental,
        )
    }
}
