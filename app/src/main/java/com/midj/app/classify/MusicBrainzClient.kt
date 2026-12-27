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

data class MbOutcome<T>(val data: T?, val trace: String)

/**
 * Cliente REST de MusicBrainz con límite estricto de 1 consulta cada 1,1 s y User-Agent obligatorio.
 * Solo lectura. Nunca inventa: en búsqueda por nombre solo acepta score >= 95 sin empate.
 * Devuelve siempre una línea clara de traza (`trace`) para el registro ligero.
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
    suspend fun lookupIsrc(isrc: String): MbOutcome<MbTrackInfo> {
        val clean = isrc.trim().uppercase()
        if (clean.isEmpty()) return MbOutcome(null, "Sin ISRC en el archivo.")
        val url = "https://musicbrainz.org/ws/2/isrc/$clean".toHttpUrl().newBuilder()
            .addQueryParameter("inc", "artist-credits+genres")
            .addQueryParameter("fmt", "json")
            .build()
        val http = getJson(url.toString())
        if (http.body == null) {
            return MbOutcome(null, "MB ISRC $clean: ${http.statusNote}.")
        }
        return runCatching {
            val root = json.parseToJsonElement(http.body).jsonObject
            val recordings = root["recordings"]?.jsonArray
            if (recordings == null || recordings.isEmpty()) {
                return MbOutcome(null, "MB ISRC $clean: sin grabaciones.")
            }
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
            val gText = if (genres.isEmpty()) "sin géneros" else "géneros: ${genres.take(4).joinToString(", ")}"
            val aText = if (mbid != null) "artista MBID hallado" else "sin MBID de artista"
            MbOutcome(
                MbTrackInfo(recordingGenres = genres.toList(), mainArtistMbid = mbid),
                "MB ISRC $clean: encontrado ($gText; $aText).",
            )
        }.getOrElse {
            MbOutcome(null, "MB ISRC $clean: respuesta inesperada.")
        }
    }

    /** Consulta un artista por su MBID exacto: país y géneros. */
    suspend fun lookupArtistByMbid(mbid: String, artistLabel: String = ""): MbOutcome<MbArtistInfo> {
        val url = "https://musicbrainz.org/ws/2/artist/$mbid".toHttpUrl().newBuilder()
            .addQueryParameter("inc", "genres")
            .addQueryParameter("fmt", "json")
            .build()
        val http = getJson(url.toString())
        if (http.body == null) {
            return MbOutcome(null, "MB artista ${artistLabel.ifBlank { mbid }}: ${http.statusNote}.")
        }
        return runCatching {
            val obj = json.parseToJsonElement(http.body).jsonObject
            val country = extractCountry(obj)
            val genres = extractGenres(obj)
            val cText = country ?: "sin país"
            val gText = if (genres.isEmpty()) "sin géneros" else "géneros: ${genres.take(4).joinToString(", ")}"
            MbOutcome(
                MbArtistInfo(mbid = mbid, country = country, genres = genres, ambiguous = false),
                "MB artista (MBID) ${artistLabel.ifBlank { mbid }}: país $cText, $gText.",
            )
        }.getOrElse {
            MbOutcome(null, "MB artista ${artistLabel.ifBlank { mbid }}: respuesta inesperada.")
        }
    }

    /**
     * Búsqueda por nombre cuando no hay ISRC.
     * Solo acepta si el primer resultado tiene score >= 95 y no hay empate con otro artista.
     */
    suspend fun searchArtistByName(name: String): MbOutcome<MbArtistInfo> {
        val clean = name.trim()
        if (clean.isEmpty()) return MbOutcome(null, "Sin nombre de artista para buscar en MB.")
        val escaped = clean.replace("\\", "\\\\").replace("\"", "\\\"")
        val url = "https://musicbrainz.org/ws/2/artist".toHttpUrl().newBuilder()
            .addQueryParameter("query", "artist:\"$escaped\"")
            .addQueryParameter("limit", "5")
            .addQueryParameter("fmt", "json")
            .build()
        val http = getJson(url.toString())
        if (http.body == null) {
            return MbOutcome(null, "MB búsqueda «$clean»: ${http.statusNote}.")
        }
        val candidates = runCatching {
            val arr = json.parseToJsonElement(http.body).jsonObject["artists"]?.jsonArray ?: return MbOutcome(
                MbArtistInfo(), "MB búsqueda «$clean»: sin resultados."
            )
            arr.map { it.jsonObject }
        }.getOrNull() ?: return MbOutcome(null, "MB búsqueda «$clean»: respuesta inesperada.")

        if (candidates.isEmpty()) return MbOutcome(MbArtistInfo(), "MB búsqueda «$clean»: sin coincidencias.")
        val bestScore = candidates.first()["score"]?.jsonPrimitive?.intOrNull ?: 0
        val top = candidates.filter { (it["score"]?.jsonPrimitive?.intOrNull ?: 0) >= 95 }
        if (top.isEmpty()) {
            return MbOutcome(
                MbArtistInfo(ambiguous = false),
                "MB búsqueda «$clean»: descartada (mejor score $bestScore < 95).",
            )
        }
        if (top.size > 1) {
            val tied = top.filter { (it["score"]?.jsonPrimitive?.intOrNull ?: 0) == bestScore }
            if (tied.size > 1) {
                return MbOutcome(
                    MbArtistInfo(ambiguous = true),
                    "MB búsqueda «$clean»: descartada por empate (${tied.size} artistas con score $bestScore).",
                )
            }
        }
        val best = top.first()
        val mbid = best["id"]?.jsonPrimitive?.content ?: return MbOutcome(MbArtistInfo(), "MB búsqueda «$clean»: sin MBID.")
        val detail = lookupArtistByMbid(mbid, clean)
        if (detail.data != null) {
            val cText = detail.data.country ?: "sin país"
            val gText = if (detail.data.genres.isEmpty()) "sin géneros" else "géneros: ${detail.data.genres.take(4).joinToString(", ")}"
            return MbOutcome(detail.data, "MB búsqueda «$clean»: score $bestScore → país $cText, $gText.")
        }
        val fallback = MbArtistInfo(mbid = mbid, country = extractCountry(best), genres = extractGenres(best))
        return MbOutcome(fallback, "MB búsqueda «$clean»: score $bestScore → país ${fallback.country ?: "sin país"}.")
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

    private data class HttpOutcome(val body: String?, val statusNote: String)

    private suspend fun getJson(url: String): HttpOutcome = withContext(Dispatchers.IO) {
        var backoffMs = 2000L
        var lastNote = "sin respuesta"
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
            val (done, outcome) = runCatching {
                client.newCall(req).execute().use { resp ->
                    when (resp.code) {
                        200 -> true to HttpOutcome(resp.body?.string(), "HTTP 200")
                        404 -> true to HttpOutcome(null, "no encontrado (HTTP 404)")
                        429 -> false to HttpOutcome(null, "límite temporal (HTTP 429)")
                        503 -> false to HttpOutcome(null, "servicio ocupado (HTTP 503)")
                        else -> true to HttpOutcome(null, "HTTP ${resp.code}")
                    }
                }
            }.getOrElse { e ->
                true to HttpOutcome(null, "error de red (${e.javaClass.simpleName})")
            }
            lastNote = outcome.statusNote
            if (done || attempt == 2) return@withContext outcome
            delay(backoffMs)
            backoffMs *= 2
        }
        HttpOutcome(null, lastNote)
    }

    companion object {
        private const val MIN_INTERVAL_MS = 1100L
    }
}
