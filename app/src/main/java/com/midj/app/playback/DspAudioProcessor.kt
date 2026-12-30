package com.midj.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.midj.core.audio.DspConfig
import com.midj.core.audio.SoftwareDspEngine
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * AudioProcessor DSP por software en 32-bit Float (v1.1.1):
 *  - Reemplaza completamente a `DynamicsProcessing` para evitar el chirrido del HAL de MediaTek.
 *  - Procesa Biquad IIR (Low-Shelf 100 Hz, High-Shelf 8 kHz, 15 bandas Peaking 25 Hz..16 kHz,
 *    Preamp lineal y Limitador suave tanh) por canal L/R independiente.
 *  - Soporta PCM 16-bit, Float 32-bit, PCM 24-bit y PCM 32-bit (ideal para FLAC Hi-Res).
 *  - Se coloca ANTES de `VisualizerAudioProcessor` para que el visualizador reaccione al audio ecualizado.
 */
@OptIn(UnstableApi::class)
class DspAudioProcessor : BaseAudioProcessor() {

    private val engine = SoftwareDspEngine()

    fun updateConfig(config: DspConfig) {
        engine.updateConfig(config)
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val supported = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_24BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_32BIT
        if (!supported || inputAudioFormat.channelCount <= 0 || inputAudioFormat.sampleRate <= 0) {
            return AudioFormat.NOT_SET
        }
        engine.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val activePlan = engine.plan
        val out = replaceOutputBuffer(remaining)

        // Bypass real: copia directa sin modificar ni una sola muestra
        if (activePlan.isBypass) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> {
                val samples = remaining / 2
                var ch = 0
                for (i in 0 until samples) {
                    val sample = inputBuffer.short.toFloat() / 32768f
                    val processed = engine.processSample(ch, sample, activePlan)
                    val q = (processed * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                    out.putShort(q)
                    ch++
                    if (ch == channels) ch = 0
                }
            }
            C.ENCODING_PCM_FLOAT -> {
                val samples = remaining / 4
                var ch = 0
                for (i in 0 until samples) {
                    val sample = inputBuffer.float
                    val processed = engine.processSample(ch, sample, activePlan)
                    out.putFloat(processed.coerceIn(-1.0f, 1.0f))
                    ch++
                    if (ch == channels) ch = 0
                }
            }
            C.ENCODING_PCM_24BIT -> {
                val samples = remaining / 3
                var ch = 0
                for (i in 0 until samples) {
                    val b0 = inputBuffer.get().toInt() and 0xFF
                    val b1 = inputBuffer.get().toInt() and 0xFF
                    val b2 = inputBuffer.get().toInt() // signed extiende el signo de 24-bit
                    val s24 = (b2 shl 16) or (b1 shl 8) or b0
                    val sample = s24.toFloat() / 8388608f
                    val processed = engine.processSample(ch, sample, activePlan)
                    val q = (processed * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                    out.put((q and 0xFF).toByte())
                    out.put(((q ushr 8) and 0xFF).toByte())
                    out.put(((q ushr 16) and 0xFF).toByte())
                    ch++
                    if (ch == channels) ch = 0
                }
            }
            C.ENCODING_PCM_32BIT -> {
                val samples = remaining / 4
                var ch = 0
                for (i in 0 until samples) {
                    val sample = (inputBuffer.int.toDouble() / 2147483648.0).toFloat()
                    val processed = engine.processSample(ch, sample, activePlan)
                    val q = (processed.toDouble() * 2147483647.0)
                        .roundToLong()
                        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
                        .toInt()
                    out.putInt(q)
                    ch++
                    if (ch == channels) ch = 0
                }
            }
            else -> out.put(inputBuffer)
        }

        // Consumir cualquier byte residual improbable para mantener contrato de BaseAudioProcessor
        if (inputBuffer.hasRemaining()) {
            out.put(inputBuffer)
        }
        out.flip()
    }

    override fun onFlush() {
        engine.resetStates()
    }

    override fun onReset() {
        engine.resetStates()
    }
}
