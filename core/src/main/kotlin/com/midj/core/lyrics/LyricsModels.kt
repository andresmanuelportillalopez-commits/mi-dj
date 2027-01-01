package com.midj.core.lyrics

/** Origen de la letra guardada en caché local. */
enum class LyricsSource(val labelEs: String) {
    LOCAL_LRC("Archivo .lrc local"),
    LRCLIB_AUTO("LRCLIB (automático)"),
    LRCLIB_MANUAL_PICK("LRCLIB (seleccionada)"),
    USER_MANUAL("Guardada manualmente"),
    AI_CTC_ALIGNED("IA Offline (palabra por palabra)");

    companion object {
        fun fromName(raw: String?): LyricsSource =
            entries.firstOrNull { it.name == raw } ?: USER_MANUAL
    }
}

/** Marca de tiempo opcional por palabra o sílaba en formato LRC mejorado (`<mm:ss.xx>`). */
data class LrcWord(
    val timeMs: Long,
    val text: String,
    /** Marca de fin explícita en ms (si existe, permite pausas reales entre palabras). */
    val endTimeMs: Long? = null,
) {
    val startMs: Long get() = timeMs
}

/** Palabra resuelta con inicio y fin exactos `[startMs, endMs]` para tinción viva en tiempo real. */
data class TimedWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

/** Una línea de letra sincronizada con marca temporal en milisegundos. */
data class LrcLine(
    val timeMs: Long,
    val text: String,
    val words: List<LrcWord> = emptyList(),
) {
    /**
     * Convierte las marcas [words] en [TimedWord] con `[startMs, endMs]` resueltos:
     *  - Si una palabra trae `endTimeMs` explícito (p. ej. generado por CTC Forced Aligner),
     *    lo respeta intacto preservando pausas intermedias dentro de la frase.
     *  - Si no trae `endTimeMs`, usa el inicio de la siguiente palabra o [lineEndMs].
     */
    fun resolveTimedWords(lineEndMs: Long): List<TimedWord> {
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<TimedWord>(words.size)
        for (i in words.indices) {
            val w = words[i]
            val cleanText = w.text.trim()
            if (cleanText.isEmpty()) continue
            val nextStart = words.getOrNull(i + 1)?.timeMs ?: lineEndMs
            val resolvedEnd = (w.endTimeMs ?: nextStart)
                .coerceAtLeast(w.timeMs + 40L)
                .coerceAtMost(maxOf(nextStart, w.timeMs + 40L))
            out += TimedWord(
                text = cleanText,
                startMs = w.timeMs,
                endMs = resolvedEnd,
            )
        }
        return out
    }
}

/** Resultado listo para renderizar en modo Karaoke (.lrc) o texto plano. */
data class ParsedLyrics(
    val lines: List<LrcLine>,
    val isSynced: Boolean,
    val plainText: String,
    val instrumental: Boolean = false,
) {
    val isEmpty: Boolean
        get() = !instrumental && lines.isEmpty() && plainText.isBlank()
}

/** Candidato devuelto por LRCLIB (`/api/get` o `/api/search`). */
data class LyricsCandidate(
    val id: Long,
    val trackName: String,
    val artistName: String,
    val albumName: String?,
    val durationSec: Int?,
    val syncedLyrics: String?,
    val plainLyrics: String?,
    val instrumental: Boolean,
) {
    val hasSynced: Boolean get() = !syncedLyrics.isNullOrBlank()
    val hasAnyLyrics: Boolean get() = hasSynced || !plainLyrics.isNullOrBlank() || instrumental
}
