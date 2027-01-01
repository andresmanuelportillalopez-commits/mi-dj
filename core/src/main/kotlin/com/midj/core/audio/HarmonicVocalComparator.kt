package com.midj.core.audio

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** Estado semántico de afinación respecto a la armonía actual de la canción. */
enum class HarmonicMatchState {
    EN_TONO,
    CERCA,
    DESAFINADO,
    SILENCIO,
}

/** Resultado en tiempo real del comparador armónico + detector de quiebres vocales ("gallos"). */
data class HarmonicComparisonResult(
    /** Porcentaje de afinación armónica real (`0..100`), o `null` en `SILENCIO`. */
    val harmonicAccuracyPercent: Int?,
    /** Estado discreto de afinación. */
    val matchState: HarmonicMatchState,
    /** `true` en el frame exacto donde se detectó un quiebre vocal (con enfriamiento de 600 ms). */
    val vocalBreakDetected: Boolean,
    /** Peso de la clase de tono del usuario dentro del cromagrama compensado (`0f..1f`). */
    val matchedPitchClassWeight: Float,
    /** Latencia efectivamente compensada en ms (Bluetooth o cable/altavoz). */
    val latencyMs: Long,
    /** Indica si había energía armónica de canción disponible para comparar. */
    val comparedWithSong: Boolean,
)

/**
 * Comparador Armónico y Detector de Quiebres Vocales ("Gallos") — 100 % offline en `:core`:
 *  - Mantiene un historial circular de los últimos `800 ms` de [SongAudioFrame].
 *  - Compensa la latencia de salida (`latencyMs`, p.ej. `160 ms` Bluetooth A2DP / `40 ms` cable)
 *    buscando el cromagrama de la canción emitido `latencyMs` antes del instante de micrófono.
 *  - Combina estabilidad en *cents* del cantante con el soporte armónico de su clase de tono
 *    (`midiNote % 12`) en el cromagrama de la canción.
 *  - Detecta quiebres vocales únicamente si en `<= 80 ms` coinciden: salto `>= 5.0` semitonos,
 *    caída brusca de confianza YIN y `rms` activo, con enfriamiento de `600 ms`.
 */
class HarmonicVocalComparator {

    companion object {
        const val DEFAULT_BLUETOOTH_LATENCY_MS = 160L
        const val DEFAULT_WIRED_LATENCY_MS = 40L
        const val HISTORY_WINDOW_MS = 800L
        private const val MAX_LOOKUP_DRIFT_MS = 400L

        private const val BREAK_MAX_WINDOW_MS = 80L
        private const val BREAK_MIN_SEMITONE_JUMP = 5.0f
        private const val BREAK_MIN_CONFIDENCE_DROP = 0.18f
        private const val BREAK_MIN_RMS = 0.06f
        private const val BREAK_COOLDOWN_MS = 600L
    }

    private data class PitchObs(
        val timestampMs: Long,
        val continuousMidi: Float,
        val confidence: Float,
        val rms: Float,
    )

    private val songHistory = ArrayDeque<SongAudioFrame>(40)
    private val pitchHistory = ArrayDeque<PitchObs>(12)
    private var lastBreakTimestampMs = Long.MIN_VALUE / 4

    fun reset() {
        songHistory.clear()
        pitchHistory.clear()
        lastBreakTimestampMs = Long.MIN_VALUE / 4
    }

    /** Registra un nuevo frame DSP de la canción manteniendo los últimos `800 ms`. */
    fun pushSongFrame(frame: SongAudioFrame) {
        songHistory.addLast(frame)
        val cutoff = frame.timestampMs - HISTORY_WINDOW_MS - 50L
        while (songHistory.size > 1 && songHistory.first().timestampMs < cutoff) {
            songHistory.removeFirst()
        }
        while (songHistory.size > 48) {
            songHistory.removeFirst()
        }
    }

    /**
     * Evalúa una lectura del micrófono [pitch] en [nowMs] comparándola contra el estado armónico
     * de la canción hace [latencyMs] milisegundos.
     */
    fun evaluate(
        pitch: YinPitchResult,
        nowMs: Long,
        latencyMs: Long = DEFAULT_WIRED_LATENCY_MS,
    ): HarmonicComparisonResult {
        val safeLatency = latencyMs.coerceIn(0L, HISTORY_WINDOW_MS)
        val midi = pitch.midiNote
        val contMidi = pitch.continuousMidi

        if (pitch.frequencyHz == null || midi == null || contMidi == null) {
            // Silencio o señal no tonal: limpiar observaciones viejas (> 250 ms)
            prunePitchHistory(nowMs)
            return HarmonicComparisonResult(
                harmonicAccuracyPercent = null,
                matchState = HarmonicMatchState.SILENCIO,
                vocalBreakDetected = false,
                matchedPitchClassWeight = 0f,
                latencyMs = safeLatency,
                comparedWithSong = false,
            )
        }

        // 1. Detector de quiebres vocales ("Gallos")
        val breakDetected = detectVocalBreak(
            nowMs = nowMs,
            currentMidi = contMidi,
            currentConfidence = pitch.confidence,
            currentRms = pitch.rms,
        )

        // Guardar observación actual en el historial corto de voz
        pitchHistory.addLast(
            PitchObs(
                timestampMs = nowMs,
                continuousMidi = contMidi,
                confidence = pitch.confidence,
                rms = pitch.rms,
            )
        )
        prunePitchHistory(nowMs)

        // 2. Buscar el SongAudioFrame de hace `latencyMs` ms
        val targetTs = nowMs - safeLatency
        val songFrame = findClosestSongFrame(targetTs)
        val centsStability = (1f - abs(pitch.centsOffset) / 50f).coerceIn(0f, 1f)

        val hasHarmonicSong = songFrame != null && songFrame.chroma12.size == 12 &&
            songFrame.chroma12.maxOrNull().let { (it ?: 0f) > 0.05f }

        val accuracy: Int
        val pitchClassWeight: Float
        if (hasHarmonicSong) {
            val pitchClass = ((midi % 12) + 12) % 12
            pitchClassWeight = songFrame!!.chroma12[pitchClass].coerceIn(0f, 1f)
            // Soporte armónico con curva suave para valorar notas de acorde (0.5..1.0) y castigar disonancias (<0.15)
            val harmonicSupport = pitchClassWeight.toDouble().pow(0.70).toFloat()
            val blended = 0.22f * centsStability + 0.78f * harmonicSupport * (0.50f + 0.50f * centsStability)
            accuracy = (blended * 100f).roundToInt().coerceIn(0, 100)
        } else {
            // Respaldo a capela si no hay señal armónica de la canción reproduciéndose
            pitchClassWeight = 0f
            accuracy = (centsStability * 100f).roundToInt().coerceIn(0, 100)
        }

        val state = when {
            accuracy >= 75 -> HarmonicMatchState.EN_TONO
            accuracy >= 50 -> HarmonicMatchState.CERCA
            else -> HarmonicMatchState.DESAFINADO
        }

        return HarmonicComparisonResult(
            harmonicAccuracyPercent = accuracy,
            matchState = state,
            vocalBreakDetected = breakDetected,
            matchedPitchClassWeight = pitchClassWeight,
            latencyMs = safeLatency,
            comparedWithSong = hasHarmonicSong,
        )
    }

    private fun detectVocalBreak(
        nowMs: Long,
        currentMidi: Float,
        currentConfidence: Float,
        currentRms: Float,
    ): Boolean {
        if (currentRms < BREAK_MIN_RMS) return false
        if (nowMs - lastBreakTimestampMs < BREAK_COOLDOWN_MS) return false

        // Buscar una nota sostenida reciente dentro de la ventana <= 80 ms
        var bestAnchor: PitchObs? = null
        for (i in pitchHistory.size - 1 downTo 0) {
            val obs = pitchHistory[i]
            val dt = nowMs - obs.timestampMs
            if (dt < 0L) continue
            if (dt > BREAK_MAX_WINDOW_MS) break
            if (obs.rms >= BREAK_MIN_RMS && obs.confidence >= 0.65f) {
                bestAnchor = obs
                break
            }
        }
        val anchor = bestAnchor ?: return false

        val semitoneJump = abs(currentMidi - anchor.continuousMidi)
        val confidenceDrop = anchor.confidence - currentConfidence
        val sharpDrop = confidenceDrop >= BREAK_MIN_CONFIDENCE_DROP ||
            (anchor.confidence >= 0.75f && currentConfidence <= 0.58f)

        if (semitoneJump >= BREAK_MIN_SEMITONE_JUMP && sharpDrop) {
            lastBreakTimestampMs = nowMs
            return true
        }
        return false
    }

    private fun prunePitchHistory(nowMs: Long) {
        val cutoff = nowMs - 300L
        while (pitchHistory.isNotEmpty() && pitchHistory.first().timestampMs < cutoff) {
            pitchHistory.removeFirst()
        }
        while (pitchHistory.size > 16) {
            pitchHistory.removeFirst()
        }
    }

    private fun findClosestSongFrame(targetTimestampMs: Long): SongAudioFrame? {
        if (songHistory.isEmpty()) return null
        var best: SongAudioFrame? = null
        var bestDiff = Long.MAX_VALUE
        for (frame in songHistory) {
            val diff = abs(frame.timestampMs - targetTimestampMs)
            if (diff < bestDiff) {
                bestDiff = diff
                best = frame
            }
        }
        return if (bestDiff <= MAX_LOOKUP_DRIFT_MS) best else null
    }
}
