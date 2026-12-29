package com.midj.app.playback

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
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
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class DspEngineType {
    NONE,
    DYNAMICS_PROCESSING,
    LEGACY_EQUALIZER,
}

data class DspUiState(
    val config: DspConfig = DspConfig(),
    val attached: Boolean = false,
    val engineType: DspEngineType = DspEngineType.NONE,
    val sessionId: Int = 0,
)

/**
 * Motor DSP de alta calidad (v1.1):
 *  - En Android 9+ (API 28+): usa `DynamicsProcessing` nativo en el `audioSessionId` de ExoPlayer
 *    con 15 bandas gráficas (25 Hz..16 kHz), Preamp en dB, controles rápidos Bass/Treble y
 *    Limitador anti-distorsión activo por defecto.
 *  - Fallback automático seguro a `android.media.audiofx.Equalizer` si API < 28 o el fabricante no soporta DynamicsProcessing.
 *  - Todos los ajustes persisten en DataStore incluso antes de iniciar reproducción.
 */
class EqualizerController(private val settings: SettingsRepository) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var dp: DynamicsProcessing? = null
    private var legacyEq: Equalizer? = null
    private var currentSessionId: Int = 0

    private val _state = MutableStateFlow(DspUiState())
    val state: StateFlow<DspUiState> = _state

    // Frecuencias de corte superiores de cada una de las 15 bandas (media geométrica entre adyacentes).
    private val bandCutoffHz: FloatArray = FloatArray(DspMath.BAND_COUNT) { i ->
        if (i < DspMath.BAND_COUNT - 1) {
            sqrt(DspMath.BAND_FREQUENCIES_HZ[i].toDouble() * DspMath.BAND_FREQUENCIES_HZ[i + 1].toDouble()).toFloat()
        } else {
            20000f
        }
    }

    init {
        // Cargar configuración persistida inmediatamente para poder editar incluso antes de dar Play.
        scope.launch {
            val saved = settings.dspNow()
            _state.value = _state.value.copy(config = saved)
            if (currentSessionId != 0) applyToEngine(saved)
        }
    }

    fun attach(audioSessionId: Int) {
        if (audioSessionId == 0) return
        if (audioSessionId == currentSessionId && (dp != null || legacyEq != null)) return
        releaseEffectsOnly()
        currentSessionId = audioSessionId
        scope.launch {
            val saved = settings.dspNow()
            var attachedType = DspEngineType.NONE

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                attachedType = tryAttachDynamicsProcessing(audioSessionId, saved)
            }
            if (attachedType == DspEngineType.NONE) {
                attachedType = tryAttachLegacyEqualizer(audioSessionId, saved)
            }

            _state.value = DspUiState(
                config = saved,
                attached = attachedType != DspEngineType.NONE,
                engineType = attachedType,
                sessionId = audioSessionId,
            )
            if (attachedType != DspEngineType.NONE) {
                applyToEngine(saved)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun tryAttachDynamicsProcessing(sessionId: Int, cfg: DspConfig): DspEngineType = try {
        val builder = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount = */ 2,
            /* preEqInUse = */ true,
            /* preEqBandCount = */ DspMath.BAND_COUNT,
            /* mbcInUse = */ false,
            /* mbcBandCount = */ 0,
            /* postEqInUse = */ false,
            /* postEqBandCount = */ 0,
            /* limiterInUse = */ true,
        )
        val engine = DynamicsProcessing(0, sessionId, builder.build())
        dp = engine
        applyToDynamicsProcessing(engine, cfg)
        DspEngineType.DYNAMICS_PROCESSING
    } catch (t: Throwable) {
        Log.w("MiDJ", "DynamicsProcessing no disponible, usando fallback Equalizer", t)
        runCatching { dp?.release() }
        dp = null
        DspEngineType.NONE
    }

    private fun tryAttachLegacyEqualizer(sessionId: Int, cfg: DspConfig): DspEngineType = try {
        val eq = Equalizer(0, sessionId)
        legacyEq = eq
        applyToLegacyEqualizer(eq, cfg)
        DspEngineType.LEGACY_EQUALIZER
    } catch (t: Throwable) {
        Log.w("MiDJ", "Equalizer fallback no disponible", t)
        runCatching { legacyEq?.release() }
        legacyEq = null
        DspEngineType.NONE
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
        _state.value = _state.value.copy(config = next)
        applyToEngine(next)
        scope.launch { settings.saveDsp(next) }
    }

    private fun applyToEngine(cfg: DspConfig) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dp?.let { engine ->
                runCatching { applyToDynamicsProcessing(engine, cfg) }
                    .onFailure { Log.w("MiDJ", "Error aplicando DynamicsProcessing", it) }
                return
            }
        }
        legacyEq?.let { eq ->
            runCatching { applyToLegacyEqualizer(eq, cfg) }
                .onFailure { Log.w("MiDJ", "Error aplicando Equalizer fallback", it) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun applyToDynamicsProcessing(engine: DynamicsProcessing, cfg: DspConfig) {
        val gains = DspMath.effectiveBandGains(cfg)
        engine.setInputGainAllChannelsTo(cfg.preampDb)
        for (i in 0 until DspMath.BAND_COUNT) {
            val band = DynamicsProcessing.EqBand(true, bandCutoffHz[i], gains[i])
            engine.setPreEqBandAllChannelsTo(i, band)
        }
        val limiter = DynamicsProcessing.Limiter(
            /* inUse = */ true,
            /* enabled = */ cfg.limiterEnabled,
            /* linkGroup = */ 0,
            /* attackTime = */ 1.0f,
            /* releaseTime = */ 60.0f,
            /* ratio = */ 10.0f,
            /* threshold = */ -1.0f,
            /* postGain = */ 0.0f,
        )
        engine.setLimiterAllChannelsTo(limiter)
        engine.enabled = cfg.enabled
    }

    /** Mapea las 15 bandas efectivas al número de bandas del Equalizer del dispositivo si API < 28 o fallback. */
    private fun applyToLegacyEqualizer(eq: Equalizer, cfg: DspConfig) {
        val gains = DspMath.effectiveBandGains(cfg)
        val nBands = eq.numberOfBands.toInt().coerceAtLeast(1)
        val range = eq.bandLevelRange
        val minMb = range[0].toInt()
        val maxMb = range[1].toInt()
        for (b in 0 until nBands) {
            val centerHz = (eq.getCenterFreq(b.toShort()) / 1000).coerceAtLeast(25)
            // Elegir la banda más cercana entre las 15 frecuencias
            var bestIdx = 0
            var bestDist = Int.MAX_VALUE
            for (i in DspMath.BAND_FREQUENCIES_HZ.indices) {
                val d = kotlin.math.abs(DspMath.BAND_FREQUENCIES_HZ[i] - centerHz)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }
            val mb = ((gains[bestIdx] + cfg.preampDb) * 100f).roundToInt().coerceIn(minMb, maxMb)
            eq.setBandLevel(b.toShort(), mb.toShort())
        }
        eq.enabled = cfg.enabled
    }

    private fun releaseEffectsOnly() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { dp?.release() }
            dp = null
        }
        runCatching { legacyEq?.release() }
        legacyEq = null
    }

    fun release() {
        releaseEffectsOnly()
        currentSessionId = 0
        _state.value = _state.value.copy(attached = false, engineType = DspEngineType.NONE, sessionId = 0)
    }
}
