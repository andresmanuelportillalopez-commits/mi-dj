package com.midj.app.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import com.midj.app.playback.PulsarAudioTapProcessor
import com.midj.core.audio.HarmonicMatchState
import com.midj.core.audio.HarmonicVocalComparator
import com.midj.core.audio.YinPitchDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Estado en tiempo real del afinador vocal armónico YIN para el Modo Estudio Pro (v1.4). */
data class VocalTunerState(
    val isActive: Boolean = false,
    val noteName: String? = null,
    val frequencyHz: Float? = null,
    val centsOffset: Float = 0f,
    /** Afinación armónica real (`0..100`) comparada contra el cromagrama compensado de la canción. */
    val tuningAccuracyPercent: Int? = null,
    /** Estado armónico: EN_TONO, CERCA, DESAFINADO o SILENCIO. */
    val matchState: HarmonicMatchState = HarmonicMatchState.SILENCIO,
    /** `true` durante `1.2 s` tras detectarse un quiebre vocal ("gallo"). */
    val vocalBreakBadgeActive: Boolean = false,
    val rms: Float = 0f,
    /** Últimos ~3 segundos de tono continuo en escala MIDI (`null` en silencios). */
    val pitchHistory: List<Float?> = emptyList(),
    /** Bandera paralela a [pitchHistory] marcando los puntos donde ocurrió un quiebre vocal. */
    val breakHistory: List<Boolean> = emptyList(),
    val appliedLatencyMs: Long = HarmonicVocalComparator.DEFAULT_WIRED_LATENCY_MS,
    val errorMessage: String? = null,
)

/**
 * Monitor vocal YIN + Comparador Armónico + Detector de Quiebres Vocales ("Gallos") (v1.4):
 *  - Protegido para audífonos Bluetooth A2DP: usa `AudioRecord` a 16,000 Hz MONO PCM 16-bit con
 *    `MediaRecorder.AudioSource.MIC` (NUNCA `VOICE_COMMUNICATION` ni `startBluetoothSco()`) y
 *    `AudioDeviceInfo.TYPE_BUILTIN_MIC` en Android 9+.
 *  - Recibe los frames DSP de la canción desde [PulsarAudioTapProcessor], aplica la compensación
 *    de latencia Bluetooth/cable automáticamente y evalúa afinación armónica real + gallos en
 *    `Dispatchers.Default`.
 */
class VocalPitchMonitor(
    private val context: Context,
    private val audioTap: PulsarAudioTapProcessor,
) {

    companion object {
        private const val SAMPLE_RATE = YinPitchDetector.DEFAULT_SAMPLE_RATE // 16,000 Hz
        private const val WINDOW_SIZE = 2048 // ~128 ms (resuelve cómodamente hasta 75 Hz)
        private const val HOP_SIZE = 1024    // ~64 ms por frame (~15.6 fps)
        private const val HISTORY_SIZE = 48  // ~3.07 segundos de historial de tono
        private const val BREAK_BADGE_HOLD_MS = 1200L
    }

    private val _state = MutableStateFlow(VocalTunerState())
    val state: StateFlow<VocalTunerState> = _state

    private var job: Job? = null
    private var tapCollectorJob: Job? = null
    private val comparatorLock = Any()
    private val comparator = HarmonicVocalComparator()

    @Volatile
    private var sensitivityPercent: Int = 65

    @Volatile
    private var configuredBtLatencyMs: Int = HarmonicVocalComparator.DEFAULT_BLUETOOTH_LATENCY_MS.toInt()

    fun updateSensitivity(percent: Int) {
        sensitivityPercent = percent.coerceIn(0, 100)
    }

    fun updateBluetoothLatencyMs(ms: Int) {
        configuredBtLatencyMs = ms.coerceIn(0, 350)
    }

    @SuppressLint("MissingPermission")
    fun start(scope: CoroutineScope, initialSensitivity: Int, bluetoothLatencyMs: Int = configuredBtLatencyMs) {
        sensitivityPercent = initialSensitivity.coerceIn(0, 100)
        configuredBtLatencyMs = bluetoothLatencyMs.coerceIn(0, 350)
        if (job?.isActive == true) return

        synchronized(comparatorLock) { comparator.reset() }

        // Colecta en paralelo los frames de cromagrama de la canción (~30 ms) hacia el historial de 800 ms
        tapCollectorJob?.cancel()
        tapCollectorJob = scope.launch(Dispatchers.Default) {
            audioTap.frames.collect { frame ->
                synchronized(comparatorLock) {
                    comparator.pushSongFrame(frame)
                }
            }
        }

        job = scope.launch(Dispatchers.Default) {
            val minBufBytes = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBufBytes <= 0) {
                tapCollectorJob?.cancel()
                tapCollectorJob = null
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
                tapCollectorJob?.cancel()
                tapCollectorJob = null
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
            val breakFlags = ArrayDeque<Boolean>(HISTORY_SIZE)
            var smoothRms = 0f
            var lastBreakBadgeUntilMs = 0L
            var latencyCheckCounter = 0
            var cachedLatencyMs = audioTap.resolveLatencyMs(configuredBtLatencyMs)

            try {
                recorder.startRecording()
                _state.value = VocalTunerState(isActive = true, appliedLatencyMs = cachedLatencyMs)

                while (isActive) {
                    val read = recorder.read(hop, 0, HOP_SIZE)
                    if (read <= 0) continue

                    // Desplaza la ventana deslizante 50 % para actualizaciones fluidas (~15 fps)
                    val keep = (WINDOW_SIZE - read).coerceAtLeast(0)
                    if (keep > 0) {
                        System.arraycopy(window, read, window, 0, keep)
                    }
                    System.arraycopy(hop, 0, window, keep, read.coerceAtMost(WINDOW_SIZE))

                    val nowMs = SystemClock.uptimeMillis()
                    // Re-detectar salida Bluetooth periódicamente (~1 vez por segundo) sin costo en cada frame
                    if (latencyCheckCounter++ % 16 == 0) {
                        cachedLatencyMs = audioTap.resolveLatencyMs(configuredBtLatencyMs)
                    }

                    val res = YinPitchDetector.detect(
                        samples = window,
                        sampleRate = SAMPLE_RATE,
                        sensitivityPercent = sensitivityPercent,
                    )

                    val comparison = synchronized(comparatorLock) {
                        comparator.evaluate(
                            pitch = res,
                            nowMs = nowMs,
                            latencyMs = cachedLatencyMs,
                        )
                    }

                    if (comparison.vocalBreakDetected) {
                        lastBreakBadgeUntilMs = nowMs + BREAK_BADGE_HOLD_MS
                    }
                    val badgeActive = nowMs < lastBreakBadgeUntilMs

                    smoothRms = smoothRms * 0.45f + res.rms * 0.55f
                    if (history.size >= HISTORY_SIZE) history.removeFirst()
                    if (breakFlags.size >= HISTORY_SIZE) breakFlags.removeFirst()
                    history.addLast(res.continuousMidi)
                    breakFlags.addLast(comparison.vocalBreakDetected)

                    _state.value = VocalTunerState(
                        isActive = true,
                        noteName = res.noteName,
                        frequencyHz = res.frequencyHz,
                        centsOffset = res.centsOffset,
                        tuningAccuracyPercent = comparison.harmonicAccuracyPercent,
                        matchState = comparison.matchState,
                        vocalBreakBadgeActive = badgeActive,
                        rms = smoothRms.coerceIn(0f, 1f),
                        pitchHistory = history.toList(),
                        breakHistory = breakFlags.toList(),
                        appliedLatencyMs = cachedLatencyMs,
                        errorMessage = null,
                    )
                }
            } catch (_: Throwable) {
                // Cierre limpio ante cancelación o pérdida de foco del micrófono
            } finally {
                tapCollectorJob?.cancel()
                tapCollectorJob = null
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
        tapCollectorJob?.cancel()
        tapCollectorJob = null
        job?.cancel()
        job = null
        synchronized(comparatorLock) { comparator.reset() }
        _state.value = VocalTunerState(isActive = false)
    }
}
