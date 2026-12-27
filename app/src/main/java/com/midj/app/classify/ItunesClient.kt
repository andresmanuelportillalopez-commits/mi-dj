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
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

data class ItunesTrackResult(
    val genres: List<String>,
    val year: Int?,
    val trace: String,
    val stats: HttpStats = HttpStats(),
)

/**
 * Cliente gratuito de iTunes Search API (sin clave API) con métricas HTTP, latencia y dato crudo.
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
            return@withContext ItunesTrackResult(emptyList(), null, "iTunes: sin artista/título.")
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

        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        val t0 = System.currentTimeMillis()
        var code: Int? = null
        var timedOut = false
        val body = try {
            client.newCall(req).execute().use { resp ->
                code = resp.code
                if (resp.code == 200) resp.body?.string() else null
            }
        } catch (e: Exception) {
            timedOut = e is SocketTimeoutException
            null
        }
        val stats = HttpStats(code, System.currentTimeMillis() - t0, 0, timedOut)

        if (body == null) {
            return@withContext ItunesTrackResult(emptyList(), null, "RED · iTunes (Artista+Título) · ${stats.format()} · sin respuesta", stats)
        }

        val match = runCatching {
            val arr = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return@runCatching null
            arr.map { it.jsonObject }.firstOrNull { item ->
                val a = item["artistName"]?.jsonPrimitive?.content ?: ""
                val t = item["trackName"]?.jsonPrimitive?.content ?: ""
                DeezerClient.matchesStrictly(artist, a) && DeezerClient.matchesStrictly(title, t)
            }
        }.getOrNull() ?: return@withContext ItunesTrackResult(
            emptyList(), null,
            "RED · iTunes (Artista+Título) · ${stats.format()} · sin coincidencia exacta",
            stats,
        )

        val genre = match["primaryGenreName"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }
        val year = DecadeRules.parseYear(match["releaseDate"]?.jsonPrimitive?.content)
        val rawStr = "${genre ?: "—"} · ${year ?: "—"}"
        ItunesTrackResult(
            listOfNotNull(genre), year,
            "RED · iTunes (Artista+Título) · ${stats.format()} · raw=\"$rawStr\"",
            stats,
        )
    }

    companion object {
        private const val MIN_INTERVAL_MS = 1200L
    }
}
