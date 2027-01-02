package com.midj.app.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.midj.core.audio.StemAudioMixer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * AudioProcessor de mezcla en vivo para Modo Karaoke IA (Pulsar v1.6.3):
 *  - Se coloca al inicio de la cadena de ExoPlayer (antes de `audioTap`, `dspProcessor` y `visualizer`).
 *  - Cuando suena una canción normal (`.flac`, `.mp3`, etc.): devuelve `AudioFormat.NOT_SET`
 *    (bypass total de Media3, **0 % CPU**).
 *  - Cuando suena un flujo dual sincronizado (`pulsar-stem://<songId>`, 4 canales PCM 16-bit
 *    `[InstL, InstR, VocL, VocR]`): mezcla cada muestra a estéreo 2 canales con
 *    `StemAudioMixer.mixSample(inst, voc, vocalGain, instrumentalGain)` y protección anti-clipping.
 *  - Mover «VOZ ORIGINAL» o «MÚSICA / INSTRUMENTAL» (`0%–100%`) surte efecto al instante sin cortes.
 */
@OptIn(UnstableApi::class)
class KaraokeStemMixAudioProcessor : BaseAudioProcessor() {

    private val _vocalGain = MutableStateFlow(0f)
    val vocalGain: StateFlow<Float> = _vocalGain

    private val _instrumentalGain = MutableStateFlow(1f)
    val instrumentalGain: StateFlow<Float> = _instrumentalGain

    private val _activeStemTrackId = MutableStateFlow(-1L)
    val activeStemTrackId: StateFlow<Long> = _activeStemTrackId

    @Volatile
    private var liveVocalGain: Float = 0f

    @Volatile
    private var liveInstrumentalGain: Float = 1f

    @Volatile
    private var dualStemStreamActive: Boolean = false

    fun setVocalGain(gain: Float) {
        val clamped = gain.coerceIn(0f, 1f)
        liveVocalGain = clamped
        _vocalGain.value = clamped
    }

    fun setInstrumentalGain(gain: Float) {
        val clamped = gain.coerceIn(0f, 1f)
        liveInstrumentalGain = clamped
        _instrumentalGain.value = clamped
    }

    fun setStemMix(vocalGain: Float, instrumentalGain: Float) {
        val vg = vocalGain.coerceIn(0f, 1f)
        val ig = instrumentalGain.coerceIn(0f, 1f)
        liveVocalGain = vg
        liveInstrumentalGain = ig
        _vocalGain.value = vg
        _instrumentalGain.value = ig
    }

    /** Actualizado automáticamente por `PlaybackService` en cada transición de `MediaItem`. */
    fun setDualStemStreamActive(active: Boolean, trackId: Long) {
        dualStemStreamActive = active
        _activeStemTrackId.value = if (active) trackId else -1L
    }

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        // Solo interceptar cuando el MediaItem activo es `pulsar-stem://` (4 canales PCM 16-bit)
        if (dualStemStreamActive &&
            inputAudioFormat.channelCount == 4 &&
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            inputAudioFormat.sampleRate > 0
        ) {
            return AudioFormat(inputAudioFormat.sampleRate, /* channelCount = */ 2, C.ENCODING_PCM_16BIT)
        }
        return AudioFormat.NOT_SET
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val frames = remaining / 8 // 4 canales * 2 bytes
        if (frames <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }

        val vg = liveVocalGain
        val ig = liveInstrumentalGain
        val out = replaceOutputBuffer(frames * 4) // 2 canales * 2 bytes
        for (i in 0 until frames) {
            val instL = inputBuffer.short.toFloat() / 32768f
            val instR = inputBuffer.short.toFloat() / 32768f
            val vocL = inputBuffer.short.toFloat() / 32768f
            val vocR = inputBuffer.short.toFloat() / 32768f

            val mixL = StemAudioMixer.mixSample(instL, vocL, vocalGain = vg, instrumentalGain = ig)
            val mixR = StemAudioMixer.mixSample(instR, vocR, vocalGain = vg, instrumentalGain = ig)

            out.putShort((mixL * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
            out.putShort((mixR * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
        }
        if (inputBuffer.hasRemaining()) {
            inputBuffer.position(inputBuffer.limit())
        }
        out.flip()
    }
}
