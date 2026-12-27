package com.midj.core.tags

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Construye un FLAC sintético (solo metadatos) y comprueba la lectura de etiquetas multivalor. */
class FlacReaderTest {

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun be32(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun header(last: Boolean, type: Int, len: Int) =
        byteArrayOf(((if (last) 0x80 else 0) or type).toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte())

    private fun build(comments: List<String>, picture: ByteArray?): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        // STREAMINFO: 44100 Hz, 441000 muestras = 10 s
        val si = ByteArray(34)
        val sr = 44100
        si[10] = (sr shr 12).toByte(); si[11] = (sr shr 4).toByte(); si[12] = ((sr and 0x0F) shl 4).toByte()
        val total = 441000L
        si[13] = ((total shr 32) and 0x0F).toByte(); si[14] = (total shr 24).toByte()
        si[15] = (total shr 16).toByte(); si[16] = (total shr 8).toByte(); si[17] = total.toByte()
        out.write(header(false, 0, si.size)); out.write(si)
        // VORBIS_COMMENT
        val vc = ByteArrayOutputStream()
        val vendor = "test".toByteArray()
        vc.write(le32(vendor.size)); vc.write(vendor); vc.write(le32(comments.size))
        comments.forEach { val b = it.toByteArray(Charsets.UTF_8); vc.write(le32(b.size)); vc.write(b) }
        val vcb = vc.toByteArray()
        out.write(header(picture == null, 4, vcb.size)); out.write(vcb)
        if (picture != null) {
            val pic = ByteArrayOutputStream()
            val mime = "image/jpeg".toByteArray()
            pic.write(be32(3)); pic.write(be32(mime.size)); pic.write(mime); pic.write(be32(0))
            repeat(4) { pic.write(be32(0)) }
            pic.write(be32(picture.size)); pic.write(picture)
            val pb = pic.toByteArray()
            out.write(header(true, 6, pb.size)); out.write(pb)
        }
        out.write(byteArrayOf(0xFF.toByte(), 0xF8.toByte())) // inicio de audio (no se debe leer)
        return out.toByteArray()
    }

    @Test fun leeEtiquetasMultivalor() {
        val data = build(
            listOf("TITLE=Vivir mi vida", "ARTIST=Marc Anthony", "ARTISTS=Marc Anthony",
                "artists=Otro Artista", "GENRE=Salsa", "GENRE=Latin", "ISRC=USSD11300287", "DATE=2013"),
            byteArrayOf(1, 2, 3),
        )
        val t = FlacReader.read(ByteArrayInputStream(data))!!
        assertEquals("Vivir mi vida", t.first("TITLE"))
        assertEquals(listOf("Marc Anthony", "Otro Artista"), t.all("ARTISTS"))
        assertEquals(listOf("Salsa", "Latin"), t.all("GENRE"))
        assertEquals("USSD11300287", t.first("ISRC"))
        assertEquals(10_000L, t.durationMs)
        assertArrayEquals(byteArrayOf(1, 2, 3), t.picture)
    }

    @Test fun noEsFlac() {
        assertNull(FlacReader.read(ByteArrayInputStream("OggS0000000000".toByteArray())))
    }
}
