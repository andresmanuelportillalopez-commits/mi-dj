package com.midj.app.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import com.midj.core.audio.YinPitchDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Estado en tiempo real del afinador vocal YIN para el Modo Estudio Pro. */
data class VocalTunerState(
    val isActive: Boolean = false,
    val noteName: String? = null,
    val frequencyHz: Float? = null,
    val centsOffset: Float = 0f,
    val tuningAccuracyPercent: Int? = null,
    val rms: Float = 0f,
    /** Últimos ~3 segundos de tono continuo en escala MIDI (`null` en silencios). */
    val pitchHistory: List<Float?> = emptyList(),
    val errorMessage: String? = null,
)

/**
 * Monitor vocal YIN protegido para audífonos Bluetooth A2DP:
 *  - Usa `AudioRecord` a 16,000 Hz MONO PCM 16-bit con `MediaRecorder.AudioSource.MIC`
 *    (NUNCA `VOICE_COMMUNICATION` ni `startBluetoothSco()`).
 *  - En Android 9+ (`API 28+`), selecciona `AudioDeviceInfo.TYPE_BUILTIN_MIC` con `setPreferredDevice`
 *    para que los audífonos Bluetooth mantengan audio estéreo A2DP de alta calidad.
 *  - Todo el cálculo YIN corre en `Dispatchers.Default` y libera `AudioRecord` de inmediato al detenerse.
 */
class VocalPitchMonitor(private val context: Context) {

    companion object {
        private const val SAMPLE_RATE = YinPitchDetector.DEFAULT_SAMPLE_RATE // 16,000 Hz
        private const val WINDOW_SIZE = 2048 // ~128 ms (resuelve cómodamente hasta 75 Hz)
        private const val HOP_SIZE = 1024    // ~64 ms por frame (~15.6 fps)
        private const val HISTORY_SIZE = 48  // ~3.07 segundos de historial de tono
    }

    private val _state = MutableStateFlow(VocalTunerState())
    val state: StateFlow<VocalTunerState> = _state

    private var job: Job? = null
    @Volatile
    private var sensitivityPercent: Int = 65

    fun updateSensitivity(percent: Int) {
        sensitivityPercent = percent.coerceIn(0, 100)
    }

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope, initialSensitivity: Int) {
        sensitivityPercent = initialSensitivity.coerceIn(0, 100)
        if (job?.isActive == true) return

        job = scope.launch(Dispatchers.Default) {
            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBufBytes <= 0) {
                _state.value = VocalTunerState(
                    isActive = false,
                    errorMessage = "No se pudo inicializar el micrófono en este dispositivo.",
                )
                return@launch
            }
            val bufferBytes = maxOf(minBufBytes * 2, WINDOW_SIZE * 2 * 2)

            val recorder = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull()

            if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { recorder?.release() }
                _state.value = VocalTunerState(
                    isActive = false,
                    errorMessage = "Micrófono no disponible en este momento.",
                )
                return@launch
            }

            // Android 9+ (API 28+): forzar micrófono integrado para proteger Bluetooth A2DP estéreo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching {
                    val am = context.getSystemService(AudioManager::class.java)
                    val builtInMic = am?.getDevices(AudioManager.GET_DEVICES_INPUTS)
                        ?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    if (builtInMic != null) {
                        recorder.preferredDevice = builtInMic
                    }
                }
            }

            val window = ShortArray(WINDOW_SIZE)
            val hop = ShortArray(HOP_SIZE)
            val history = ArrayDeque<Float?>(HISTORY_SIZE)
            var smoothRms = 0f

            try {
                recorder.startRecording()
                _state.value = VocalTunerState(isActive = true)

                while (isActive) {
                    val read = recorder.read(hop, 0, HOP_SIZE)
                    if (read <= 0) continue

                    // Desplaza la ventana deslizante 50 % para actualizaciones fluidas (~15 fps)
                    val keep = (WINDOW_SIZE - read).coerceAtLeast(0)
                    if (keep > 0) {
                        System.arraycopy(window, read, window, 0, keep)
                    }
                    System.arraycopy(hop, 0, window, keep, read.coerceAtMost(WINDOW_SIZE))

                    val res = YinPitchDetector.detect(
                        samples = window,
                        sampleRate = SAMPLE_RATE,
                        sensitivityPercent = sensitivityPercent,
                    )

                    smoothRms = smoothRms * 0.45f + res.rms * 0.55f
                    if (history.size >= HISTORY_SIZE) history.removeFirst()
                    history.addLast(res.continuousMidi)

                    _state.value = VocalTunerState(
                        isActive = true,
                        noteName = res.noteName,
                        frequencyHz = res.frequencyHz,
                        centsOffset = res.centsOffset,
                        tuningAccuracyPercent = res.tuningAccuracyPercent,
                        rms = smoothRms.coerceIn(0f, 1f),
                        pitchHistory = history.toList(),
                        errorMessage = null,
                    )
                }
            } catch (_: Throwable) {
                // Cierre limpio ante cancelación o pérdida de foco del micrófono
            } finally {
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                }
                runCatching { recorder.release() }
                _state.value = VocalTunerState(isActive = false)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _state.value = VocalTunerState(isActive = false)
    }
}
