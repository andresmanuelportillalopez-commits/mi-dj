package com.midj.app.classify

import com.midj.core.DecadeRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ItunesTrackResult(
    val genres: List<String>,
    val year: Int?,
    val trace: String,
)

/**
 * Cliente gratuito de iTunes Search API (sin clave API) como respaldo para género (`primaryGenreName`)
 * y año (`releaseDate`). Usa coincidencia estricta por artista y título y pausa respetuosa.
 */
class ItunesClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val rateMutex = Mutex()
    private var lastRequestMs = 0L

    suspend fun lookupTrack(artist: String, title: String): ItunesTrackResult = withContext(Dispatchers.IO) {
        if (artist.isBlank() || title.isBlank()) {
            return@withContext ItunesTrackResult(emptyList(), null, "iTunes: sin artista/título para buscar.")
        }
        rateMutex.withLock {
            val now = System.currentTimeMillis()
            val wait = MIN_INTERVAL_MS - (now - lastRequestMs)
            if (wait > 0) delay(wait)
            lastRequestMs = System.currentTimeMillis()
        }

        val cleanTitle = DeezerClient.stripNoise(title)
        val url = "https://itunes.apple.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", "$artist $cleanTitle")
            .addQueryParameter("media", "music")
            .addQueryParameter("entity", "song")
            .addQueryParameter("limit", "5")
            .build()

        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .build()

        val body = runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.code == 200) resp.body?.string() else null
            }
        }.getOrNull() ?: return@withContext ItunesTrackResult(emptyList(), null, "iTunes: sin respuesta.")

        val match = runCatching {
            val arr = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return@runCatching null
            arr.map { it.jsonObject }.firstOrNull { item ->
                val a = item["artistName"]?.jsonPrimitive?.content ?: ""
                val t = item["trackName"]?.jsonPrimitive?.content ?: ""
                DeezerClient.matchesStrictly(artist, a) && DeezerClient.matchesStrictly(title, t)
            }
        }.getOrNull() ?: return@withContext ItunesTrackResult(emptyList(), null, "iTunes: sin coincidencia exacta.")

        val genre = match["primaryGenreName"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }
        val year = DecadeRules.parseYear(match["releaseDate"]?.jsonPrimitive?.content)
        val genres = listOfNotNull(genre)
        val gText = genre ?: "sin género"
        val yText = year?.toString() ?: "sin año"
        ItunesTrackResult(genres, year, "iTunes: género $gText, año $yText.")
    }

    companion object {
        // iTunes permite ~20 consultas/minuto; se usa solo como respaldo cuando faltan MB y Deezer.
        private const val MIN_INTERVAL_MS = 1200L
    }
}
