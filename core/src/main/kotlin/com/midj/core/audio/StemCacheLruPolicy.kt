package com.midj.core.audio

/** Entrada lógica de una canción con pistas separadas en caché (`cacheDir/karaoke_stems/<songId>/`). */
data class StemCacheEntry(
    val songId: Long,
    val lastUsedMs: Long,
    val sizeBytes: Long = 0L,
)

/**
 * Política LRU (Least Recently Used) pura para controlar el almacenamiento de pistas separadas
 * en `cacheDir/karaoke_stems/` (por defecto máximo **15 canciones**).
 */
object StemCacheLruPolicy {

    const val DEFAULT_MAX_CACHED_SONGS = 15

    /**
     * Devuelve la lista de entradas más antiguas que deben eliminarse para respetar [maxEntries].
     * Nunca expulsa canciones presentes en [protectedSongIds] (p. ej. la canción que suena ahora).
     */
    fun selectEntriesToEvict(
        entries: List<StemCacheEntry>,
        maxEntries: Int = DEFAULT_MAX_CACHED_SONGS,
        protectedSongIds: Set<Long> = emptySet(),
    ): List<StemCacheEntry> {
        val limit = maxEntries.coerceAtLeast(0)
        if (entries.size <= limit) return emptyList()

        val overflow = entries.size - limit
        return entries
            .asSequence()
            .filter { it.songId !in protectedSongIds }
            .sortedWith(compareBy<StemCacheEntry> { it.lastUsedMs }.thenBy { it.songId })
            .take(overflow)
            .toList()
    }
}
