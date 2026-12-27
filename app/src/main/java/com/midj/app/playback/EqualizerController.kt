package com.midj.app.playback

import android.media.audiofx.Equalizer
import android.util.Log
import com.midj.app.data.EqSettings
import com.midj.app.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

data class EqState(
    val available: Boolean = false,
    val enabled: Boolean = false,
    val presets: List<String> = emptyList(),
    val preset: Int = -1,
    /** Frecuencia central de cada banda en Hz. */
    val bandFreqsHz: List<Int> = emptyList(),
    /** Nivel de cada banda en milibelios. */
    val levels: List<Int> = emptyList(),
    val minLevel: Int = -1500,
    val maxLevel: Int = 1500,
)

/** Ecualizador del sistema enganchado a la sesión de audio del reproductor. Los ajustes se guardan. */
class EqualizerController(private val settings: SettingsRepository) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var eq: Equalizer? = null
    private val _state = MutableStateFlow(EqState())
    val state: StateFlow<EqState> = _state

    fun attach(audioSessionId: Int) {
        release()
        scope.launch {
            val saved = settings.eqNow()
            try {
                val e = Equalizer(0, audioSessionId)
                eq = e
                val bands = e.numberOfBands.toInt()
                val range = e.bandLevelRange
                if (saved.preset in 0 until e.numberOfPresets) {
                    e.usePreset(saved.preset.toShort())
                } else if (saved.bandLevels.size == bands) {
                    saved.bandLevels.forEachIndexed { i, l -> e.setBandLevel(i.toShort(), l.toShort()) }
                }
                e.enabled = saved.enabled
                _state.value = EqState(
                    available = true,
                    enabled = saved.enabled,
                    presets = (0 until e.numberOfPresets).map { e.getPresetName(it.toShort()) },
                    preset = if (saved.preset in 0 until e.numberOfPresets) saved.preset else -1,
                    bandFreqsHz = (0 until bands).map { e.getCenterFreq(it.toShort()) / 1000 },
                    levels = (0 until bands).map { e.getBandLevel(it.toShort()).toInt() },
                    minLevel = range[0].toInt(),
                    maxLevel = range[1].toInt(),
                )
            } catch (t: Throwable) {
                Log.w("MiDJ", "Ecualizador no disponible", t)
                _state.value = EqState(available = false)
            }
        }
    }

    fun setEnabled(on: Boolean) {
        eq?.enabled = on
        update { it.copy(enabled = on) }
    }

    fun usePreset(index: Int) {
        val e = eq ?: return
        runCatching {
            e.usePreset(index.toShort())
            val levels = (0 until e.numberOfBands).map { e.getBandLevel(it.toShort()).toInt() }
            update { it.copy(preset = index, levels = levels) }
        }
    }

    fun setBand(band: Int, level: Int) {
        val e = eq ?: return
        runCatching {
            e.setBandLevel(band.toShort(), level.toShort())
            update { s -> s.copy(preset = -1, levels = s.levels.toMutableList().also { it[band] = level }) }
        }
    }

    fun reset() {
        val s = _state.value
        s.levels.indices.forEach { setBand(it, 0) }
    }

    private fun update(f: (EqState) -> EqState) {
        val s = f(_state.value)
        _state.value = s
        scope.launch { settings.saveEq(EqSettings(s.enabled, s.preset, s.levels)) }
    }

    fun release() {
        runCatching { eq?.release() }
        eq = null
    }
}
