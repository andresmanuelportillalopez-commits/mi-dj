package com.midj.app.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.midj.core.filter.ExclusionRule
import com.midj.core.filter.ExclusionScope
import com.midj.core.filter.ExclusionType

/** Exclusión de canción, artista, álbum o género (por hoy o para siempre). */
@Entity(
    tableName = "exclusion",
    indices = [Index(value = ["type", "value"], unique = true)],
)
data class ExclusionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,
    val value: String,
    val displayName: String,
    val scope: String,
    /** Fecha local YYYY-MM-DD (caduca al día siguiente cuando scope == TODAY). */
    val activeDate: String,
    val createdAt: Long,
) {
    fun toRule(): ExclusionRule? {
        val t = runCatching { ExclusionType.valueOf(type) }.getOrNull() ?: return null
        val s = runCatching { ExclusionScope.valueOf(scope) }.getOrNull() ?: return null
        return ExclusionRule(id, t, value, displayName, s, activeDate)
    }
}

/** Lista dinámica guardada: almacena la orden de texto y los chips elegidos. */
@Entity(tableName = "saved_list")
data class SavedListEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val queryText: String,
    /** DjFilter serializado (chips + exclusiones inline). */
    val filterJson: String,
    val createdAt: Long,
)
