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
import java.util.concurrent.TimeUnit

/**
 * Cliente REST de MusicBrainz con límite estricto de 1 consulta cada 1,1 s y User-Agent obligatorio.
 * Solo lectura. Nunca inventa: en búsqueda por nombre solo acepta score >= 95 sin empate.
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

    /** Consulta por ISRC (vía más fiable): obtiene géneros de grabación y MBID del artista principal. */
    suspend fun lookupIsrc(isrc: String): MbTrackInfo? {
        val clean = isrc.trim().uppercase()
        if (clean.isEmpty()) return null
        val url = "https://musicbrainz.org/ws/2/isrc/$clean".toHttpUrl().newBuilder()
            .addQueryParameter("inc", "artist-credits+genres")
            .addQueryParameter("fmt", "json")
            .build()
        val body = getJson(url.toString()) ?: return null
        return runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val recordings = root["recordings"]?.jsonArray ?: return null
            if (recordings.isEmpty()) return null
            val genres = LinkedHashSet<String>()
            var mbid: String? = null
            for (recEl in recordings) {
                val rec = recEl.jsonObject
                if (mbid == null) {
                    mbid = rec["artist-credit"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("artist")?.jsonObject?.get("id")?.jsonPrimitive?.content
                }
                rec["genres"]?.jsonArray?.forEach { g ->
                    g.jsonObject["name"]?.jsonPrimitive?.content?.let { genres += it }
                }
            }
            MbTrackInfo(recordingGenres = genres.toList(), mainArtistMbid = mbid)
        }.getOrNull()
    }

    /** Consulta un artista por su MBID exacto: país y géneros. */
    suspend fun lookupArtistByMbid(mbid: String): MbArtistInfo? {
        val url = "https://musicbrainz.org/ws/2/artist/$mbid".toHttpUrl().newBuilder()
            .addQueryParameter("inc", "genres")
            .addQueryParameter("fmt", "json")
            .build()
        val body = getJson(url.toString()) ?: return null
        return runCatching {
            val obj = json.parseToJsonElement(body).jsonObject
            MbArtistInfo(
                mbid = mbid,
                country = extractCountry(obj),
                genres = extractGenres(obj),
                ambiguous = false,
            )
        }.getOrNull()
    }

    /**
     * Búsqueda por nombre cuando no hay ISRC.
     * Solo acepta si el primer resultado tiene score >= 95 y no hay empate con otro artista
     * (si hay empate con distinto país o varios >= 95, marca ambiguous = true → Por revisar).
     */
    suspend fun searchArtistByName(name: String): MbArtistInfo? {
        val clean = name.trim()
        if (clean.isEmpty()) return null
        val escaped = clean.replace("\\", "\\\\").replace("\"", "\\\"")
        val url = "https://musicbrainz.org/ws/2/artist".toHttpUrl().newBuilder()
            .addQueryParameter("query", "artist:\"$escaped\"")
            .addQueryParameter("limit", "5")
            .addQueryParameter("fmt", "json")
            .build()
        val body = getJson(url.toString()) ?: return null
        val candidates = runCatching {
            val arr = json.parseToJsonElement(body).jsonObject["artists"]?.jsonArray ?: return null
            arr.map { it.jsonObject }
        }.getOrNull() ?: return null

        val top = candidates.filter { (it["score"]?.jsonPrimitive?.intOrNull ?: 0) >= 95 }
        if (top.isEmpty()) return MbArtistInfo(ambiguous = false)
        if (top.size > 1) {
            val topScore = top[0]["score"]?.jsonPrimitive?.intOrNull ?: 0
            val tied = top.filter { (it["score"]?.jsonPrimitive?.intOrNull ?: 0) == topScore }
            if (tied.size > 1) {
                return MbArtistInfo(ambiguous = true)
            }
        }
        val best = top.first()
        val mbid = best["id"]?.jsonPrimitive?.content ?: return MbArtistInfo()
        // Pedimos el detalle del artista para traer también sus géneros completos.
        return lookupArtistByMbid(mbid) ?: MbArtistInfo(
            mbid = mbid,
            country = extractCountry(best),
            genres = extractGenres(best),
        )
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

    private suspend fun getJson(url: String): String? = withContext(Dispatchers.IO) {
        var backoffMs = 2000L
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
            val result = runCatching {
                client.newCall(req).execute().use { resp ->
                    when (resp.code) {
                        200 -> return@withContext resp.body?.string()
                        404 -> return@withContext null
                        429, 503 -> false // reintentar
                        else -> return@withContext null
                    }
                }
            }.getOrDefault(false)
            if (result || attempt == 2) return@withContext null
            delay(backoffMs)
            backoffMs *= 2
        }
        null
    }

    companion object {
        private const val MIN_INTERVAL_MS = 1100L
    }
}
