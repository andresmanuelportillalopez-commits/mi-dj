package com.midj.app.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.midj.core.TextNorm
import com.midj.core.tags.FlacReader
import com.midj.core.tags.RawTags
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Lee etiquetas de un archivo (solo lectura) y guarda la carátula como miniatura en la caché de la app. */
class TagReader(private val context: Context) {

    private val artDir = File(context.filesDir, "art").apply { mkdirs() }

    fun read(uri: Uri, mime: String?, name: String): RawTags? {
        val isFlac = mime == "audio/flac" || mime == "audio/x-flac" || name.endsWith(".flac", ignoreCase = true)
        if (isFlac) {
            val tags = runCatching {
                context.contentResolver.openInputStream(uri)?.use { FlacReader.read(it) }
            }.getOrNull()
            if (tags != null) return tags
        }
        return readWithRetriever(uri)
    }

    private fun readWithRetriever(uri: Uri): RawTags? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            fun put(m: MutableMap<String, List<String>>, k: String, key: Int) {
                r.extractMetadata(key)?.takeIf { it.isNotBlank() }?.let { m[k] = listOf(it) }
            }
            val m = LinkedHashMap<String, List<String>>()
            put(m, "TITLE", MediaMetadataRetriever.METADATA_KEY_TITLE)
            put(m, "ARTIST", MediaMetadataRetriever.METADATA_KEY_ARTIST)
            put(m, "ALBUM", MediaMetadataRetriever.METADATA_KEY_ALBUM)
            put(m, "ALBUMARTIST", MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            put(m, "GENRE", MediaMetadataRetriever.METADATA_KEY_GENRE)
            put(m, "TRACKNUMBER", MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            put(m, "DATE", MediaMetadataRetriever.METADATA_KEY_YEAR)
            if (m["DATE"] == null) put(m, "DATE", MediaMetadataRetriever.METADATA_KEY_DATE)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            RawTags(m, dur, r.embeddedPicture)
        } finally {
            r.release()
        }
    }.getOrNull()

    /**
     * Guarda una miniatura de la carátula (máx. ~600 px) una sola vez por álbum.
     * Devuelve la ruta del archivo en la caché de la app, o null.
     */
    fun saveArt(albumKey: String, picture: ByteArray?): String? {
        val file = File(artDir, md5(TextNorm.normalize(albumKey)) + ".jpg")
        if (file.exists() && file.length() > 0) return file.absolutePath
        if (picture == null) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(picture, 0, picture.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 600 && bounds.outHeight / (sample * 2) >= 600) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(picture, 0, picture.size,
                BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            bmp.recycle()
            file.absolutePath
        }.getOrNull()
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
