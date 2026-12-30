package com.midj.app.playback

import com.midj.app.data.SettingsRepository
import com.midj.core.audio.DspConfig
import com.midj.core.audio.DspMath
import com.midj.core.audio.DspPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class DspEngineType {
    STANDBY,
    SOFTWARE_FLOAT,
}

data class DspUiState(
    val config: DspConfig = DspConfig(),
    val attached: Boolean = false,
    val engineType: DspEngineType = DspEngineType.STANDBY,
)

/**
 * Controlador de Ecualizador y DSP por software 32-bit Float (v1.1.1):
 *  - NO instancia `android.media.audiofx.DynamicsProcessing` ni `Equalizer`, evitando por completo
 *    el bug de chirrido en el HAL de audio de MediaTek/HyperOS.
 *  - Actualiza el snapshot inmutable de `DspAudioProcessor` en tiempo real sin locks ni chasquidos.
 *  - Persiste todos los ajustes (Bypass, 15 bandas, Graves, Agudos, Preamp, Limitador y Perfiles) en DataStore.
 */
class EqualizerController(
    private val settings: SettingsRepository,
    private val dspProcessor: DspAudioProcessor,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(DspUiState())
    val state: StateFlow<DspUiState> = _state

    init {
        scope.launch {
            val saved = settings.dspNow()
            dspProcessor.updateConfig(saved)
            _state.value = _state.value.copy(config = saved)
        }
    }

    fun markServiceActive(active: Boolean) {
        if (active) {
            dspProcessor.updateConfig(_state.value.config)
            _state.value = _state.value.copy(
                attached = true,
                engineType = DspEngineType.SOFTWARE_FLOAT,
            )
        } else {
            _state.value = _state.value.copy(
                attached = false,
                engineType = DspEngineType.STANDBY,
            )
        }
    }

    fun setEnabled(enabled: Boolean) = updateConfig { it.copy(enabled = enabled) }

    fun setLimiterEnabled(enabled: Boolean) = updateConfig { it.copy(limiterEnabled = enabled) }

    fun setPreamp(db: Float) = updateConfig {
        it.copy(preset = DspPreset.CUSTOM, preampDb = DspMath.clampPreamp(db))
    }

    fun setBass(db: Float) = updateConfig {
        it.copy(preset = DspPreset.CUSTOM, bassDb = DspMath.clampTone(db))
    }

    fun setTreble(db: Float) = updateConfig {
        it.copy(preset = DspPreset.CUSTOM, trebleDb = DspMath.clampTone(db))
    }

    fun setBand(index: Int, db: Float) {
        if (index !in 0 until DspMath.BAND_COUNT) return
        updateConfig { cfg ->
            val nextBands = cfg.bandGainsDb.toMutableList()
            while (nextBands.size < DspMath.BAND_COUNT) nextBands.add(0f)
            nextBands[index] = DspMath.clampBand(db)
            cfg.copy(preset = DspPreset.CUSTOM, bandGainsDb = nextBands)
        }
    }

    fun selectPreset(preset: DspPreset) = updateConfig { current ->
        if (preset == DspPreset.CUSTOM) {
            current.copy(preset = DspPreset.CUSTOM)
        } else {
            DspMath.fromPreset(preset, enabled = current.enabled, limiterEnabled = current.limiterEnabled)
        }
    }

    fun reset() = updateConfig { current ->
        DspMath.fromPreset(DspPreset.FLAT, enabled = current.enabled, limiterEnabled = true)
    }

    private fun updateConfig(transform: (DspConfig) -> DspConfig) {
        val next = DspMath.sanitize(transform(_state.value.config))
        dspProcessor.updateConfig(next)
        _state.value = _state.value.copy(config = next)
        scope.launch { settings.saveDsp(next) }
    }
}
