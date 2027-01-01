package com.midj.core.lyrics

/**
 * Parser nativo de formato `.lrc` (estándar y extendido) y buscador de línea activa en tiempo real.
 * Soporta:
 *  - `[mm:ss.xx]`, `[mm:ss.xxx]`, `[mm:ss:xx]` y `[mm:ss]`
 *  - Múltiples marcas de tiempo en una misma línea (p. ej. estribillos `[00:45.10][01:52.30]Coro`)
 *  - Etiqueta `[offset:+/-ms]`
 *  - Limpieza de etiquetas inline de LRC mejorado `<mm:ss.xx>`
 *  - Respaldo automático a texto plano si no hay marcas de tiempo válidas.
 */
object LrcParser {

    private val TIME_TAG = Regex("""\[(\d{1,3}):(\d{2})(?:[\.:](\d{1,3}))?\]""")
    private val OFFSET_TAG = Regex("""^\[offset:\s*([+-]?\d+)\s*\]$""", RegexOption.IGNORE_CASE)
    private val META_TAG = Regex("""^\[(ar|ti|al|au|by|length|re|ve|id|la|tool):.*\]$""", RegexOption.IGNORE_CASE)
    private val WORD_TIME_TAG = Regex("""<\d{1,3}:\d{2}(?:[\.:]\d{1,3})?>""")

    /** Parsea contenido `.lrc` sincronizado o texto plano. */
    fun parse(
        syncedLyrics: String?,
        plainLyrics: String? = null,
        instrumental: Boolean = false,
    ): ParsedLyrics {
        if (instrumental && syncedLyrics.isNullOrBlank() && plainLyrics.isNullOrBlank()) {
            return ParsedLyrics(emptyList(), isSynced = false, plainText = "", instrumental = true)
        }

        val candidate = syncedLyrics?.takeIf { it.isNotBlank() } ?: plainLyrics.orEmpty()
        val cleanRaw = candidate.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        if (cleanRaw.isBlank()) {
            return ParsedLyrics(emptyList(), isSynced = false, plainText = "", instrumental = instrumental)
        }

        var offsetMs = 0L
        val parsed = ArrayList<LrcLine>()

        for (rawLine in cleanRaw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            val offsetMatch = OFFSET_TAG.matchEntire(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            if (META_TAG.matches(line)) continue

            val matches = TIME_TAG.findAll(line).toList()
            if (matches.isEmpty()) continue

            val bodyWithoutLineTags = TIME_TAG.replace(line, "")
            val text = bodyWithoutLineTags
                .replace(WORD_TIME_TAG, "")
                .trim()
            val wordTokens = parseWordTimestamps(bodyWithoutLineTags, offsetMs)

            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues[3]
                val fracMs = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> (fracRaw.take(3).toLongOrNull() ?: 0L)
                }
                val totalMs = (min * 60_000L + sec * 1000L + fracMs - offsetMs).coerceAtLeast(0L)
                parsed += LrcLine(
                    timeMs = totalMs,
                    text = text,
                    words = if (matches.size == 1) wordTokens else emptyList(),
                )
            }
        }

        if (parsed.isNotEmpty()) {
            val sorted = parsed.sortedBy { it.timeMs }
            val plainFallback = plainLyrics?.takeIf { it.isNotBlank() }
                ?: sorted.mapNotNull { it.text.takeIf { t -> t.isNotBlank() } }.joinToString("\n")
            return ParsedLyrics(
                lines = sorted,
                isSynced = true,
                plainText = plainFallback,
                instrumental = false,
            )
        }

        // Sin marcas de tiempo válidas → texto plano limpio con scroll manual
        val plain = (plainLyrics?.takeIf { it.isNotBlank() } ?: cleanRaw).trim()
        return ParsedLyrics(
            lines = emptyList(),
            isSynced = false,
            plainText = plain,
            instrumental = instrumental,
        )
    }

    /**
     * Devuelve el índice de la línea activa para [positionMs] mediante búsqueda binaria O(log N).
     * Devuelve -1 si la reproducción aún no alcanza el primer verso.
     */
    fun findActiveLineIndex(lines: List<LrcLine>, positionMs: Long): Int {
        if (lines.isEmpty() || positionMs < lines.first().timeMs) return -1
        var lo = 0
        var hi = lines.lastIndex
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    /** Formatea una marca temporal en milisegundos como `mm:ss` para mostrar al usuario. */
    fun formatTimestamp(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return "%02d:%02d".format(totalSec / 60L, totalSec % 60L)
    }

    /** Formatea milisegundos en formato Enhanced LRC `mm:ss.xx` (centésimas de segundo). */
    fun formatEnhancedTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalCentis = (safe + 5L) / 10L
        val centis = totalCentis % 100L
        val totalSec = totalCentis / 100L
        val sec = totalSec % 60L
        val min = totalSec / 60L
        return "%02d:%02d.%02d".format(min, sec, centis)
    }

    /**
     * Serializa líneas sincronizadas a formato **Enhanced LRC**:
     * `[mm:ss.xx] <mm:ss.xx>palabra1<mm:ss.xx> <mm:ss.xx>palabra2<mm:ss.xx>`
     * preservando tildes, `ñ`, puntuación y pausas exactas entre palabras.
     */
    fun serializeEnhancedLrc(lines: List<LrcLine>): String {
        val sb = StringBuilder()
        for ((idx, line) in lines.withIndex()) {
            if (idx > 0) sb.append('\n')
            sb.append('[').append(formatEnhancedTime(line.timeMs)).append(']')
            if (line.words.isNotEmpty()) {
                sb.append(' ')
                line.words.forEachIndexed { wIdx, w ->
                    if (wIdx > 0) sb.append(' ')
                    val wordText = w.text.trim()
                    sb.append('<').append(formatEnhancedTime(w.timeMs)).append('>').append(wordText)
                    val endMs = w.endTimeMs
                    if (endMs != null && endMs >= w.timeMs) {
                        sb.append('<').append(formatEnhancedTime(endMs)).append('>')
                    }
                }
            } else if (line.text.isNotBlank()) {
                sb.append(line.text.trim())
            }
        }
        return sb.toString()
    }

    private val WORD_TIME_CAPTURE = Regex("""<(\d{1,3}):(\d{2})(?:[\.:](\d{1,3}))?>""")

    private fun parseWordTimestamps(rawBody: String, offsetMs: Long): List<LrcWord> {
        val matches = WORD_TIME_CAPTURE.findAll(rawBody).toList()
        if (matches.isEmpty()) return emptyList()
        val out = ArrayList<LrcWord>(matches.size)
        for (i in matches.indices) {
            val m = matches[i]
            val min = m.groupValues[1].toLongOrNull() ?: continue
            val sec = m.groupValues[2].toLongOrNull() ?: continue
            val fracRaw = m.groupValues[3]
            val fracMs = when (fracRaw.length) {
                0 -> 0L
                1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                else -> (fracRaw.take(3).toLongOrNull() ?: 0L)
            }
            val startIdx = m.range.last + 1
            val endIdx = if (i + 1 < matches.size) matches[i + 1].range.first else rawBody.length
            val chunk = rawBody.substring(startIdx, endIdx)
            val ts = (min * 60_000L + sec * 1000L + fracMs - offsetMs).coerceAtLeast(0L)
            if (chunk.isBlank()) {
                // Etiqueta de cierre `<endMs>` tras la palabra anterior (preserva pausas entre palabras)
                if (out.isNotEmpty()) {
                    val prev = out[out.lastIndex]
                    if (prev.endTimeMs == null && ts >= prev.timeMs) {
                        out[out.lastIndex] = prev.copy(endTimeMs = ts)
                    }
                }
            } else {
                out += LrcWord(timeMs = ts, text = chunk.trim())
            }
        }
        return out
    }
}
