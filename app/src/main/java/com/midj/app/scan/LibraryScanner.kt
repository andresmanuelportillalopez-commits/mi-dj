package com.midj.app.scan

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import com.midj.app.data.AppDatabase
import com.midj.app.data.ArtistEntity
import com.midj.app.data.TrackArtistEntity
import com.midj.app.data.TrackEntity
import com.midj.core.ArtistSplitter
import com.midj.core.DecadeRules
import com.midj.core.TextNorm

data class AudioFile(val uri: Uri, val name: String, val mime: String?, val size: Long, val lastModified: Long)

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
     */
    suspend fun scan(treeUri: Uri, onProgress: suspend (Int, Int) -> Unit): Pair<Int, Int> {
        val files = listAudio(treeUri)
        val existing = dao.stamps().associateBy { it.uri }
        val seen = HashSet<String>()
        var changed = 0
        onProgress(0, files.size)

        files.forEachIndexed { i, f ->
            val key = f.uri.toString()
            seen += key
            val prev = existing[key]
            if (prev == null || prev.size != f.size || prev.lastModified != f.lastModified) {
                val ok = runCatching { importFile(f, prev?.id ?: 0L) }.isSuccess
                if (ok) changed++
            }
            if (i % 10 == 0 || i == files.size - 1) onProgress(i + 1, files.size)
        }

        val missing = existing.values.filter { it.uri !in seen }.map { it.id }
        if (missing.isNotEmpty()) {
            db.withTransaction {
                missing.chunked(500).forEach { chunk ->
                    dao.clearTrackArtistsFor(chunk)
                    dao.deleteTracks(chunk)
                }
                dao.deleteOrphanArtists()
            }
        }
        return changed to missing.size
    }

    private suspend fun importFile(f: AudioFile, existingId: Long) {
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
            lastModified = f.lastModified,
            scannedAt = System.currentTimeMillis(),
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
