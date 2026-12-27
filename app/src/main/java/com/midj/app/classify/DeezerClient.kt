package com.midj.app.classify

import com.midj.core.DecadeRules
import com.midj.core.TextNorm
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
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class DeezerTrackResult(
    val genres: List<String>,
    val year: Int?,
    val trace: String,
    val stats: HttpStats = HttpStats(),
)

/**
 * Cliente gratuito de Deezer API (sin clave API) con métricas HTTP, latencia y dato crudo.
 */
class DeezerClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val rateMutex = Mutex()
    private var lastRequestMs = 0L

    private data class AlbumMeta(val genres: List<String>, val year: Int?)
    private val albumCache = ConcurrentHashMap<Long, AlbumMeta>()

    suspend fun lookupTrack(isrc: String?, artist: String, title: String): DeezerTrackResult {
        var trackObj: JsonObject? = null
        var keyUsed = ""
        var totalLatency = 0L
        var lastStats = HttpStats()

        // 1. Por ISRC
        val cleanIsrc = isrc?.trim()?.uppercase()
        if (!cleanIsrc.isNullOrEmpty()) {
            val http = getJson("https://api.deezer.com/track/isrc:$cleanIsrc")
            lastStats = http.stats
            totalLatency += http.stats.latencyMs
            if (http.body != null) {
                val obj = runCatching { json.parseToJsonElement(http.body).jsonObject }.getOrNull()
                if (obj != null && obj["error"] == null && obj["id"] != null) {
                    trackObj = obj
                    keyUsed = "ISRC=$cleanIsrc"
                }
            }
        }

        // 2. Respaldo por artista + título con validación estricta
        if (trackObj == null && artist.isNotBlank() && title.isNotBlank()) {
            val cleanA = artist.replace("\"", " ").trim()
            val cleanT = stripNoise(title).replace("\"", " ").trim()
            val url = "https://api.deezer.com/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", "artist:\"$cleanA\" track:\"$cleanT\"")
                .addQueryParameter("limit", "5")
                .build()
            val http = getJson(url.toString())
            lastStats = http.stats
            totalLatency += http.stats.latencyMs
            if (http.body != null) {
                val data = runCatching { json.parseToJsonElement(http.body).jsonObject["data"]?.jsonArray }.getOrNull()
                trackObj = data?.map { it.jsonObject }?.firstOrNull { item ->
                    val foundArtist = item["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.content ?: ""
                    val foundTitle = item["title"]?.jsonPrimitive?.content ?: ""
                    matchesStrictly(artist, foundArtist) && matchesStrictly(title, foundTitle)
                }
                if (trackObj != null) keyUsed = "Artista+Título"
            }
        }

        val finalStats = lastStats.copy(latencyMs = totalLatency)
        if (trackObj == null) {
            return DeezerTrackResult(
                emptyList(), null,
                "RED · Deezer (${cleanIsrc?.let { "ISRC=$it/" } ?: ""}Artista+Título) · ${finalStats.format()} · sin coincidencia → pasa a iTunes",
                finalStats,
            )
        }

        val trackYear = DecadeRules.parseYear(trackObj["release_date"]?.jsonPrimitive?.content)
        val albumId = trackObj["album"]?.jsonObject?.get("id")?.jsonPrimitive?.longOrNull
        val albumMeta = if (albumId != null) lookupAlbum(albumId) else null

        val genres = albumMeta?.genres.orEmpty()
        val year = albumMeta?.year ?: trackYear
        val rawStr = "${if (genres.isEmpty()) "—" else genres.joinToString("/")} · ${year ?: "—"}"
        return DeezerTrackResult(
            genres, year,
            "RED · Deezer ($keyUsed) · ${finalStats.format()} · raw=\"$rawStr\"",
            finalStats,
        )
    }

    private suspend fun lookupAlbum(albumId: Long): AlbumMeta {
        albumCache[albumId]?.let { return it }
        val http = getJson("https://api.deezer.com/album/$albumId")
        val body = http.body ?: return AlbumMeta(emptyList(), null)
        val meta = runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            if (obj["error"] != null) return AlbumMeta(emptyList(), null)
            val genres = obj["genres"]?.jsonObject?.get("data")?.jsonArray
                ?.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.content?.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                .orEmpty()
            val year = DecadeRules.parseYear(obj["release_date"]?.jsonPrimitive?.content)
            AlbumMeta(genres, year)
        }.getOrDefault(AlbumMeta(emptyList(), null))
        albumCache[albumId] = meta
        return meta
    }

    private data class HttpOutcome(val body: String?, val stats: HttpStats)

    private suspend fun getJson(url: String): HttpOutcome = withContext(Dispatchers.IO) {
        var code: Int? = null
        var latency = 0L
        var timedOut = false
        var retries = 0

        repeat(2) { attempt ->
            rateMutex.withLock {
                val now = System.currentTimeMillis()
                val wait = MIN_INTERVAL_MS - (now - lastRequestMs)
                if (wait > 0) delay(wait)
                lastRequestMs = System.currentTimeMillis()
            }
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            val t0 = System.currentTimeMillis()
            val body = try {
                client.newCall(req).execute().use { resp ->
                    latency = System.currentTimeMillis() - t0
                    code = resp.code
                    timedOut = false
                    if (resp.code == 200) resp.body?.string() else null
                }
            } catch (e: Exception) {
                latency = System.currentTimeMillis() - t0
                code = null
                timedOut = e is SocketTimeoutException
                null
            }
            if (body != null) {
                val quotaError = runCatching {
                    json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
                        ?.get("code")?.jsonPrimitive?.intOrNull == 4
                }.getOrDefault(false)
                if (!quotaError) return@withContext HttpOutcome(body, HttpStats(code, latency, retries, timedOut))
                if (attempt == 0) {
                    retries++
                    delay(2500L)
                }
            } else {
                return@withContext HttpOutcome(null, HttpStats(code, latency, retries, timedOut))
            }
        }
        HttpOutcome(null, HttpStats(code, latency, retries, timedOut))
    }

    companion object {
        private const val MIN_INTERVAL_MS = 300L

        internal fun stripNoise(s: String): String =
            s.replace(Regex("""\s*[\(\[][^\)\]]*(?:feat|ft\.|remaster|live|en vivo|version|edit|radio)[^\)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\s*-\s*(?:remaster|live|en vivo).*$""", RegexOption.IGNORE_CASE), "")
                .trim()

        internal fun matchesStrictly(expected: String, candidate: String): Boolean {
            val a = TextNorm.normalize(stripNoise(expected))
            val b = TextNorm.normalize(stripNoise(candidate))
            if (a.isEmpty() || b.isEmpty()) return false
            if (a == b) return true
            return (a.length >= 4 && b.contains(a)) || (b.length >= 4 && a.contains(b))
        }
    }
}
