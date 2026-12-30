package com.midj.app.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * AudioProcessor ligero de Media3 para el visualizador clásico de barras en tiempo real (v1.1):
 *  - Pass-through 100 % transparente: nunca altera el flujo de audio PCM.
 *  - Sin permiso RECORD_AUDIO y totalmente compatible con altavoz, cable y audífonos Bluetooth.
 *  - FFT radix-2 de 256 muestras en arreglos pre-alocados (cero GC en el hilo de audio) agrupada
 *    en 24 barras logarítmicas suavizadas (~30 fps).
 */
@OptIn(UnstableApi::class)
class VisualizerAudioProcessor : BaseAudioProcessor() {

    companion object {
        const val BAR_COUNT = 24
        private const val FFT_SIZE = 256
        private const val MIN_EMIT_INTERVAL_MS = 32L
    }

    @Volatile
    var enabled: Boolean = true
        set(value) {
            field = value
            if (!value) {
                smoothed.fill(0f)
                _bars.value = FloatArray(BAR_COUNT)
            }
        }

    private val _bars = MutableStateFlow(FloatArray(BAR_COUNT))
    val bars: StateFlow<FloatArray> = _bars

    // Buffers pre-alocados para cero asignaciones por frame en el hilo de audio.
    private val real = FloatArray(FFT_SIZE)
    private val imag = FloatArray(FFT_SIZE)
    private val window = FloatArray(FFT_SIZE) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (FFT_SIZE - 1))).toFloat()
    }
    private val smoothed = FloatArray(BAR_COUNT)
    private var lastEmitMs = 0L

    // Rangos logarítmicos de bins FFT (1..127) → 24 barras
    private val binBounds: IntArray = IntArray(BAR_COUNT + 1) { idx ->
        val ratio = idx.toDouble() / BAR_COUNT
        val bin = (1.0 * Math.pow(127.0, ratio)).toInt().coerceIn(1, FFT_SIZE / 2)
        bin
    }.apply {
        this[0] = 1
        for (i in 1..BAR_COUNT) {
            if (this[i] <= this[i - 1]) this[i] = (this[i - 1] + 1).coerceAtMost(FFT_SIZE / 2)
        }
        this[BAR_COUNT] = FFT_SIZE / 2
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_24BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_32BIT
        return if (supported) inputAudioFormat else AudioFormat.NOT_SET
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        if (enabled) {
            val now = SystemClock.uptimeMillis()
            if (now - lastEmitMs >= MIN_EMIT_INTERVAL_MS) {
                lastEmitMs = now
                analyzePcm(
                    buf = inputBuffer,
                    channels = inputAudioFormat.channelCount.coerceAtLeast(1),
                    encoding = inputAudioFormat.encoding,
                )
            }
        }

        // Pass-through exacto sin modificar ningún sample.
        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush() {
        smoothed.fill(0f)
        _bars.value = FloatArray(BAR_COUNT)
    }

    override fun onReset() {
        smoothed.fill(0f)
        _bars.value = FloatArray(BAR_COUNT)
    }

    private fun analyzePcm(buf: ByteBuffer, channels: Int, encoding: Int) {
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_32BIT -> 4
            else -> return
        }
        val startPos = buf.position()
        val limit = buf.limit()
        val frameBytes = channels * bytesPerSample
        val availableFrames = (limit - startPos) / frameBytes
        if (availableFrames < 32) return

        val count = availableFrames.coerceAtMost(FFT_SIZE)
        for (i in 0 until FFT_SIZE) {
            if (i < count) {
                var sum = 0f
                val base = startPos + i * frameBytes
                for (ch in 0 until channels) {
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
                real[i] = (sum / channels) * window[i]
            } else {
                real[i] = 0f
            }
            imag[i] = 0f
        }

        fftRadix2(real, imag)

        val next = FloatArray(BAR_COUNT)
        for (b in 0 until BAR_COUNT) {
            val lo = binBounds[b].coerceIn(1, FFT_SIZE / 2 - 1)
            val hi = binBounds[b + 1].coerceIn(lo + 1, FFT_SIZE / 2)
            var peak = 0f
            for (k in lo until hi) {
                val mag = sqrt(real[k] * real[k] + imag[k] * imag[k])
                if (mag > peak) peak = mag
            }
            // Compresión logarítmica para respuesta visual musical en graves y agudos
            val normalized = (ln(1.0 + peak * 6.5) / ln(1.0 + 38.0)).toFloat().coerceIn(0f, 1f)
            // Ataque rápido, caída suave clásica
            val prev = smoothed[b]
            val value = if (normalized > prev) prev + (normalized - prev) * 0.65f
            else (prev * 0.78f).coerceAtLeast(normalized)
            smoothed[b] = value
            next[b] = value
        }
        _bars.value = next
    }

    /** FFT iterativa radix-2 in-place de 256 puntos. */
    private fun fftRadix2(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = (-2.0 * PI / len)
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
