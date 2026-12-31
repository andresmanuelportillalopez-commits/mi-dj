package com.midj.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Caché local de letras sincronizadas (.lrc) o texto plano por canción.
 * Se llena bajo demanda (archivo .lrc local, LRCLIB automático, selección manual o pegado del usuario).
 */
@Entity(tableName = "lyrics_cache")
data class LyricsEntity(
    @PrimaryKey val trackId: Long,
    val syncedLyrics: String?,
    val plainLyrics: String?,
    val source: String,
    val instrumental: Boolean = false,
    val updatedAt: Long,
)

@Dao
interface LyricsDao {

    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId")
    fun observe(trackId: Long): Flow<LyricsEntity?>

    @Query("SELECT * FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun get(trackId: Long): LyricsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: LyricsEntity)

    @Query("DELETE FROM lyrics_cache WHERE trackId = :trackId")
    suspend fun delete(trackId: Long)
}
