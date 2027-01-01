package com.midj.app.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.midj.core.audio.HarmonicVocalComparator
import com.midj.core.audio.SongAudioAnalyzer
import com.midj.core.audio.SongAudioFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/** Instantánea pública del análisis DSP en vivo de la canción actual. */
data class SongAudioSnapshot(
    val timestampMs: Long = 0L,
    val chroma12: FloatArray = FloatArray(12),
    val vocalActivity: Float = 0f,
    val dominantPitchClasses: List<Int> = emptyList(),
    val isActive: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SongAudioSnapshot) return false
        return timestampMs == other.timestampMs &&
            vocalActivity == other.vocalActivity &&
            dominantPitchClasses == other.dominantPitchClasses &&
            isActive == other.isActive &&
            chroma12.contentEquals(other.chroma12)
    }

    override fun hashCode(): Int {
        var r = timestampMs.hashCode()
        r = 31 * r + chroma12.contentHashCode()
        r = 31 * r + vocalActivity.hashCode()
        r = 31 * r + dominantPitchClasses.hashCode()
        r = 31 * r + isActive.hashCode()
        return r
    }
}

/**
 * Puente DSP ultraligero en la cadena de ExoPlayer (Pulsar v1.4):
 *  - 100 % pass-through transparente: jamás altera el PCM reproducido ni bloquea el hilo de audio.
 *  - Cuando `isTapEnabled == false` (reproducción normal fuera de Letras/Estudio), consume **0 % CPU**
 *    adicional: solo reenvía el `ByteBuffer` tal cual.
 *  - Cuando `isTapEnabled == true`, extrae el canal central `Mid = (L + R) / 2` hacia un búfer
 *    circular *lock-free* (single-producer / single-consumer con `AtomicInteger`) y ejecuta toda
 *    la matemática de [SongAudioAnalyzer] (pasabanda vocal, VAD y cromagrama Goertzel) en
 *    `Dispatchers.Default`.
 */
@OptIn(UnstableApi::class)
class PulsarAudioTapProcessor(private val context: Context) : BaseAudioProcessor() {

    companion object {
        // Potencia de 2 para enmascarado rápido sin módulo (~340 ms a 48 kHz)
        private const val RING_CAPACITY = 16_384
        private const val RING_MASK = RING_CAPACITY - 1
        private const val DRAIN_CHUNK_SIZE = 2048
        private const val WORKER_POLL_MS = 16L
    }

    // Búfer circular SPSC lock-free (productor: hilo audio ExoPlayer, consumidor: Dispatchers.Default)
    private val ring = FloatArray(RING_CAPACITY)
    private val writeIndex = AtomicInteger(0)
    private val readIndex = AtomicInteger(0)

    @Volatile
    private var tapEnabled: Boolean = false

    @Volatile
    private var activeSampleRate: Int = 48_000

    @Volatile
    private var resetRequested: Boolean = false

    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var workerJob: Job? = null
    private val analyzer = SongAudioAnalyzer()

    private val _snapshot = MutableStateFlow(SongAudioSnapshot())
    val snapshot: StateFlow<SongAudioSnapshot> = _snapshot

    private val _frames = MutableSharedFlow<SongAudioFrame>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val frames: SharedFlow<SongAudioFrame> = _frames

    val isTapEnabled: Boolean
        get() = tapEnabled

    /**
     * Activa o desactiva la captura de audio. Debe encenderse únicamente mientras `LyricsScreen`
     * o `KaraokeStudio` esté visible para garantizar 0 % de CPU en segundo plano.
     */
    @Synchronized
    fun setTapEnabled(enabled: Boolean) {
        if (tapEnabled == enabled) return
        tapEnabled = enabled
        if (enabled) {
            clearRing()
            startWorkerLocked()
        } else {
            workerJob?.cancel()
            workerJob = null
            clearRing()
            _snapshot.value = SongAudioSnapshot(isActive = false)
        }
    }

    /**
     * Detecta si la salida de audio activa es Bluetooth A2DP / BLE Audio para aplicar la compensación
     * de latencia Bluetooth configurada en Ajustes (o `40 ms` para cable/altavoz).
     */
    fun isBluetoothOutputConnected(): Boolean {
        val am = runCatching { context.getSystemService(AudioManager::class.java) }.getOrNull() ?: return false
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return false
        return outputs.any { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && (
                    device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                    )) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    device.type == AudioDeviceInfo.TYPE_BLE_BROADCAST)
        }
    }

    /** Devuelve la latencia compensada efectiva (ms) según el dispositivo de salida actual. */
    fun resolveLatencyMs(configuredBluetoothLatencyMs: Int): Long {
        return if (isBluetoothOutputConnected()) {
            configuredBluetoothLatencyMs.coerceIn(0, 350).toLong()
        } else {
            HarmonicVocalComparator.DEFAULT_WIRED_LATENCY_MS
        }
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_24BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_32BIT
        if (!supported || inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioFormat.NOT_SET
        }
        activeSampleRate = inputAudioFormat.sampleRate
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        // Si Karaoke/Letras NO está abierto: pass-through puro, 0 % CPU extra
        if (tapEnabled) {
            pushCenterChannelNonBlocking(
                buf = inputBuffer,
                channels = inputAudioFormat.channelCount.coerceAtLeast(1),
                encoding = inputAudioFormat.encoding,
            )
        }

        // Pass-through exacto sin alterar el audio PCM
        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush() {
        clearRing()
    }

    override fun onReset() {
        clearRing()
    }

    private fun clearRing() {
        readIndex.set(0)
        writeIndex.set(0)
        resetRequested = true
    }

    /**
     * Extrae el canal central `Mid = (L + R) / 2` mediante lecturas indexadas sin modificar
     * `position`/`limit` del `ByteBuffer`, y lo escribe en el búfer circular lock-free.
     */
    private fun pushCenterChannelNonBlocking(buf: ByteBuffer, channels: Int, encoding: Int) {
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
            else -> return
        }
        val startPos = buf.position()
        val limit = buf.limit()
        val frameBytes = channels * bytesPerSample
        val frameCount = (limit - startPos) / frameBytes
        if (frameCount <= 0) return

        var w = writeIndex.get()
        val r = readIndex.get()
        val freeSlots = (RING_CAPACITY - 1) - (w - r)
        if (freeSlots <= 0) {
            // El consumidor va retrasado: jamás bloquear el hilo de audio; descartar silenciosamente.
            return
        }

        val toWrite = frameCount.coerceAtMost(freeSlots)
        val midChannels = channels.coerceAtMost(2)
        val invChannels = 1f / midChannels

        for (i in 0 until toWrite) {
            val base = startPos + i * frameBytes
            var sum = 0f
            for (ch in 0 until midChannels) {
                val off = base + ch * bytesPerSample
                sum += when (encoding) {
                    C.ENCODING_PCM_16BIT -> buf.getShort(off).toFloat() / 32768f
                    C.ENCODING_PCM_FLOAT -> buf.getFloat(off).coerceIn(-1f, 1f)
                    C.ENCODING_PCM_24BIT -> {
                        val b0 = buf.get(off).toInt() and 0xFF
                        val b1 = buf.get(off + 1).toInt() and 0xFF
                        val b2 = buf.get(off + 2).toInt()
                        ((b2 shl 16) or (b1 shl 8) or b0).toFloat() / 8388608f
                    }
                    C.ENCODING_PCM_32BIT -> (buf.getInt(off).toDouble() / 2147483648.0).toFloat()
                    else -> 0f
                }
            }
            ring[w and RING_MASK] = sum * invChannels
            w++
        }
        writeIndex.lazySet(w)
    }

    private fun startWorkerLocked() {
        workerJob?.cancel()
        workerJob = workerScope.launch {
            analyzer.reset()
            resetRequested = false
            val drainBuf = FloatArray(DRAIN_CHUNK_SIZE)
            var lastSampleRate = activeSampleRate
            while (isActive && tapEnabled) {
                val sr = activeSampleRate
                if (sr != lastSampleRate || resetRequested) {
                    analyzer.reset()
                    resetRequested = false
                    lastSampleRate = sr
                }

                val drained = drainRing(drainBuf)
                if (drained > 0) {
                    val nowMs = SystemClock.uptimeMillis()
                    val frames = analyzer.feed(
                        monoSamples = drainBuf,
                        inputSampleRate = sr,
                        timestampMs = nowMs,
                        count = drained,
                    )
                    if (frames.isNotEmpty()) {
                        for (f in frames) {
                            _frames.tryEmit(f)
                        }
                        val latest = frames.last()
                        _snapshot.value = SongAudioSnapshot(
                            timestampMs = latest.timestampMs,
                            chroma12 = latest.chroma12,
                            vocalActivity = latest.vocalActivity,
                            dominantPitchClasses = latest.dominantPitchClasses,
                            isActive = true,
                        )
                    }
                } else {
                    delay(WORKER_POLL_MS)
                }
            }
        }
    }

    private fun drainRing(dest: FloatArray): Int {
        var r = readIndex.get()
        val w = writeIndex.get()
        val available = w - r
        if (available <= 0) return 0
        // Si hubo desborde, saltar al bloque más reciente
        if (available > RING_CAPACITY - 1) {
            r = w - (RING_CAPACITY - 1)
        }
        val toRead = (w - r).coerceAtMost(dest.size)
        for (i in 0 until toRead) {
            dest[i] = ring[r and RING_MASK]
            r++
        }
        readIndex.lazySet(r)
        return toRead
    }
}
