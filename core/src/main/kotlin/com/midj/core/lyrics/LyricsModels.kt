package com.midj.core.lyrics

/** Origen de la letra guardada en caché local. */
enum class LyricsSource(val labelEs: String) {
    LOCAL_LRC("Archivo .lrc local"),
    LRCLIB_AUTO("LRCLIB (automático)"),
    LRCLIB_MANUAL_PICK("LRCLIB (seleccionada)"),
    USER_MANUAL("Guardada manualmente");

    companion object {
        fun fromName(raw: String?): LyricsSource =
            entries.firstOrNull { it.name == raw } ?: USER_MANUAL
    }
}

/** Marca de tiempo opcional por palabra o sílaba en formato LRC mejorado (`<mm:ss.xx>`). */
data class LrcWord(
    val timeMs: Long,
    val text: String,
)

/** Una línea de letra sincronizada con marca temporal en milisegundos. */
data class LrcLine(
    val timeMs: Long,
    val text: String,
    val words: List<LrcWord> = emptyList(),
)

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
