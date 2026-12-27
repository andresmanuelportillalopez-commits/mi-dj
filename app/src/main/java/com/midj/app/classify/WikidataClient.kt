package com.midj.app.classify

import com.midj.core.TextNorm
import com.midj.core.classify.Countries
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class WikidataArtistResult(
    val entityId: String?,
    val country: String?,
    val genres: List<String>,
    val trace: String,
)

/**
 * Cliente gratuito de Wikidata API (sin clave API, cacheado 1 sola vez por artista en Room):
 *  - Busca la entidad musical exacta (filtrando por descripción de banda/cantante/orquesta/músico).
 *  - Lee `P495` (país de origen) / `P27` (nacionalidad) y `P136` (género musical).
 */
class WikidataClient(contact: String) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val rateMutex = Mutex()
    private var lastRequestMs = 0L
    private val userAgent = "MiDJ/1.0 (${contact.trim().ifEmpty { "https://github.com/andresmanuelportillalopez-commits/mi-dj" }})"

    private val musicDescKeywords = listOf(
        "cantante", "banda", "grupo", "orquesta", "musico", "musica", "duo", "trio",
        "compositor", "rapero", "agrupacion", "conjunto", "cumbia", "salsa", "rock", "metal",
        "singer", "band", "musician", "musical", "group", "orchestra", "rapper", "duo", "artist", "dj",
    )

    suspend fun lookupArtist(artistName: String): WikidataArtistResult {
        val clean = artistName.trim()
        if (clean.isEmpty()) return WikidataArtistResult(null, null, emptyList(), "Wikidata: sin nombre de artista.")

        val qid = searchMusicEntity(clean, "es") ?: searchMusicEntity(clean, "en")
            ?: return WikidataArtistResult(null, null, emptyList(), "Wikidata «$clean»: sin entidad musical exacta.")

        val entity = fetchEntity(qid, "claims")
            ?: return WikidataArtistResult(qid, null, emptyList(), "Wikidata «$clean» ($qid): sin datos.")
        val claims = entity["claims"]?.jsonObject
            ?: return WikidataArtistResult(qid, null, emptyList(), "Wikidata «$clean» ($qid): sin propiedades.")

        // País: P495 (país de origen) primero, luego P27 (nacionalidad).
        val countryQids = extractItemIds(claims, "P495") + extractItemIds(claims, "P27")
        var country: String? = null
        for (cQid in countryQids) {
            country = countryByQid[cQid] ?: fetchIso2FromCountryQid(cQid)
            if (country != null) break
        }

        // Géneros: P136 (resolución directa por QID conocido + etiquetas en 1 sola llamada para los demás).
        val genreQids = extractItemIds(claims, "P136").take(5)
        val genres = resolveGenreLabels(genreQids)

        val cText = country ?: "sin país"
        val gText = if (genres.isEmpty()) "sin géneros" else genres.joinToString(", ")
        return WikidataArtistResult(qid, country, genres, "Wikidata «$clean» ($qid): país $cText, géneros: $gText.")
    }

    private suspend fun searchMusicEntity(name: String, lang: String): String? {
        val url = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbsearchentities")
            .addQueryParameter("search", name)
            .addQueryParameter("language", lang)
            .addQueryParameter("uselang", lang)
            .addQueryParameter("type", "item")
            .addQueryParameter("limit", "6")
            .addQueryParameter("format", "json")
            .build()
        val body = getJson(url.toString()) ?: return null
        val targetNorm = TextNorm.normalize(name)
        return runCatching {
            val arr = json.parseToJsonElement(body).jsonObject["search"]?.jsonArray ?: return null
            val items = arr.map { it.jsonObject }
            items.firstOrNull { item ->
                val label = TextNorm.normalize(item["label"]?.jsonPrimitive?.content ?: "")
                val matchText = TextNorm.normalize(item["match"]?.jsonObject?.get("text")?.jsonPrimitive?.content ?: "")
                val desc = TextNorm.normalize(item["description"]?.jsonPrimitive?.content ?: "")
                val exactName = label == targetNorm || matchText == targetNorm
                val isMusic = musicDescKeywords.any { kw -> desc.contains(kw) }
                exactName && isMusic
            }?.get("id")?.jsonPrimitive?.content
        }.getOrNull()
    }

    private suspend fun fetchEntity(qid: String, props: String): JsonObject? {
        val url = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbgetentities")
            .addQueryParameter("ids", qid)
            .addQueryParameter("props", props)
            .addQueryParameter("format", "json")
            .build()
        val body = getJson(url.toString()) ?: return null
        return runCatching {
            json.parseToJsonElement(body).jsonObject["entities"]?.jsonObject?.get(qid)?.jsonObject
        }.getOrNull()
    }

    private suspend fun fetchIso2FromCountryQid(countryQid: String): String? {
        val ent = fetchEntity(countryQid, "claims") ?: return null
        val iso = ent["claims"]?.jsonObject?.get("P297")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("mainsnak")?.jsonObject?.get("datavalue")?.jsonObject?.get("value")?.jsonPrimitive?.content
        return Countries.normalize(iso)
    }

    private suspend fun resolveGenreLabels(qids: List<String>): List<String> {
        if (qids.isEmpty()) return emptyList()
        val url = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbgetentities")
            .addQueryParameter("ids", qids.joinToString("|"))
            .addQueryParameter("props", "labels")
            .addQueryParameter("languages", "es|en")
            .addQueryParameter("format", "json")
            .build()
        val body = getJson(url.toString()) ?: return emptyList()
        return runCatching {
            val entities = json.parseToJsonElement(body).jsonObject["entities"]?.jsonObject ?: return emptyList()
            qids.mapNotNull { id ->
                val labels = entities[id]?.jsonObject?.get("labels")?.jsonObject ?: return@mapNotNull null
                labels["es"]?.jsonObject?.get("value")?.jsonPrimitive?.content
                    ?: labels["en"]?.jsonObject?.get("value")?.jsonPrimitive?.content
            }.distinct()
        }.getOrDefault(emptyList())
    }

    private fun extractItemIds(claims: JsonObject, prop: String): List<String> {
        val arr = claims[prop]?.jsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            el.jsonObject["mainsnak"]?.jsonObject
                ?.get("datavalue")?.jsonObject
                ?.get("value")?.jsonObject
                ?.get("id")?.jsonPrimitive?.content
        }.distinct()
    }

    private suspend fun getJson(url: String): String? = withContext(Dispatchers.IO) {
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
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.code == 200) resp.body?.string() else null
            }
        }.getOrNull()
    }

    companion object {
        private const val MIN_INTERVAL_MS = 500L

        /** Tabla directa QID → código ISO-2 para evitar una llamada extra en los países más comunes. */
        private val countryByQid: Map<String, String> = mapOf(
            "Q419" to "PE", "Q739" to "CO", "Q96" to "MX", "Q414" to "AR", "Q1183" to "PR",
            "Q241" to "CU", "Q786" to "DO", "Q717" to "VE", "Q736" to "EC", "Q298" to "CL",
            "Q750" to "BO", "Q77" to "UY", "Q733" to "PY", "Q804" to "PA", "Q800" to "CR",
            "Q774" to "GT", "Q783" to "HN", "Q792" to "SV", "Q811" to "NI", "Q29" to "ES",
            "Q155" to "BR", "Q30" to "US", "Q145" to "GB", "Q16" to "CA", "Q142" to "FR",
            "Q38" to "IT", "Q183" to "DE", "Q45" to "PT", "Q766" to "JM", "Q790" to "HT",
            "Q754" to "TT", "Q17" to "JP", "Q884" to "KR", "Q408" to "AU", "Q34" to "SE",
            "Q55" to "NL", "Q27" to "IE", "Q31" to "BE", "Q20" to "NO", "Q33" to "FI",
            "Q35" to "DK", "Q159" to "RU", "Q36" to "PL", "Q212" to "UA", "Q39" to "CH",
            "Q40" to "AT", "Q1033" to "NG", "Q258" to "ZA",
        )
    }
}
