package com.midj.core.filter

import com.midj.core.TextNorm
import kotlin.random.Random

/**
 * Motor puro de ordenamiento y agrupación para la lista filtrada de «Mi DJ» y su cola (v1.1).
 */
enum class TrackSortField(val id: String, val labelEs: String, val labelEn: String) {
    TITLE("title", "Título", "Title"),
    ARTIST("artist", "Artista (agrupado)", "Artist (grouped)"),
    YEAR("year", "Año / Época", "Year / Era"),
    ALBUM("album", "Álbum", "Album"),
    DURATION("duration", "Duración", "Duration"),
    DATE_ADDED("date_added", "Fecha de agregado", "Date added"),
    SHUFFLE("shuffle", "Orden aleatorio (Mezcla)", "Random order (Shuffle)");

    companion object {
        fun fromId(raw: String?): TrackSortField = entries.firstOrNull { it.id == raw } ?: TITLE
    }
}

enum class SortDirection(val id: String) {
    ASC("asc"),
    DESC("desc");

    fun toggle(): SortDirection = if (this == ASC) DESC else ASC

    companion object {
        fun fromId(raw: String?): SortDirection = entries.firstOrNull { it.id == raw } ?: ASC
    }
}

data class TrackSortConfig(
    val field: TrackSortField = TrackSortField.TITLE,
    val direction: SortDirection = SortDirection.ASC,
    val showArtistHeaders: Boolean = true,
    val shuffleSeed: Long = 1L,
)

data class SortableTrackMeta(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String?,
    val year: Int?,
    val durationMs: Long,
    val addedAt: Long,
    /** Fecha real de modificación del archivo (DATE_MODIFIED / lastModified). Prioritaria para orden cronológico. */
    val modifiedAt: Long = 0L,
    /** Número de pista dentro del álbum (desempate natural en orden por Álbum y Artista). */
    val trackNumber: Int? = null,
) {
    /** Marca temporal cronológica efectiva en milisegundos (prioriza modifiedAt y cae a addedAt). */
    val effectiveChronologicalMs: Long
        get() {
            val mod = TrackSortEngine.normalizeEpochMs(modifiedAt)
            return if (mod > 0L) mod else TrackSortEngine.normalizeEpochMs(addedAt)
        }
}

object TrackSortEngine {

    /**
     * Normaliza marcas de tiempo en segundos Unix (p. ej. MediaStore DATE_MODIFIED/DATE_ADDED)
     * o en milisegundos (File.lastModified / SAF COLUMN_LAST_MODIFIED) a milisegundos.
     */
    fun normalizeEpochMs(raw: Long): Long = when {
        raw <= 0L -> 0L
        raw < 100_000_000_000L -> raw * 1000L
        else -> raw
    }

    fun <T> sort(
        items: List<T>,
        config: TrackSortConfig,
        metaOf: (T) -> SortableTrackMeta,
    ): List<T> {
        if (items.size <= 1) return items
        if (config.field == TrackSortField.SHUFFLE) {
            return items.shuffled(Random(config.shuffleSeed))
        }

        val decorated = items.map { item ->
            val m = metaOf(item)
            Decorated(
                item = item,
                meta = m,
                titleKey = TextNorm.normalize(m.title),
                artistKey = TextNorm.normalize(m.artist),
                albumKey = TextNorm.normalize(m.album ?: ""),
                modifiedMs = m.effectiveChronologicalMs,
                addedMs = normalizeEpochMs(m.addedAt),
            )
        }

        val asc = config.direction == SortDirection.ASC
        val comparator: Comparator<Decorated<T>> = when (config.field) {
            TrackSortField.TITLE -> Comparator { a, b ->
                val c = a.titleKey.compareTo(b.titleKey)
                val primary = if (asc) c else -c
                if (primary != 0) primary else a.artistKey.compareTo(b.artistKey)
            }
            TrackSortField.ARTIST -> Comparator { a, b ->
                // Agrupa todas las canciones del mismo artista juntas; dentro del artista ordena por álbum, pista y título.
                val c = a.artistKey.compareTo(b.artistKey)
                val primary = if (asc) c else -c
                if (primary != 0) primary
                else {
                    val alb = a.albumKey.compareTo(b.albumKey)
                    if (alb != 0) alb else compareTrackNumberThenTitle(a, b)
                }
            }
            TrackSortField.YEAR -> Comparator { a, b ->
                val ya = a.meta.year
                val yb = b.meta.year
                // Las canciones sin año siempre quedan al final tanto en asc como en desc.
                when {
                    ya == null && yb == null -> a.titleKey.compareTo(b.titleKey)
                    ya == null -> 1
                    yb == null -> -1
                    else -> {
                        val c = ya.compareTo(yb)
                        val primary = if (asc) c else -c
                        if (primary != 0) primary
                        else {
                            val art = a.artistKey.compareTo(b.artistKey)
                            if (art != 0) art else a.titleKey.compareTo(b.titleKey)
                        }
                    }
                }
            }
            TrackSortField.ALBUM -> Comparator { a, b ->
                val hasA = a.albumKey.isNotEmpty()
                val hasB = b.albumKey.isNotEmpty()
                when {
                    !hasA && !hasB -> a.titleKey.compareTo(b.titleKey)
                    !hasA -> 1
                    !hasB -> -1
                    else -> {
                        val c = a.albumKey.compareTo(b.albumKey)
                        val primary = if (asc) c else -c
                        if (primary != 0) primary else compareTrackNumberThenTitle(a, b)
                    }
                }
            }
            TrackSortField.DURATION -> Comparator { a, b ->
                val c = a.meta.durationMs.compareTo(b.meta.durationMs)
                val primary = if (asc) c else -c
                if (primary != 0) primary else a.titleKey.compareTo(b.titleKey)
            }
            TrackSortField.DATE_ADDED -> Comparator { a, b ->
                // Criterio principal: fecha real del archivo (DATE_MODIFIED / lastModified).
                // Desempate 1: DATE_ADDED (scannedAt). Desempate 2: título normalizado.
                val modCmp = a.modifiedMs.compareTo(b.modifiedMs)
                val primary = if (asc) modCmp else -modCmp
                if (primary != 0) primary
                else {
                    val addCmp = a.addedMs.compareTo(b.addedMs)
                    val secondary = if (asc) addCmp else -addCmp
                    if (secondary != 0) secondary else a.titleKey.compareTo(b.titleKey)
                }
            }
            TrackSortField.SHUFFLE -> Comparator { _, _ -> 0 }
        }

        return decorated.sortedWith(comparator).map { it.item }
    }

    private fun <T> compareTrackNumberThenTitle(a: Decorated<T>, b: Decorated<T>): Int {
        val na = a.meta.trackNumber?.takeIf { it > 0 }
        val nb = b.meta.trackNumber?.takeIf { it > 0 }
        val numCmp = when {
            na == null && nb == null -> 0
            na == null -> 1
            nb == null -> -1
            else -> na.compareTo(nb)
        }
        return if (numCmp != 0) numCmp else a.titleKey.compareTo(b.titleKey)
    }

    private data class Decorated<T>(
        val item: T,
        val meta: SortableTrackMeta,
        val titleKey: String,
        val artistKey: String,
        val albumKey: String,
        val modifiedMs: Long,
        val addedMs: Long,
    )
}
