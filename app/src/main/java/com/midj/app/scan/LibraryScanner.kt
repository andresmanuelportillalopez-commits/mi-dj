package com.midj.app.scan

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.room.withTransaction
import com.midj.app.data.AppDatabase
import com.midj.app.data.ArtistEntity
import com.midj.app.data.FileStamp
import com.midj.app.data.TrackArtistEntity
import com.midj.app.data.TrackEntity
import com.midj.core.ArtistSplitter
import com.midj.core.DecadeRules
import com.midj.core.TextNorm
import java.io.File

data class AudioFile(
    val uri: Uri,
    val documentId: String,
    val name: String,
    val mime: String?,
    val size: Long,
    val lastModified: Long,
)

private data class MediaStoreTime(val dateModifiedMs: Long, val dateAddedMs: Long)

/**
 * Recorre la carpeta elegida (con permiso de SOLO LECTURA) y actualiza la base de datos.
 * Nunca escribe, mueve ni borra archivos: si un archivo desaparece, solo se quita de la biblioteca.
 */
class LibraryScanner(
    private val context: Context,
    private val db: AppDatabase,
) {
    private val reader = TagReader(context)
    private val dao = db.library()

    private val audioExt = setOf("flac", "mp3", "m4a", "aac", "ogg", "opus", "wav", "wma", "alac", "aiff", "aif")

    fun listAudio(treeUri: Uri): List<AudioFile> {
        val out = ArrayList<AudioFile>()
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val stack = ArrayDeque<String>().apply { add(rootId) }
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        while (stack.isNotEmpty()) {
            val parent = stack.removeLast()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parent)
            context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: ""
                    val mime = c.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        stack.add(id)
                        continue
                    }
                    val ext = name.substringAfterLast('.', "").lowercase()
                    val isAudio = mime?.startsWith("audio/") == true || ext in audioExt
                    if (!isAudio || name.startsWith(".")) continue
                    out += AudioFile(
                        uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id),
                        documentId = id,
                        name = name,
                        mime = mime,
                        size = if (c.isNull(3)) 0 else c.getLong(3),
                        lastModified = if (c.isNull(4)) 0 else c.getLong(4),
                    )
                }
            }
        }
        return out
    }

    /**
     * Escaneo incremental. [onProgress] recibe (procesados, total).
     * Devuelve (nuevas o actualizadas, eliminadas de la biblioteca).
     *
     * Usa DATE_MODIFIED de MediaStore (y File.lastModified / SAF COLUMN_LAST_MODIFIED como respaldo)
     * para mantener un orden cronológico real incluso al copiar o mover descargas de Telegram.
     * Además detecta archivos movidos de subcarpeta (mismo nombre y tamaño único) conservando su ID
     * y todas sus clasificaciones manuales y caché de letras.
     */
    suspend fun scan(treeUri: Uri, onProgress: suspend (Int, Int) -> Unit): Pair<Int, Int> {
        val files = listAudio(treeUri)
        val existing = dao.stamps().associateBy { it.uri }
        val mediaStoreTimes = queryMediaStoreTimes()
        val seenUris = files.mapTo(HashSet(files.size)) { it.uri.toString() }

        // Detección segura de archivos movidos entre subcarpetas: solo empareja si (fileName, size) es único
        // tanto entre los desaparecidos como entre los nuevos.
        val missingStamps = existing.values.filter { it.uri !in seenUris }
        val missingBySig = missingStamps.groupBy { it.fileName to it.size }
        val newBySig = files.filter { it.uri.toString() !in existing }.groupBy { it.name to it.size }
        val movedIds = HashSet<Long>()

        var changed = 0
        onProgress(0, files.size)

        files.forEachIndexed { i, f ->
            val key = f.uri.toString()
            val prev = existing[key]
            val (realModifiedMs, mediaAddedMs) = resolveRealTimestamps(f, mediaStoreTimes)

            if (prev != null) {
                if (prev.size != f.size || prev.lastModified != realModifiedMs) {
                    val ok = runCatching {
                        importFile(
                            f = f,
                            existingId = prev.id,
                            realModifiedMs = realModifiedMs,
                            preservedAddedMs = prev.scannedAt.takeIf { it > 0L } ?: mediaAddedMs,
                        )
                    }.isSuccess
                    if (ok) changed++
                }
            } else {
                val sig = f.name to f.size
                val missingGroup = missingBySig[sig]
                val newGroup = newBySig[sig]
                val relocated: FileStamp? = if (
                    f.size > 0L && missingGroup?.size == 1 && newGroup?.size == 1
                ) missingGroup.first() else null

                if (relocated != null && movedIds.add(relocated.id)) {
                    // Archivo movido de carpeta: conserva su ID, clasificaciones y letras en caché.
                    dao.updateTrackLocation(relocated.id, key, realModifiedMs)
                    changed++
                } else {
                    val ok = runCatching {
                        importFile(
                            f = f,
                            existingId = 0L,
                            realModifiedMs = realModifiedMs,
                            preservedAddedMs = mediaAddedMs,
                        )
                    }.isSuccess
                    if (ok) changed++
                }
            }
            if (i % 10 == 0 || i == files.size - 1) onProgress(i + 1, files.size)
        }

        val trulyMissing = missingStamps.filter { it.id !in movedIds }.map { it.id }
        if (trulyMissing.isNotEmpty()) {
            db.withTransaction {
                trulyMissing.chunked(500).forEach { chunk ->
                    dao.clearTrackArtistsFor(chunk)
                    dao.deleteTracks(chunk)
                }
                dao.deleteOrphanArtists()
            }
        }
        return changed to trulyMissing.size
    }

    /**
     * Consulta MediaStore una sola vez por escaneo (si es accesible sin pedir permisos extra)
     * para obtener DATE_MODIFIED y DATE_ADDED por (DISPLAY_NAME, SIZE).
     */
    private fun queryMediaStoreTimes(): Map<Pair<String, Long>, MediaStoreTime> {
        val out = HashMap<Pair<String, Long>, MediaStoreTime>()
        runCatching {
            val cols = arrayOf(
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_ADDED,
            )
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                cols,
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val size = if (c.isNull(1)) 0L else c.getLong(1)
                    val modSec = if (c.isNull(2)) 0L else c.getLong(2)
                    val addSec = if (c.isNull(3)) 0L else c.getLong(3)
                    if (modSec > 0L || addSec > 0L) {
                        out[name to size] = MediaStoreTime(
                            dateModifiedMs = if (modSec > 0L) modSec * 1000L else 0L,
                            dateAddedMs = if (addSec > 0L) addSec * 1000L else 0L,
                        )
                    }
                }
            }
        }
        return out
    }

    /**
     * Prioridad para fecha cronológica real:
     *  1. MediaStore.Audio.Media.DATE_MODIFIED (si está disponible y > 0)
     *  2. File(path).lastModified() (si el documentId apunta a almacenamiento primario legible)
     *  3. SAF DocumentsContract.Document.COLUMN_LAST_MODIFIED
     *  4. MediaStore DATE_ADDED o fecha actual como último recurso.
     */
    private fun resolveRealTimestamps(
        f: AudioFile,
        mediaTimes: Map<Pair<String, Long>, MediaStoreTime>,
    ): Pair<Long, Long> {
        val msInfo = mediaTimes[f.name to f.size] ?: querySingleMediaStoreTime(f.uri)
        val fileModMs = resolveFileLastModifiedMs(f.documentId)
        val modMs = when {
            msInfo != null && msInfo.dateModifiedMs > 0L -> msInfo.dateModifiedMs
            fileModMs > 0L -> fileModMs
            f.lastModified > 0L -> f.lastModified
            msInfo != null && msInfo.dateAddedMs > 0L -> msInfo.dateAddedMs
            else -> System.currentTimeMillis()
        }
        val addedMs = when {
            msInfo != null && msInfo.dateAddedMs > 0L -> msInfo.dateAddedMs
            else -> System.currentTimeMillis()
        }
        return modMs to addedMs
    }

    private fun querySingleMediaStoreTime(docUri: Uri): MediaStoreTime? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            val mediaUri = MediaStore.getMediaUri(context, docUri) ?: return@runCatching null
            val cols = arrayOf(
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.DATE_ADDED,
            )
            context.contentResolver.query(mediaUri, cols, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val modSec = if (c.isNull(0)) 0L else c.getLong(0)
                    val addSec = if (c.isNull(1)) 0L else c.getLong(1)
                    if (modSec > 0L || addSec > 0L) {
                        MediaStoreTime(
                            dateModifiedMs = if (modSec > 0L) modSec * 1000L else 0L,
                            dateAddedMs = if (addSec > 0L) addSec * 1000L else 0L,
                        )
                    } else null
                } else null
            }
        }.getOrNull()
    }

    private fun resolveFileLastModifiedMs(documentId: String): Long = runCatching {
        if (!documentId.startsWith("primary:", ignoreCase = true)) return@runCatching 0L
        val rel = documentId.substringAfter(':').trimStart('/')
        if (rel.isEmpty()) return@runCatching 0L
        val file = File(Environment.getExternalStorageDirectory(), rel)
        if (file.exists()) file.lastModified().coerceAtLeast(0L) else 0L
    }.getOrDefault(0L)

    private suspend fun importFile(
        f: AudioFile,
        existingId: Long,
        realModifiedMs: Long,
        preservedAddedMs: Long,
    ) {
        val tags = reader.read(f.uri, f.mime, f.name)
        val fallbackTitle = f.name.substringBeforeLast('.')
        val title = tags?.first("TITLE") ?: fallbackTitle
        val artistTag = tags?.first("ARTIST")
        val artistsTag = tags?.all("ARTISTS").orEmpty()
        val album = tags?.first("ALBUM")
        val albumArtist = tags?.first("ALBUMARTIST") ?: tags?.first("ALBUM ARTIST")
        val date = tags?.first("DATE") ?: tags?.first("YEAR") ?: tags?.first("ORIGINALDATE")
        val credits = ArtistSplitter.split(artistsTag, artistTag, title)
        val decade = DecadeRules.evaluate(date, album, title, albumArtist)

        val artKey = (album ?: f.name) + "|" + (albumArtist ?: artistTag ?: "")
        val artPath = reader.saveArt(artKey, tags?.picture)

        val track = TrackEntity(
            id = existingId,
            uri = f.uri.toString(),
            fileName = f.name,
            title = title,
            artistDisplay = artistTag ?: credits.joinToString(", ") { it.name }.ifEmpty { "Artista desconocido" },
            album = album,
            albumArtist = albumArtist,
            date = date,
            year = decade.year,
            decade = decade.decade,
            decadeConfirmed = decade.confirmed,
            decadeReview = decade.reviewReason,
            tagGenres = tags?.all("GENRE").orEmpty().joinToString("\u001F"),
            isrc = tags?.first("ISRC"),
            trackNumber = tags?.first("TRACKNUMBER")?.substringBefore('/')?.trim()?.toIntOrNull(),
            durationMs = tags?.durationMs ?: 0L,
            artPath = artPath,
            size = f.size,
            lastModified = realModifiedMs,
            scannedAt = preservedAddedMs,
        )

        db.withTransaction {
            val id = if (existingId == 0L) dao.insertTrack(track) else {
                dao.updateTrack(track); existingId
            }
            dao.clearTrackArtists(id)
            for (c in credits) {
                val norm = TextNorm.normalize(c.name)
                val artistId = dao.artistIdByNormalized(norm)
                    ?: dao.insertArtist(ArtistEntity(name = c.name, normalized = norm)).takeIf { it > 0 }
                    ?: dao.artistIdByNormalized(norm)
                    ?: continue
                dao.insertTrackArtist(TrackArtistEntity(id, artistId, c.role.name))
            }
        }
    }
}
