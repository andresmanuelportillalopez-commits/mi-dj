package com.midj.app.lyrics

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
 * Cliente REST nativo para LRCLIB (`https://lrclib.net/api/get` y `/api/search`).
 * Sin claves de API, sin WebView y sin configuración del usuario.
 */
class LrclibClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        private const val USER_AGENT = "MiDJ/1.2 (Android; local music player)"
    }

    /**
     * Consulta exacta en `/api/get` con título y artista limpios.
     * Intenta primero con álbum y duración (si están disponibles) y luego sin álbum si devuelve 404.
     */
    fun getExact(
        trackName: String,
        artistName: String,
        albumName: String?,
        durationSec: Int?,
    ): LyricsCandidate? {
        if (trackName.isBlank() || artistName.isBlank()) return null

        // 1. Intento completo (con álbum y duración si existen)
        if (!albumName.isNullOrBlank()) {
            val full = queryGetEndpoint(trackName, artistName, albumName, durationSec)
            if (full != null && full.hasAnyLyrics) return full
        }

        // 2. Intento sin álbum (evita fallos cuando el álbum es recopilación o distinto en LRCLIB)
        val noAlbum = queryGetEndpoint(trackName, artistName, null, durationSec)
        if (noAlbum != null && noAlbum.hasAnyLyrics) return noAlbum

        return null
    }

    /**
     * Búsqueda de respaldo en `/api/search`.
     * Devuelve candidatos ordenados priorizando letras sincronizadas (.lrc) y duración cercana.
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

        return rankCandidates(rawResults, durationSec)
    }

    /** Búsqueda manual libre desde la UI (cuando el usuario corrige el texto de búsqueda). */
    fun searchFree(query: String, durationSec: Int? = null): List<LyricsCandidate> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
            .addQueryParameter("q", clean)
            .build()
        return rankCandidates(querySearchEndpoint(url), durationSec)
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

    private fun rankCandidates(list: List<LyricsCandidate>, targetDurationSec: Int?): List<LyricsCandidate> =
        list.distinctBy { it.id }
            .sortedWith(
                compareByDescending<LyricsCandidate> { it.hasSynced }
                    .thenBy { cand ->
                        val dur = cand.durationSec
                        if (targetDurationSec != null && targetDurationSec > 0 && dur != null) {
                            abs(dur - targetDurationSec)
                        } else {
                            9999
                        }
                    }
            )
            .take(15)
}
