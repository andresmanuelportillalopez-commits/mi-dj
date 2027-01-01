package com.midj.app.lyrics

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.midj.app.data.AppDatabase
import com.midj.app.data.LyricsEntity
import com.midj.app.data.TrackEntity
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LyricsCandidate
import com.midj.core.lyrics.LyricsQueryCleaner
import com.midj.core.lyrics.LyricsSource
import com.midj.core.lyrics.ParsedLyrics

/** Resultado del flujo en cascada de letras bajo demanda. */
sealed class LyricsResolution {
    data class Ready(
        val parsed: ParsedLyrics,
        val rawSynced: String?,
        val rawPlain: String?,
        val source: LyricsSource,
        val offsetMs: Long = 0L,
    ) : LyricsResolution()

    data class ChooseCandidate(
        val candidates: List<LyricsCandidate>,
        val cleanedTitle: String,
        val cleanedArtist: String,
    ) : LyricsResolution()

    data class NotFound(
        val message: String,
        val cleanedTitle: String,
        val cleanedArtist: String,
        val offline: Boolean = false,
    ) : LyricsResolution()
}

/**
 * Repositorio nativo de letras en cascada (solo bajo demanda al abrir la vista de letras):
 *  1. Caché local en Room (`lyrics_cache`) -> carga instantánea sin internet (con `offsetMs`).
 *  2. Archivo `.lrc` hermano en la misma carpeta SAF (solo lectura) -> se guarda en Room al instante.
 *  3. LRCLIB `/api/get` con título y artista limpios -> si coincide exacto, se guarda en Room.
 *  4. LRCLIB `/api/search` -> devuelve candidatos para que el usuario elija y se guarde en Room.
 *  5. Respaldo manual ("Pegar / Editar letra") para canciones locales o raras.
 */
class LyricsRepository(
    private val context: Context,
    private val db: AppDatabase,
    private val client: LrclibClient = LrclibClient(),
) {
    private val lyricsDao = db.lyrics()

    suspend fun loadForTrack(
        track: TrackEntity,
        treeUriStr: String?,
        isOnline: Boolean,
        bypassCache: Boolean = false,
    ): LyricsResolution {
        val cleanedTitle = LyricsQueryCleaner.cleanTitle(track.title)
        val cleanedArtist = LyricsQueryCleaner.cleanArtist(track.artistDisplay)
        val cleanedAlbum = LyricsQueryCleaner.cleanAlbum(track.album)
        val durationSec = if (track.durationMs > 0L) (track.durationMs / 1000L).toInt() else null

        // 1. Caché local Room
        if (!bypassCache) {
            val cached = lyricsDao.get(track.id)
            if (cached != null) {
                val parsed = LrcParser.parse(cached.syncedLyrics, cached.plainLyrics, cached.instrumental)
                if (!parsed.isEmpty || cached.instrumental) {
                    return LyricsResolution.Ready(
                        parsed = parsed,
                        rawSynced = cached.syncedLyrics,
                        rawPlain = cached.plainLyrics,
                        source = LyricsSource.fromName(cached.source),
                        offsetMs = cached.offsetMs,
                    )
                }
            }
        }

        // 2. Archivo .lrc asociado en la misma carpeta SAF (solo lectura, 100 % sin internet)
        if (!bypassCache && !treeUriStr.isNullOrBlank()) {
            val lrcContent = findSiblingLrc(track, Uri.parse(treeUriStr))
            if (!lrcContent.isNullOrBlank()) {
                val parsed = LrcParser.parse(lrcContent)
                if (!parsed.isEmpty) {
                    val entity = LyricsEntity(
                        trackId = track.id,
                        syncedLyrics = if (parsed.isSynced) lrcContent else null,
                        plainLyrics = if (parsed.isSynced) parsed.plainText else lrcContent,
                        source = LyricsSource.LOCAL_LRC.name,
                        instrumental = false,
                        updatedAt = System.currentTimeMillis(),
                        offsetMs = 0L,
                    )
                    lyricsDao.upsert(entity)
                    return LyricsResolution.Ready(
                        parsed = parsed,
                        rawSynced = entity.syncedLyrics,
                        rawPlain = entity.plainLyrics,
                        source = LyricsSource.LOCAL_LRC,
                        offsetMs = 0L,
                    )
                }
            }
        }

        // 3. Sin conexión -> avisar sin inventar (permite pegar/editar letra manualmente)
        if (!isOnline) {
            return LyricsResolution.NotFound(
                message = "Sin conexión a internet y no hay letra guardada para esta canción.",
                cleanedTitle = cleanedTitle,
                cleanedArtist = cleanedArtist,
                offline = true,
            )
        }

        // 4. Consulta exacta en LRCLIB (/api/get)
        val exact = runCatching {
            client.getExact(cleanedTitle, cleanedArtist, cleanedAlbum, durationSec)
        }.getOrNull()

        if (exact != null && exact.hasAnyLyrics) {
            return saveCandidate(track.id, exact, LyricsSource.LRCLIB_AUTO)
        }

        // 5. Respaldo en LRCLIB (/api/search) para elegir la versión correcta
        val candidates = runCatching {
            client.search(cleanedTitle, cleanedArtist, durationSec)
        }.getOrElse { err ->
            return LyricsResolution.NotFound(
                message = "No se pudo consultar LRCLIB (${err.message ?: "error de red"}).",
                cleanedTitle = cleanedTitle,
                cleanedArtist = cleanedArtist,
            )
        }

        if (candidates.isNotEmpty()) {
            return LyricsResolution.ChooseCandidate(
                candidates = candidates,
                cleanedTitle = cleanedTitle,
                cleanedArtist = cleanedArtist,
            )
        }

        return LyricsResolution.NotFound(
            message = "No se encontraron letras en LRCLIB para «$cleanedTitle».",
            cleanedTitle = cleanedTitle,
            cleanedArtist = cleanedArtist,
        )
    }

    /** Búsqueda manual en LRCLIB (p. ej. al pulsar «Buscar otras versiones» o editar el título). */
    suspend fun searchAlternatives(
        query: String,
        durationMs: Long,
    ): Result<List<LyricsCandidate>> = runCatching {
        val durationSec = if (durationMs > 0L) (durationMs / 1000L).toInt() else null
        client.searchFree(query, durationSec)
    }

    /** Guarda en caché local el candidato elegido por el usuario desde `/api/search`. */
    suspend fun saveCandidate(
        trackId: Long,
        candidate: LyricsCandidate,
        source: LyricsSource = LyricsSource.LRCLIB_MANUAL_PICK,
    ): LyricsResolution.Ready {
        val entity = LyricsEntity(
            trackId = trackId,
            syncedLyrics = candidate.syncedLyrics?.takeIf { it.isNotBlank() },
            plainLyrics = candidate.plainLyrics?.takeIf { it.isNotBlank() },
            source = source.name,
            instrumental = candidate.instrumental,
            updatedAt = System.currentTimeMillis(),
            offsetMs = 0L,
        )
        lyricsDao.upsert(entity)
        val parsed = LrcParser.parse(entity.syncedLyrics, entity.plainLyrics, entity.instrumental)
        return LyricsResolution.Ready(
            parsed = parsed,
            rawSynced = entity.syncedLyrics,
            rawPlain = entity.plainLyrics,
            source = source,
            offsetMs = 0L,
        )
    }

    /** Guarda texto plano o `.lrc` pegado/editado manualmente por el usuario en caché local. */
    suspend fun saveManualLyrics(trackId: Long, rawText: String): LyricsResolution.Ready? {
        val clean = rawText.trim()
        if (clean.isEmpty()) {
            lyricsDao.delete(trackId)
            return null
        }
        val prevOffset = lyricsDao.get(trackId)?.offsetMs ?: 0L
        val parsed = LrcParser.parse(clean)
        val entity = LyricsEntity(
            trackId = trackId,
            syncedLyrics = if (parsed.isSynced) clean else null,
            plainLyrics = if (parsed.isSynced) parsed.plainText else clean,
            source = LyricsSource.USER_MANUAL.name,
            instrumental = false,
            updatedAt = System.currentTimeMillis(),
            offsetMs = prevOffset,
        )
        lyricsDao.upsert(entity)
        return LyricsResolution.Ready(
            parsed = parsed,
            rawSynced = entity.syncedLyrics,
            rawPlain = entity.plainLyrics,
            source = LyricsSource.USER_MANUAL,
            offsetMs = prevOffset,
        )
    }

    /** Persiste la sincronía fina (`offsetMs`) por canción en Room. */
    suspend fun updateOffset(trackId: Long, offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-30_000L, 30_000L)
        lyricsDao.updateOffset(trackId, clamped, System.currentTimeMillis())
    }

    suspend fun clearCachedLyrics(trackId: Long) {
        lyricsDao.delete(trackId)
    }

    /**
     * Busca un archivo `.lrc` hermano en la misma carpeta SAF de la canción (solo lectura).
     * Ejemplo: `Cancion.flac` -> `Cancion.lrc`.
     */
    private fun findSiblingLrc(track: TrackEntity, treeUri: Uri): String? = runCatching {
        val trackUri = Uri.parse(track.uri)
        val docId = DocumentsContract.getDocumentId(trackUri) ?: return@runCatching null
        val slash = docId.lastIndexOf('/')
        val parentId = if (slash > 0) docId.substring(0, slash)
        else DocumentsContract.getTreeDocumentId(treeUri)

        val targetBase = track.fileName.substringBeforeLast('.', track.fileName).trim()
        val expectedLrc = "$targetBase.lrc"

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        var foundDocId: String? = null
        context.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (name.equals(expectedLrc, ignoreCase = true)) {
                    foundDocId = id
                    break
                }
            }
        }
        val lrcId = foundDocId ?: return@runCatching null
        val lrcUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, lrcId)
        context.contentResolver.openInputStream(lrcUri)?.use { inp ->
            inp.bufferedReader(Charsets.UTF_8).readText()
        }?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
