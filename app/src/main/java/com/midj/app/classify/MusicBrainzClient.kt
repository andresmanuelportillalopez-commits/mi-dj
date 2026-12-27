package com.midj.app.classify

import com.midj.core.classify.Countries
import com.midj.core.classify.MbArtistInfo
import com.midj.core.classify.MbTrackInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

data class MbOutcome<T>(
    val data: T?,
    val trace: String,
    val stats: HttpStats = HttpStats(),
)

/**
 * Cliente REST de MusicBrainz con límite estricto de 1 consulta cada 1,1 s y User-Agent obligatorio.
 * Mantiene `inc=artist-credits` en `/ws/2/isrc/` (sin `genres`, para evitar HTTP 400).
 * Reporta código HTTP exacto, latencia en ms, reintentos y dato crudo.
 */
class MusicBrainzClient(private val contact: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val rateMutex = Mutex()
    private var lastRequestMs = 0L

    private val userAgent = "MiDJ/1.0 (${contact.trim().ifEmpty { "https://github.com/andresmanuelportillalopez-commits/mi-dj" }})"

    /** Consulta por ISRC (MANTENER inc=artist-credits sin genres para evitar HTTP 400). */
    suspend fun lookupIsrc(isrc: String): MbOutcome<MbTrackInfo> {
        val clean = isrc.trim().uppercase()
        if (clean.isEmpty()) return MbOutcome(null, "MusicBrainz: sin ISRC en el archivo.")
        val url = "https://musicbrainz.org/ws/2/isrc/$clean".toHttpUrl().newBuilder()
            .addQueryParameter("inc", "artist-credits")
            .addQueryParameter("fmt", "json")
            .build()
        val http = getJson(url.toString())
        if (http.body == null) {
            val nextHint = if (http.stats.httpCode == 404) " → pasa a Deezer" else ""
            return MbOutcome(
                null,
                "RED · MusicBrainz ISRC=$clean · ${http.stats.format()}${http.retryNote}$nextHint",
                http.stats,
            )
        }
        return runCatching {
            val root = json.parseToJsonElement(http.body).jsonObject
            val recordings = root["recordings"]?.jsonArray
            if (recordings == null || recordings.isEmpty()) {
                return MbOutcome(null, "RED · MusicBrainz ISRC=$clean · ${http.stats.format()} · sin grabaciones → pasa a Deezer", http.stats)
            }
            var mbid: String? = null
            var artistRaw: String? = null
            for (recEl in recordings) {
                val rec = recEl.jsonObject
                if (mbid == null) {
                    val artistObj = rec["artist-credit"]?.jsonArray?.firstOrNull()?.jsonObject?.get("artist")?.jsonObject
                    mbid = artistObj?.get("id")?.jsonPrimitive?.content
                    artistRaw = artistObj?.get("name")?.jsonPrimitive?.content
                }
            }
            val rawNote = if (mbid != null) "raw=\"${artistRaw ?: "?"}\" (MBID=$mbid)" else "sin MBID"
            MbOutcome(
                MbTrackInfo(recordingGenres = emptyList(), mainArtistMbid = mbid),
                "RED · MusicBrainz ISRC=$clean · ${http.stats.format()}${http.retryNote} · $rawNote",
                http.stats,
            )
        }.getOrElse {
            MbOutcome(null, "RED · MusicBrainz ISRC=$clean · ${http.stats.format()} · JSON inesperado", http.stats)
        }
    }

    /** Consulta un artista por su MBID exacto: país y géneros. */
    suspend fun lookupArtistByMbid(mbid: String, artistLabel: String = ""): MbOutcome<MbArtistInfo> {
        val url = "https://musicbrainz.org/ws/2/artist/$mbid".toHttpUrl().newBuilder()
            .addQueryParameter("inc", "genres")
            .addQueryParameter("fmt", "json")
            .build()
        val http = getJson(url.toString())
        val label = artistLabel.ifBlank { mbid }
        if (http.body == null) {
            return MbOutcome(null, "RED · MusicBrainz Artista=$label · ${http.stats.format()}${http.retryNote}", http.stats)
        }
        return runCatching {
            val obj = json.parseToJsonElement(http.body).jsonObject
            val country = extractCountry(obj)
            val genres = extractGenres(obj)
            val rawStr = "country=${country ?: "—"}, genres=${if (genres.isEmpty()) "—" else genres.take(4).joinToString("/")}"
            MbOutcome(
                MbArtistInfo(mbid = mbid, country = country, genres = genres, ambiguous = false),
                "RED · MusicBrainz Artista=$label (MBID) · ${http.stats.format()}${http.retryNote} · raw=\"$rawStr\"",
                http.stats,
            )
        }.getOrElse {
            MbOutcome(null, "RED · MusicBrainz Artista=$label · ${http.stats.format()} · JSON inesperado", http.stats)
        }
    }

    /** Búsqueda por nombre cuando no hay ISRC. Solo acepta score >= 95 sin empate. */
    suspend fun searchArtistByName(name: String): MbOutcome<MbArtistInfo> {
        val clean = name.trim()
        if (clean.isEmpty()) return MbOutcome(null, "MusicBrainz: sin nombre de artista.")
        val escaped = clean.replace("\\", "\\\\").replace("\"", "\\\"")
        val url = "https://musicbrainz.org/ws/2/artist".toHttpUrl().newBuilder()
            .addQueryParameter("query", "artist:\"$escaped\"")
            .addQueryParameter("limit", "5")
            .addQueryParameter("fmt", "json")
            .build()
        val http = getJson(url.toString())
        if (http.body == null) {
            return MbOutcome(null, "RED · MusicBrainz búsqueda «$clean» · ${http.stats.format()}${http.retryNote}", http.stats)
        }
        val candidates = runCatching {
            val arr = json.parseToJsonElement(http.body).jsonObject["artists"]?.jsonArray
                ?: return MbOutcome(MbArtistInfo(), "RED · MusicBrainz «$clean» · ${http.stats.format()} · sin resultados", http.stats)
            arr.map { it.jsonObject }
        }.getOrNull() ?: return MbOutcome(null, "RED · MusicBrainz «$clean» · ${http.stats.format()} · JSON inesperado", http.stats)

        if (candidates.isEmpty()) {
            return MbOutcome(MbArtistInfo(), "RED · MusicBrainz «$clean» · ${http.stats.format()} · sin coincidencias", http.stats)
        }
        val bestScore = candidates.first()["score"]?.jsonPrimitive?.intOrNull ?: 0
        val top = candidates.filter { (it["score"]?.jsonPrimitive?.intOrNull ?: 0) >= 95 }
        if (top.isEmpty()) {
            return MbOutcome(
                MbArtistInfo(ambiguous = false),
                "RED · MusicBrainz «$clean» · ${http.stats.format()} · descartado (score=$bestScore < 95)",
                http.stats,
            )
        }
        if (top.size > 1) {
            val tied = top.filter { (it["score"]?.jsonPrimitive?.intOrNull ?: 0) == bestScore }
            if (tied.size > 1) {
                return MbOutcome(
                    MbArtistInfo(ambiguous = true),
                    "RED · MusicBrainz «$clean» · ${http.stats.format()} · descartado por empate (${tied.size}× score=$bestScore)",
                    http.stats,
                )
            }
        }
        val best = top.first()
        val mbid = best["id"]?.jsonPrimitive?.content ?: return MbOutcome(MbArtistInfo(), "RED · MusicBrainz «$clean» · sin MBID", http.stats)
        val detail = lookupArtistByMbid(mbid, clean)
        if (detail.data != null) {
            val combinedStats = detail.stats.copy(latencyMs = http.stats.latencyMs + detail.stats.latencyMs)
            val rawStr = "score=$bestScore, country=${detail.data.country ?: "—"}, genres=${if (detail.data.genres.isEmpty()) "—" else detail.data.genres.take(4).joinToString("/")}"
            return MbOutcome(detail.data, "RED · MusicBrainz «$clean» · ${combinedStats.format()} · raw=\"$rawStr\"", combinedStats)
        }
        val fallback = MbArtistInfo(mbid = mbid, country = extractCountry(best), genres = extractGenres(best))
        return MbOutcome(fallback, "RED · MusicBrainz «$clean» · ${http.stats.format()} · score=$bestScore, country=${fallback.country ?: "—"}", http.stats)
    }

    private fun extractCountry(obj: JsonObject): String? {
        val direct = obj["country"]?.jsonPrimitive?.content
        Countries.normalize(direct)?.let { return it }
        val areaIso = obj["area"]?.jsonObject?.get("iso-3166-1-codes")?.jsonArray
            ?.firstOrNull()?.jsonPrimitive?.content
        return Countries.normalize(areaIso)
    }

    private fun extractGenres(obj: JsonObject): List<String> {
        val arr = obj["genres"]?.jsonArray ?: return emptyList()
        return arr.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.content }.distinct()
    }

    private data class HttpOutcome(val body: String?, val stats: HttpStats, val retryNote: String = "")

    private suspend fun getJson(url: String): HttpOutcome = withContext(Dispatchers.IO) {
        var backoffMs = 2000L
        var lastCode: Int? = null
        var lastLatency = 0L
        var timedOut = false
        var retries = 0
        val retryNotes = mutableListOf<String>()

        repeat(3) { attempt ->
            rateMutex.withLock {
                val now = System.currentTimeMillis()
                val wait = MIN_INTERVAL_MS - (now - lastRequestMs)
                if (wait > 0) delay(wait)
                lastRequestMs = System.currentTimeMillis()
            }
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .build()
            val t0 = System.currentTimeMillis()
            val pair: Pair<Boolean, String?> = try {
                client.newCall(req).execute().use { resp ->
                    lastLatency = System.currentTimeMillis() - t0
                    lastCode = resp.code
                    timedOut = false
                    when (resp.code) {
                        200 -> true to resp.body?.string()
                        404 -> true to null
                        429, 503 -> false to null
                        else -> true to null
                    }
                }
            } catch (e: Exception) {
                lastLatency = System.currentTimeMillis() - t0
                lastCode = null
                timedOut = e is SocketTimeoutException
                true to null
            }
            if (pair.first || attempt == 2) {
                val note = if (retryNotes.isEmpty()) "" else " (${retryNotes.joinToString("; ")})"
                return@withContext HttpOutcome(pair.second, HttpStats(lastCode, lastLatency, retries, timedOut), note)
            }
            retries++
            retryNotes += "HTTP $lastCode · reintento $retries/2 en ${backoffMs / 1000}s"
            delay(backoffMs)
            backoffMs *= 2
        }
        HttpOutcome(null, HttpStats(lastCode, lastLatency, retries, timedOut))
    }

    companion object {
        private const val MIN_INTERVAL_MS = 1100L
    }
}
