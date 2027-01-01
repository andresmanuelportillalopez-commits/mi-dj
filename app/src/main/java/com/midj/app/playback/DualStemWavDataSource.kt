package com.midj.app.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * DataSource virtual de Media3 que lee `instrumental.wav` y `vocals.wav` desde
 * `cacheDir/karaoke_stems/<songId>/` (solo lectura) y los entrega como un único flujo WAV
 * PCM 16-bit de **4 canales intercalados** (`[InstL, InstR, VocL, VocR]`):
 *  - Sincronía 100 % bloqueada a nivel de muestra (0 ms de deriva incluso tras seeks o Bluetooth).
 *  - Soporte completo de `seek` aleatorio (`dataSpec.position`).
 *  - [KaraokeStemMixAudioProcessor] mezcla estos 4 canales a estéreo 2 canales en vivo según `vocalGain`.
 */
@OptIn(UnstableApi::class)
class DualStemWavDataSource(private val context: Context) : BaseDataSource(/* isNetwork = */ false) {

    companion object {
        const val SCHEME = "pulsar-stem"
        private const val WAV_HEADER_SIZE = 44
        private const val STEM_FRAME_BYTES = 4  // 2ch * 16-bit
        private const val VIRTUAL_FRAME_BYTES = 8 // 4ch * 16-bit

        fun buildUri(songId: Long): Uri = Uri.parse("$SCHEME://$songId")

        fun parseSongId(uri: Uri?): Long? {
            if (uri == null || uri.scheme != SCHEME) return null
            return uri.host?.toLongOrNull() ?: uri.pathSegments.firstOrNull()?.toLongOrNull()
        }
    }

    private var currentUri: Uri? = null
    private var instFile: RandomAccessFile? = null
    private var vocFile: RandomAccessFile? = null
    private var instDataOffset: Long = WAV_HEADER_SIZE.toLong()
    private var vocDataOffset: Long = WAV_HEADER_SIZE.toLong()
    private var virtualHeader: ByteArray = ByteArray(WAV_HEADER_SIZE)
    private var totalVirtualBytes: Long = 0L
    private var virtualPos: Long = 0L
    private var bytesRemaining: Long = 0L
    private var opened: Boolean = false

    // Búferes temporales reutilizados en el hilo loader de ExoPlayer
    private var scratchInst = ByteArray(8192)
    private var scratchVoc = ByteArray(8192)

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val songId = parseSongId(dataSpec.uri)
            ?: throw IOException("URI de stem inválida: ${dataSpec.uri}")

        val dir = File(File(context.cacheDir, "karaoke_stems"), songId.toString())
        val fInst = File(dir, "instrumental.wav")
        val fVoc = File(dir, "vocals.wav")
        if (!fInst.isFile || !fVoc.isFile) {
            throw IOException("Faltan pistas separadas en caché para canción $songId")
        }

        val rafInst = RandomAccessFile(fInst, "r")
        val rafVoc = try {
            RandomAccessFile(fVoc, "r")
        } catch (t: Throwable) {
            runCatching { rafInst.close() }
            throw t
        }

        try {
            val instInfo = parseWavChunk(rafInst)
            val vocInfo = parseWavChunk(rafVoc)
            instDataOffset = instInfo.dataOffset
            vocDataOffset = vocInfo.dataOffset
            val frames = minOf(instInfo.dataBytes / STEM_FRAME_BYTES, vocInfo.dataBytes / STEM_FRAME_BYTES)
            if (frames <= 0L) throw IOException("Archivos WAV de stems vacíos")

            val virtualDataBytes = frames * VIRTUAL_FRAME_BYTES
            virtualHeader = buildVirtual4ChWavHeader(
                sampleRate = instInfo.sampleRate,
                dataBytes = virtualDataBytes,
            )
            totalVirtualBytes = WAV_HEADER_SIZE.toLong() + virtualDataBytes

            val pos = dataSpec.position
            if (pos < 0L || pos > totalVirtualBytes) {
                throw EOFException("Posición fuera de rango: $pos / $totalVirtualBytes")
            }

            currentUri = dataSpec.uri
            instFile = rafInst
            vocFile = rafVoc
            virtualPos = pos
            val avail = totalVirtualBytes - pos
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                minOf(avail, dataSpec.length)
            } else {
                avail
            }
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        } catch (t: Throwable) {
            runCatching { rafInst.close() }
            runCatching { rafVoc.close() }
            throw t
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining <= 0L) return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        var written = 0

        // 1. Servir cabecera WAV virtual de 4 canales si virtualPos < 44
        if (virtualPos < WAV_HEADER_SIZE) {
            val headerAvail = (WAV_HEADER_SIZE - virtualPos.toInt()).coerceAtMost(toRead)
            System.arraycopy(virtualHeader, virtualPos.toInt(), buffer, offset, headerAvail)
            virtualPos += headerAvail
            bytesRemaining -= headerAvail
            written += headerAvail
            if (written == toRead || bytesRemaining <= 0L) {
                bytesTransferred(written)
                return written
            }
        }

        // 2. Servir datos PCM intercalando [InstL, InstR, VocL, VocR] por frame exacto
        val rafInst = instFile ?: return if (written > 0) written else C.RESULT_END_OF_INPUT
        val rafVoc = vocFile ?: return if (written > 0) written else C.RESULT_END_OF_INPUT

        val pcmOffset = virtualPos - WAV_HEADER_SIZE
        val alignedFrameIdx = pcmOffset / VIRTUAL_FRAME_BYTES
        val byteInFrame = (pcmOffset % VIRTUAL_FRAME_BYTES).toInt()
        val remainingOut = toRead - written

        val framesNeeded = ((byteInFrame + remainingOut + VIRTUAL_FRAME_BYTES - 1) / VIRTUAL_FRAME_BYTES)
            .coerceAtLeast(1)
        val stemBytesNeeded = framesNeeded * STEM_FRAME_BYTES

        if (scratchInst.size < stemBytesNeeded) {
            scratchInst = ByteArray(stemBytesNeeded)
            scratchVoc = ByteArray(stemBytesNeeded)
        }

        val stemSeekPos = alignedFrameIdx * STEM_FRAME_BYTES
        rafInst.seek(instDataOffset + stemSeekPos)
        rafVoc.seek(vocDataOffset + stemSeekPos)

        val readInst = readFullyOrEof(rafInst, scratchInst, stemBytesNeeded)
        val readVoc = readFullyOrEof(rafVoc, scratchVoc, stemBytesNeeded)
        val validFrames = minOf(readInst, readVoc) / STEM_FRAME_BYTES
        if (validFrames <= 0) {
            if (written > 0) {
                bytesTransferred(written)
                return written
            }
            return C.RESULT_END_OF_INPUT
        }

        var outCursor = offset + written
        var leftToCopy = remainingOut
        var f = 0
        var inFramePos = byteInFrame

        while (f < validFrames && leftToCopy > 0) {
            val baseStem = f * STEM_FRAME_BYTES
            // Bytes 0..3: InstL (2B) + InstR (2B); Bytes 4..7: VocL (2B) + VocR (2B)
            while (inFramePos < VIRTUAL_FRAME_BYTES && leftToCopy > 0) {
                buffer[outCursor++] = if (inFramePos < STEM_FRAME_BYTES) {
                    scratchInst[baseStem + inFramePos]
                } else {
                    scratchVoc[baseStem + (inFramePos - STEM_FRAME_BYTES)]
                }
                inFramePos++
                leftToCopy--
                written++
                virtualPos++
                bytesRemaining--
            }
            inFramePos = 0
            f++
        }

        bytesTransferred(written)
        return written
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        runCatching { instFile?.close() }
        runCatching { vocFile?.close() }
        instFile = null
        vocFile = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun readFullyOrEof(raf: RandomAccessFile, dest: ByteArray, length: Int): Int {
        var total = 0
        while (total < length) {
            val r = raf.read(dest, total, length - total)
            if (r <= 0) break
            total += r
        }
        return total
    }

    private data class WavInfo(val sampleRate: Int, val dataOffset: Long, val dataBytes: Long)

    private fun parseWavChunk(raf: RandomAccessFile): WavInfo {
        raf.seek(0L)
        val hdr = ByteArray(12)
        raf.readFully(hdr)
        var sampleRate = 44_100
        var pos = 12L
        val fileLen = raf.length()
        val chunkHdr = ByteArray(8)
        while (pos + 8L <= fileLen) {
            raf.seek(pos)
            raf.readFully(chunkHdr)
            val id = String(chunkHdr, 0, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(chunkHdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            if (id == "fmt " && size >= 16L) {
                val fmt = ByteArray(16)
                raf.readFully(fmt)
                sampleRate = ByteBuffer.wrap(fmt, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceAtLeast(8000)
            } else if (id == "data") {
                val dataStart = pos + 8L
                val clamped = minOf(size, (fileLen - dataStart).coerceAtLeast(0L))
                return WavInfo(sampleRate, dataStart, clamped)
            }
            pos += 8L + size + (size and 1L)
        }
        return WavInfo(sampleRate, WAV_HEADER_SIZE.toLong(), (fileLen - WAV_HEADER_SIZE).coerceAtLeast(0L))
    }

    private fun buildVirtual4ChWavHeader(sampleRate: Int, dataBytes: Long): ByteArray {
        val clampedData = dataBytes.coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()
        val byteRate = sampleRate * VIRTUAL_FRAME_BYTES
        return ByteBuffer.allocate(WAV_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + clampedData)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(4) // 4 canales virtuales: InstL, InstR, VocL, VocR
            putInt(sampleRate)
            putInt(byteRate)
            putShort(VIRTUAL_FRAME_BYTES.toShort())
            putShort(16) // 16-bit
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(clampedData)
        }.array()
    }
}

/**
 * Fábrica compuesta de `DataSource` para `PlaybackService`:
 *  - Si el URI usa `pulsar-stem://<songId>`, abre [DualStemWavDataSource].
 *  - Para todos los demás archivos (`content://`, `file://`), delega en `DefaultDataSource` sin sobrecarga.
 */
@OptIn(UnstableApi::class)
class DualStemDataSourceFactory(private val context: Context) : DataSource.Factory {
    private val defaultFactory = DefaultDataSource.Factory(context)

    override fun createDataSource(): DataSource = RoutingDataSource(
        context = context,
        fallback = defaultFactory.createDataSource(),
    )

    private class RoutingDataSource(
        private val context: Context,
        private val fallback: DataSource,
    ) : BaseDataSource(/* isNetwork = */ false) {
        private var delegate: DataSource? = null

        override fun open(dataSpec: DataSpec): Long {
            val target = if (dataSpec.uri.scheme == DualStemWavDataSource.SCHEME) {
                DualStemWavDataSource(context)
            } else {
                fallback
            }
            delegate = target
            return target.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            delegate?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

        override fun getUri(): Uri? = delegate?.uri

        override fun close() {
            runCatching { delegate?.close() }
            delegate = null
        }
    }
}
