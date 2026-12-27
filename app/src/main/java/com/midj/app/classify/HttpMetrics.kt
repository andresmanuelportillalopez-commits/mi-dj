package com.midj.app.classify

import java.util.Locale

/** Métricas técnicas compactas de una consulta HTTP (para diagnóstico y resúmenes por etapa). */
data class HttpStats(
    val httpCode: Int? = null,
    val latencyMs: Long = 0L,
    val retries: Int = 0,
    val timedOut: Boolean = false,
) {
    fun format(): String = buildString {
        if (timedOut) append("TIMEOUT")
        else if (httpCode != null) append("HTTP $httpCode")
        else append("RED_ERR")
        append(" · ${latencyMs}ms")
        if (retries > 0) append(" · reintentos=$retries")
    }
}

/** Acumulador de métricas por etapa o corrida completa. */
class StageCounter(private val startedAtMs: Long = System.currentTimeMillis()) {
    var networkCalls = 0
    var cacheHits = 0
    var http200 = 0
    var http404 = 0
    var http503 = 0
    var http429 = 0
    var timeouts = 0
    var otherErrors = 0

    fun record(stats: HttpStats) {
        networkCalls++
        if (stats.timedOut) {
            timeouts++
        } else when (stats.httpCode) {
            200 -> http200++
            404 -> http404++
            503 -> http503++
            429 -> http429++
            else -> otherErrors++
        }
    }

    fun mergeFrom(other: StageCounter) {
        networkCalls += other.networkCalls
        cacheHits += other.cacheHits
        http200 += other.http200
        http404 += other.http404
        http503 += other.http503
        http429 += other.http429
        timeouts += other.timeouts
        otherErrors += other.otherErrors
    }

    fun elapsedLabel(): String {
        val ms = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
        return if (ms < 60_000) String.format(Locale.US, "%.1fs", ms / 1000.0)
        else String.format(Locale.US, "%dm%02ds", ms / 60_000, (ms / 1000) % 60)
    }

    fun summaryLine(stageTitle: String): String =
        "Fin $stageTitle (${elapsedLabel()}) · RED=$networkCalls · CACHÉ=$cacheHits · " +
            "HTTP200=$http200 · 404=$http404 · 503=$http503 · 429=$http429 · timeouts=$timeouts" +
            if (otherErrors > 0) " · otros=$otherErrors" else ""
}
