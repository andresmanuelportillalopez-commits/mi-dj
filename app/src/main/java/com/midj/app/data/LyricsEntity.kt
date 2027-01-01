package com.midj.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Caché local de letras sincronizadas (.lrc) o texto plano por canción.
 * Se llena bajo demanda (archivo .lrc local, LRCLIB automático, selección manual o pegado del usuario)
 * y guarda la sincronía fina `offsetMs` por canción.
 */
@Entity(tableName = "lyrics_cache")
data class LyricsEntity(
    @PrimaryKey val trackId: Long,
    val syncedLyrics: String?,
    val plainLyrics: String?,
    val source: String,
    val instrumental: Boolean = false,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "0") val offsetMs: Long = 0L,
    @ColumnInfo(defaultValue = "0") val isManualSelection: Boolean = false,
)

@Dao
interface LyricsDao {

    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId")
    fun observe(trackId: Long): Flow<LyricsEntity?>

    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun get(trackId: Long): LyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LyricsEntity)

    @Query("UPDATE lyrics_cache SET offsetMs = :offsetMs, updatedAt = :updatedAt WHERE trackId = :trackId")
    suspend fun updateOffset(trackId: Long, offsetMs: Long, updatedAt: Long)

    @Query("SELECT COUNT(*) FROM lyrics_cache")
    fun count(): Flow<Int>

    @Query("DELETE FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun delete(trackId: Long)

    @Query("DELETE FROM lyrics_cache")
    suspend fun clearAll()
}
