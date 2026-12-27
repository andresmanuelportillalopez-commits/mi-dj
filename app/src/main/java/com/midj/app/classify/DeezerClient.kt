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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class DeezerTrackResult(
    val genres: List<String>,
    val year: Int?,
    val trace: String,
)

/**
 * Cliente gratuito de Deezer API (sin clave API):
 *  1. Busca primero por ISRC (`https://api.deezer.com/track/isrc:{ISRC}`).
 *  2. Si falla o no hay ISRC, busca por artista + título con coincidencia estricta.
 *  3. Consulta el álbum (`/album/{id}`, cacheado en memoria durante la corrida) para géneros y fecha.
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
        var via = ""

        // 1. Por ISRC
        val cleanIsrc = isrc?.trim()?.uppercase()
        if (!cleanIsrc.isNullOrEmpty()) {
            val body = getJson("https://api.deezer.com/track/isrc:$cleanIsrc")
            if (body != null) {
                val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                if (obj != null && obj["error"] == null && obj["id"] != null) {
                    trackObj = obj
                    via = "ISRC $cleanIsrc"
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
            val body = getJson(url.toString())
            if (body != null) {
                val data = runCatching { json.parseToJsonElement(body).jsonObject["data"]?.jsonArray }.getOrNull()
                trackObj = data?.map { it.jsonObject }?.firstOrNull { item ->
                    val foundArtist = item["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.content ?: ""
                    val foundTitle = item["title"]?.jsonPrimitive?.content ?: ""
                    matchesStrictly(artist, foundArtist) && matchesStrictly(title, foundTitle)
                }
                if (trackObj != null) via = "búsqueda exacta"
            }
        }

        if (trackObj == null) {
            return DeezerTrackResult(emptyList(), null, "Deezer: sin coincidencia exacta.")
        }

        val trackYear = DecadeRules.parseYear(trackObj["release_date"]?.jsonPrimitive?.content)
        val albumId = trackObj["album"]?.jsonObject?.get("id")?.jsonPrimitive?.longOrNull
        val albumMeta = if (albumId != null) lookupAlbum(albumId) else null

        val genres = albumMeta?.genres.orEmpty()
        val year = albumMeta?.year ?: trackYear
        val gText = if (genres.isEmpty()) "sin género" else genres.joinToString(", ")
        val yText = year?.toString() ?: "sin año"
        return DeezerTrackResult(genres, year, "Deezer ($via): género $gText, año $yText.")
    }

    private suspend fun lookupAlbum(albumId: Long): AlbumMeta {
        albumCache[albumId]?.let { return it }
        val body = getJson("https://api.deezer.com/album/$albumId") ?: return AlbumMeta(emptyList(), null)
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

    private suspend fun getJson(url: String): String? = withContext(Dispatchers.IO) {
        repeat(2) { attempt ->
            rateMutex.withLock {
                val now = System.currentTimeMillis()
                val wait = MIN_INTERVAL_MS - (now - lastRequestMs)
                if (wait > 0) delay(wait)
                lastRequestMs = System.currentTimeMillis()
            }
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .build()
            val body = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 200) resp.body?.string() else null
                }
            }.getOrNull()
            if (body != null) {
                val quotaError = runCatching {
                    json.parseToJsonElement(body).jsonObject["error"]?.jsonObject
                        ?.get("code")?.jsonPrimitive?.intOrNull == 4
                }.getOrDefault(false)
                if (!quotaError) return@withContext body
                if (attempt == 0) delay(2500L)
            } else {
                return@withContext null
            }
        }
        null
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
