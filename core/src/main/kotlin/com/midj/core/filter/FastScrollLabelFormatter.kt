package com.midj.core.filter

import com.midj.core.TextNorm
import java.time.Instant
import java.time.ZoneId

/**
 * Formateador puro para la burbuja flotante del Fast Scroller inteligente.
 * Garantiza coherencia exacta con el criterio de ordenamiento activo.
 */
object FastScrollLabelFormatter {

    private val MONTHS_ES = arrayOf(
        "Ene", "Feb", "Mar", "Abr", "May", "Jun",
        "Jul", "Ago", "Sep", "Oct", "Nov", "Dic",
    )

    private val MONTHS_EN = arrayOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    )

    /** Inicial normalizada A–Z (sin tildes), o "#" para números/símbolos/vacío. */
    fun initialOf(raw: String?): String {
        val norm = TextNorm.normalize(raw ?: "")
        val first = norm.firstOrNull() ?: return "#"
        return if (first in 'a'..'z') first.uppercaseChar().toString() else "#"
    }

    /** Formato "Dic 2026" / "Nov 2026" desde una marca temporal en ms o segundos. */
    fun monthYearOf(
        epochRaw: Long,
        english: Boolean = false,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val ms = TrackSortEngine.normalizeEpochMs(epochRaw)
        if (ms <= 0L) return if (english) "No date" else "Sin fecha"
        val dt = Instant.ofEpochMilli(ms).atZone(zoneId)
        val months = if (english) MONTHS_EN else MONTHS_ES
        val m = months[(dt.monthValue - 1).coerceIn(0, 11)]
        return "$m ${dt.year}"
    }

    /** Etiqueta coherente para una canción según el [TrackSortField] activo. */
    fun labelForTrack(
        meta: SortableTrackMeta,
        field: TrackSortField,
        index: Int,
        english: Boolean = false,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = when (field) {
        TrackSortField.TITLE -> initialOf(meta.title)
        TrackSortField.ARTIST -> initialOf(meta.artist)
        TrackSortField.ALBUM -> initialOf(meta.album)
        TrackSortField.YEAR -> meta.year?.toString() ?: (if (english) "No year" else "Sin año")
        TrackSortField.DURATION -> formatDuration(meta.durationMs)
        TrackSortField.DATE_ADDED -> monthYearOf(meta.effectiveChronologicalMs, english, zoneId)
        TrackSortField.SHUFFLE -> "#${index + 1}"
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(totalSec / 60L, totalSec % 60L)
    }
}
