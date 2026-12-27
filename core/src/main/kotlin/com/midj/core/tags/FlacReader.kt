package com.midj.core.tags

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

/** Etiquetas leídas de un archivo. Las claves de Vorbis comments se guardan en MAYÚSCULAS. */
class RawTags(
    val fields: Map<String, List<String>>,
    val durationMs: Long,
    val picture: ByteArray?,
) {
    fun first(key: String): String? = fields[key]?.firstOrNull { it.isNotBlank() }?.trim()
    fun all(key: String): List<String> = fields[key].orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
}

/**
 * Lector mínimo de metadatos FLAC (STREAMINFO, VORBIS_COMMENT, PICTURE).
 * Solo LEE el flujo; nunca escribe. Se detiene al terminar los bloques de metadatos
 * (no lee el audio), así que es rápido incluso con archivos grandes.
 */
object FlacReader {

    private const val MAX_PICTURE = 16 * 1024 * 1024

    fun read(input: InputStream): RawTags? {
        val inp = DataInputStream(input.buffered(64 * 1024))
        val magic = ByteArray(4)
        inp.readFully(magic)
        // Algunos FLAC traen una cabecera ID3v2 delante: se salta.
        if (magic[0] == 'I'.code.toByte() && magic[1] == 'D'.code.toByte() && magic[2] == '3'.code.toByte()) {
            val rest = ByteArray(6)
            inp.readFully(rest)
            val size = ((rest[2].toInt() and 0x7F) shl 21) or ((rest[3].toInt() and 0x7F) shl 14) or
                ((rest[4].toInt() and 0x7F) shl 7) or (rest[5].toInt() and 0x7F)
            skipFully(inp, size.toLong())
            inp.readFully(magic)
        }
        if (String(magic, Charsets.US_ASCII) != "fLaC") return null

        val fields = LinkedHashMap<String, MutableList<String>>()
        var durationMs = 0L
        var picture: ByteArray? = null
        var pictureIsFront = false

        while (true) {
            val header = inp.readUnsignedByte()
            val last = header and 0x80 != 0
            val type = header and 0x7F
            val length = (inp.readUnsignedByte() shl 16) or (inp.readUnsignedByte() shl 8) or inp.readUnsignedByte()
            when (type) {
                0 -> { // STREAMINFO
                    val b = ByteArray(length)
                    inp.readFully(b)
                    if (length >= 18) {
                        val sampleRate = ((b[10].toInt() and 0xFF) shl 12) or ((b[11].toInt() and 0xFF) shl 4) or
                            ((b[12].toInt() and 0xF0) ushr 4)
                        val totalSamples = ((b[13].toLong() and 0x0F) shl 32) or ((b[14].toLong() and 0xFF) shl 24) or
                            ((b[15].toLong() and 0xFF) shl 16) or ((b[16].toLong() and 0xFF) shl 8) or (b[17].toLong() and 0xFF)
                        if (sampleRate > 0) durationMs = totalSamples * 1000 / sampleRate
                    }
                }
                4 -> { // VORBIS_COMMENT (little-endian)
                    val b = ByteArray(length)
                    inp.readFully(b)
                    parseVorbis(b, fields)
                }
                6 -> { // PICTURE (big-endian)
                    if (length > MAX_PICTURE || (picture != null && pictureIsFront)) {
                        skipFully(inp, length.toLong())
                    } else {
                        val b = ByteArray(length)
                        inp.readFully(b)
                        parsePicture(b)?.let { (picType, data) ->
                            val front = picType == 3
                            if (picture == null || (front && !pictureIsFront)) {
                                picture = data
                                pictureIsFront = front
                            }
                        }
                    }
                }
                else -> skipFully(inp, length.toLong())
            }
            if (last) break
        }
        return RawTags(fields, durationMs, picture)
    }

    private fun parseVorbis(b: ByteArray, out: MutableMap<String, MutableList<String>>) {
        var p = 0
        fun le32(): Int {
            if (p + 4 > b.size) throw EOFException()
            val v = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or
                ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)
            p += 4
            return v
        }
        try {
            val vendorLen = le32()
            p += vendorLen
            val count = le32()
            repeat(count) {
                val len = le32()
                if (len < 0 || p + len > b.size) return
                val s = String(b, p, len, Charsets.UTF_8)
                p += len
                val eq = s.indexOf('=')
                if (eq > 0) {
                    val key = s.substring(0, eq).uppercase()
                    out.getOrPut(key) { mutableListOf() }.add(s.substring(eq + 1))
                }
            }
        } catch (_: EOFException) {
            // Bloque truncado: se conserva lo leído.
        }
    }

    private fun parsePicture(b: ByteArray): Pair<Int, ByteArray>? {
        var p = 0
        fun be32(): Int {
            if (p + 4 > b.size) throw EOFException()
            val v = ((b[p].toInt() and 0xFF) shl 24) or ((b[p + 1].toInt() and 0xFF) shl 16) or
                ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
            p += 4
            return v
        }
        return try {
            val type = be32()
            val mimeLen = be32(); p += mimeLen
            val descLen = be32(); p += descLen
            p += 16 // ancho, alto, profundidad, colores
            val dataLen = be32()
            if (dataLen <= 0 || p + dataLen > b.size) null else type to b.copyOfRange(p, p + dataLen)
        } catch (_: EOFException) {
            null
        }
    }

    private fun skipFully(inp: DataInputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = inp.skip(left)
            if (s <= 0) {
                if (inp.read() == -1) throw EOFException()
                left--
            } else left -= s
        }
    }
}
