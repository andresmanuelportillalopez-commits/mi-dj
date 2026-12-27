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
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

data class WikidataArtistResult(
    val entityId: String?,
    val country: String?,
    val genres: List<String>,
    val trace: String,
    val stats: HttpStats = HttpStats(),
)

/**
 * Cliente gratuito de Wikidata API (P495/P27 país y P136 género, cacheado 1 sola vez por artista)
 * con métricas HTTP, latencia y dato crudo.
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

        var totalMs = 0L
        var lastStats = HttpStats()

        val (qidEs, stEs) = searchMusicEntity(clean, "es")
        totalMs += stEs.latencyMs; lastStats = stEs
        val qid = qidEs ?: run {
            val (qidEn, stEn) = searchMusicEntity(clean, "en")
            totalMs += stEn.latencyMs; lastStats = stEn
            qidEn
        }
        if (qid == null) {
            val st = lastStats.copy(latencyMs = totalMs)
            return WikidataArtistResult(null, null, emptyList(), "RED · Wikidata «$clean» · ${st.format()} · sin entidad musical exacta", st)
        }

        val (entity, stEnt) = fetchEntity(qid, "claims")
        totalMs += stEnt.latencyMs; lastStats = stEnt
        val claims = entity?.get("claims")?.jsonObject
        if (claims == null) {
            val st = lastStats.copy(latencyMs = totalMs)
            return WikidataArtistResult(qid, null, emptyList(), "RED · Wikidata «$clean» (QID=$qid) · ${st.format()} · sin propiedades", st)
        }

        val countryQids = extractItemIds(claims, "P495") + extractItemIds(claims, "P27")
        var country: String? = null
        for (cQid in countryQids) {
            country = countryByQid[cQid] ?: fetchIso2FromCountryQid(cQid)
            if (country != null) break
        }

        val genreQids = extractItemIds(claims, "P136").take(5)
        val (genres, stGen) = resolveGenreLabels(genreQids)
        totalMs += stGen.latencyMs
        val finalStats = lastStats.copy(latencyMs = totalMs)
        val rawStr = "country=${country ?: "—"}, genres=${if (genres.isEmpty()) "—" else genres.joinToString("/")}"
        return WikidataArtistResult(
            qid, country, genres,
            "RED · Wikidata «$clean» (QID=$qid) · ${finalStats.format()} · raw=\"$rawStr\"",
            finalStats,
        )
    }

    private suspend fun searchMusicEntity(name: String, lang: String): Pair<String?, HttpStats> {
        val url = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbsearchentities")
            .addQueryParameter("search", name)
            .addQueryParameter("language", lang)
            .addQueryParameter("uselang", lang)
            .addQueryParameter("type", "item")
            .addQueryParameter("limit", "6")
            .addQueryParameter("format", "json")
            .build()
        val http = getJson(url.toString())
        val body = http.body ?: return null to http.stats
        val targetNorm = TextNorm.normalize(name)
        val qid = runCatching {
            val arr = json.parseToJsonElement(body).jsonObject["search"]?.jsonArray ?: return null to http.stats
            arr.map { it.jsonObject }.firstOrNull { item ->
                val label = TextNorm.normalize(item["label"]?.jsonPrimitive?.content ?: "")
                val matchText = TextNorm.normalize(item["match"]?.jsonObject?.get("text")?.jsonPrimitive?.content ?: "")
                val desc = TextNorm.normalize(item["description"]?.jsonPrimitive?.content ?: "")
                val exactName = label == targetNorm || matchText == targetNorm
                val isMusic = musicDescKeywords.any { kw -> desc.contains(kw) }
                exactName && isMusic
            }?.get("id")?.jsonPrimitive?.content
        }.getOrNull()
        return qid to http.stats
    }

    private suspend fun fetchEntity(qid: String, props: String): Pair<JsonObject?, HttpStats> {
        val url = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbgetentities")
            .addQueryParameter("ids", qid)
            .addQueryParameter("props", props)
            .addQueryParameter("format", "json")
            .build()
        val http = getJson(url.toString())
        val body = http.body ?: return null to http.stats
        val obj = runCatching {
            json.parseToJsonElement(body).jsonObject["entities"]?.jsonObject?.get(qid)?.jsonObject
        }.getOrNull()
        return obj to http.stats
    }

    private suspend fun fetchIso2FromCountryQid(countryQid: String): String? {
        val (ent, _) = fetchEntity(countryQid, "claims")
        val iso = ent?.get("claims")?.jsonObject?.get("P297")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("mainsnak")?.jsonObject?.get("datavalue")?.jsonObject?.get("value")?.jsonPrimitive?.content
        return Countries.normalize(iso)
    }

    private suspend fun resolveGenreLabels(qids: List<String>): Pair<List<String>, HttpStats> {
        if (qids.isEmpty()) return emptyList<String>() to HttpStats()
        val url = "https://www.wikidata.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbgetentities")
            .addQueryParameter("ids", qids.joinToString("|"))
            .addQueryParameter("props", "labels")
            .addQueryParameter("languages", "es|en")
            .addQueryParameter("format", "json")
            .build()
        val http = getJson(url.toString())
        val body = http.body ?: return emptyList<String>() to http.stats
        val list = runCatching {
            val entities = json.parseToJsonElement(body).jsonObject["entities"]?.jsonObject ?: return emptyList<String>() to http.stats
            qids.mapNotNull { id ->
                val labels = entities[id]?.jsonObject?.get("labels")?.jsonObject ?: return@mapNotNull null
                labels["es"]?.jsonObject?.get("value")?.jsonPrimitive?.content
                    ?: labels["en"]?.jsonObject?.get("value")?.jsonPrimitive?.content
            }.distinct()
        }.getOrDefault(emptyList())
        return list to http.stats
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

    private data class HttpOutcome(val body: String?, val stats: HttpStats)

    private suspend fun getJson(url: String): HttpOutcome = withContext(Dispatchers.IO) {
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
        HttpOutcome(body, HttpStats(code, System.currentTimeMillis() - t0, 0, timedOut))
    }

    companion object {
        private const val MIN_INTERVAL_MS = 500L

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
