package com.midj.core.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Coeficientes normalizados (a0 = 1) de un filtro Biquad IIR (Direct Form II Transposed).
 * Calculados en Double para estabilidad numérica total en bajas frecuencias (25–63 Hz) a 44.1/48/96 kHz.
 */
data class BiquadCoeffs(
    val b0: Double,
    val b1: Double,
    val b2: Double,
    val a1: Double,
    val a2: Double,
)

/**
 * Diseño de filtros Biquad según el Audio EQ Cookbook de Robert Bristow-Johnson.
 */
object BiquadDesign {

    private const val MIN_GAIN_DB = 0.01f

    /** Low-Shelf suave (Graves / Bass a 100 Hz, Q = 0.707). */
    fun lowShelf(sampleRateHz: Int, freqHz: Double, q: Double, gainDb: Float): BiquadCoeffs? {
        if (abs(gainDb) < MIN_GAIN_DB || sampleRateHz <= 0) return null
        val fc = clampFreq(freqHz, sampleRateHz)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
        val b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
        val b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
        val a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        val a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
        val a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
        return normalize(b0, b1, b2, a0, a1, a2)
    }

    /** High-Shelf suave (Agudos / Treble a 8000 Hz, Q = 0.707). */
    fun highShelf(sampleRateHz: Int, freqHz: Double, q: Double, gainDb: Float): BiquadCoeffs? {
        if (abs(gainDb) < MIN_GAIN_DB || sampleRateHz <= 0) return null
        val fc = clampFreq(freqHz, sampleRateHz)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha

        val b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
        val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
        val b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
        val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
        val a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
        return normalize(b0, b1, b2, a0, a1, a2)
    }

    /** Peaking EQ para cada una de las 15 bandas gráficas (25 Hz..16 kHz, Q = 1.41). */
    fun peakingEq(sampleRateHz: Int, freqHz: Double, q: Double, gainDb: Float): BiquadCoeffs? {
        if (abs(gainDb) < MIN_GAIN_DB || sampleRateHz <= 0) return null
        val fc = clampFreq(freqHz, sampleRateHz)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / sampleRateHz
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = sinW0 / (2.0 * q)

        val b0 = 1.0 + alpha * a
        val b1 = -2.0 * cosW0
        val b2 = 1.0 - alpha * a
        val a0 = 1.0 + alpha / a
        val a1 = -2.0 * cosW0
        val a2 = 1.0 - alpha / a
        return normalize(b0, b1, b2, a0, a1, a2)
    }

    private fun clampFreq(freqHz: Double, sampleRateHz: Int): Double {
        val nyquistSafe = sampleRateHz * 0.45
        return freqHz.coerceIn(15.0, nyquistSafe)
    }

    private fun normalize(
        b0: Double,
        b1: Double,
        b2: Double,
        a0: Double,
        a1: Double,
        a2: Double,
    ): BiquadCoeffs? {
        if (!a0.isFinite() || abs(a0) < 1e-12) return null
        val inv = 1.0 / a0
        val c = BiquadCoeffs(b0 * inv, b1 * inv, b2 * inv, a1 * inv, a2 * inv)
        return if (c.b0.isFinite() && c.b1.isFinite() && c.b2.isFinite() && c.a1.isFinite() && c.a2.isFinite()) c
        else null
    }
}

/**
 * Snapshot inmutable y thread-safe de coeficientes DSP para un `sampleRateHz` y `DspConfig`.
 * Slots fijos de 17 etapas: [0] Bass Low-Shelf, [1] Treble High-Shelf, [2..16] 15 bandas Peaking EQ.
 * Un slot `null` se salta con costo 0 (cuando esa banda está en 0.0 dB).
 */
class DspFilterPlan(
    val sampleRateHz: Int,
    val isBypass: Boolean,
    val preampLinear: Float,
    val limiterEnabled: Boolean,
    val stages: Array<BiquadCoeffs?>,
) {
    companion object {
        const val STAGE_COUNT = 2 + DspMath.BAND_COUNT // 17 etapas fijas
        const val BASS_FREQ_HZ = 100.0
        const val TREBLE_FREQ_HZ = 8000.0
        const val SHELF_Q = 0.7071067811865476
        const val PEAKING_Q = 1.4142135623730951
        const val LIMITER_THRESHOLD = 0.89f // ~ -1.0 dBFS

        val BYPASS = DspFilterPlan(
            sampleRateHz = 48000,
            isBypass = true,
            preampLinear = 1f,
            limiterEnabled = false,
            stages = arrayOfNulls(STAGE_COUNT),
        )

        fun build(config: DspConfig, sampleRateHz: Int): DspFilterPlan {
            val clean = DspMath.sanitize(config)
            if (!clean.enabled || sampleRateHz <= 0) return BYPASS

            val allGainsZero = abs(clean.preampDb) < 0.01f &&
                abs(clean.bassDb) < 0.01f &&
                abs(clean.trebleDb) < 0.01f &&
                clean.bandGainsDb.all { abs(it) < 0.01f }

            // Bypass real cuando está todo plano en 0 dB y sin limitador
            if (allGainsZero && !clean.limiterEnabled) {
                return BYPASS
            }

            val preamp = 10.0.pow(clean.preampDb / 20.0).toFloat()
            val stages = arrayOfNulls<BiquadCoeffs>(STAGE_COUNT)
            stages[0] = BiquadDesign.lowShelf(sampleRateHz, BASS_FREQ_HZ, SHELF_Q, clean.bassDb)
            stages[1] = BiquadDesign.highShelf(sampleRateHz, TREBLE_FREQ_HZ, SHELF_Q, clean.trebleDb)
            for (i in 0 until DspMath.BAND_COUNT) {
                stages[2 + i] = BiquadDesign.peakingEq(
                    sampleRateHz = sampleRateHz,
                    freqHz = DspMath.BAND_FREQUENCIES_HZ[i].toDouble(),
                    q = PEAKING_Q,
                    gainDb = clean.bandGainsDb[i],
                )
            }

            return DspFilterPlan(
                sampleRateHz = sampleRateHz,
                isBypass = false,
                preampLinear = preamp,
                limiterEnabled = clean.limiterEnabled,
                stages = stages,
            )
        }

        /**
         * Limitador anti-distorsión suave (soft-clipping tipo `tanh` por encima de 0.89f / -1.0 dBFS).
         * Por debajo del umbral es 100 % transparente; por encima comprime suavemente dentro de [-1.0f, 1.0f].
         */
        fun softLimit(x: Float): Float {
            if (!x.isFinite()) return 0f
            val ax = abs(x)
            if (ax <= LIMITER_THRESHOLD) return x
            val head = 1.0f - LIMITER_THRESHOLD
            val excess = (ax - LIMITER_THRESHOLD) / head
            val compressed = LIMITER_THRESHOLD + head * tanh(excess.toDouble()).toFloat()
            val signed = if (x >= 0f) compressed else -compressed
            return signed.coerceIn(-1.0f, 1.0f)
        }
    }
}

/**
 * Motor DSP por software en 32-bit Float con estados de filtro separados por canal (L/R/multicanal)
 * y actualización lock-free de coeficientes para cero chasquidos y cero chirridos.
 */
class SoftwareDspEngine {

    @Volatile
    private var currentConfig: DspConfig = DspConfig()

    @Volatile
    private var sampleRateHz: Int = 48000

    @Volatile
    var plan: DspFilterPlan = DspFilterPlan.BYPASS
        private set

    private var channelCount: Int = 2
    // Estados Direct Form II Transposed: índice = stage * channelCount + ch
    private var z1 = DoubleArray(DspFilterPlan.STAGE_COUNT * 2)
    private var z2 = DoubleArray(DspFilterPlan.STAGE_COUNT * 2)

    fun configure(sampleRateHz: Int, channelCount: Int) {
        this.sampleRateHz = sampleRateHz.coerceAtLeast(8000)
        this.channelCount = channelCount.coerceIn(1, 8)
        z1 = DoubleArray(DspFilterPlan.STAGE_COUNT * this.channelCount)
        z2 = DoubleArray(DspFilterPlan.STAGE_COUNT * this.channelCount)
        plan = DspFilterPlan.build(currentConfig, this.sampleRateHz)
    }

    fun updateConfig(config: DspConfig) {
        val clean = DspMath.sanitize(config)
        currentConfig = clean
        plan = DspFilterPlan.build(clean, sampleRateHz)
    }

    fun resetStates() {
        z1.fill(0.0)
        z2.fill(0.0)
    }

    /**
     * Procesa una muestra de un canal independiente (`0 until channelCount`) usando el snapshot `activePlan`.
     */
    fun processSample(channel: Int, input: Float, activePlan: DspFilterPlan = plan): Float {
        if (activePlan.isBypass) return input
        var y = (input * activePlan.preampLinear).toDouble()
        if (!y.isFinite()) y = 0.0

        val ch = channel.coerceIn(0, channelCount - 1)
        val chCount = channelCount
        val stages = activePlan.stages
        val z1Arr = z1
        val z2Arr = z2

        for (s in 0 until DspFilterPlan.STAGE_COUNT) {
            val idx = s * chCount + ch
            val c = stages[s]
            if (c == null) {
                // Etapa inactiva (0 dB): limpiamos su estado para que entre sin chasquido si se vuelve a activar.
                if (z1Arr[idx] != 0.0) z1Arr[idx] = 0.0
                if (z2Arr[idx] != 0.0) z2Arr[idx] = 0.0
                continue
            }
            val x = y
            val out = c.b0 * x + z1Arr[idx]
            val nextZ1 = c.b1 * x - c.a1 * out + z2Arr[idx]
            val nextZ2 = c.b2 * x - c.a2 * out
            // Protección contra números subnormales o inestabilidad
            z1Arr[idx] = if (nextZ1.isFinite() && abs(nextZ1) > 1e-24) nextZ1 else 0.0
            z2Arr[idx] = if (nextZ2.isFinite() && abs(nextZ2) > 1e-24) nextZ2 else 0.0
            y = out
        }

        val outFloat = y.toFloat()
        return if (activePlan.limiterEnabled) {
            DspFilterPlan.softLimit(outFloat)
        } else {
            if (outFloat.isFinite()) outFloat.coerceIn(-1.0f, 1.0f) else 0f
        }
    }

    /** Procesa un buffer intercalado (L, R, L, R...) in-place en 32-bit Float. */
    fun processInterleaved(buffer: FloatArray, frameCount: Int) {
        val activePlan = plan
        if (activePlan.isBypass) return
        val chCount = channelCount
        val total = (frameCount * chCount).coerceAtMost(buffer.size)
        var i = 0
        while (i < total) {
            val ch = i % chCount
            buffer[i] = processSample(ch, buffer[i], activePlan)
            i++
        }
    }
}
