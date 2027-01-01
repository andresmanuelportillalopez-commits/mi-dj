package com.midj.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Instantánea DSP de un bloque de audio de la canción (~30 ms).
 *
 * @property timestampMs Marca de tiempo monotónica (ms) en la que se produjo el análisis.
 * @property chroma12 Vector normalizado (`0f..1f`) de 12 clases de tono:
 *           `0=C, 1=C#, 2=D, 3=D#, 4=E, 5=F, 6=F#, 7=G, 8=G#, 9=A, 10=A#, 11=B`.
 * @property vocalActivity Actividad vocal estimada (`0f..1f`) en la banda `300 Hz – 3400 Hz`.
 * @property dominantPitchClasses Hasta 4 clases de tono dominantes de la armonía actual.
 */
data class SongAudioFrame(
    val timestampMs: Long,
    val chroma12: FloatArray,
    val vocalActivity: Float,
    val dominantPitchClasses: List<Int> = emptyList(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SongAudioFrame) return false
        return timestampMs == other.timestampMs &&
            vocalActivity == other.vocalActivity &&
            dominantPitchClasses == other.dominantPitchClasses &&
            chroma12.contentEquals(other.chroma12)
    }

    override fun hashCode(): Int {
        var r = timestampMs.hashCode()
        r = 31 * r + chroma12.contentHashCode()
        r = 31 * r + vocalActivity.hashCode()
        r = 31 * r + dominantPitchClasses.hashCode()
        return r
    }
}

/**
 * Analizador DSP puro en `:core` (sin dependencias Android) para la señal de la canción:
 *  - Remuestrea linealmente desde 44.1 / 48 / 96 kHz a `16,000 Hz` manteniendo continuidad de fase.
 *  - Aplica filtro pasabanda vocal (`300 Hz – 3400 Hz`, cascada biquad HP + LP) para atenuar
 *    bombo/subgraves y platillos antes de calcular el VAD vocal.
 *  - Calcula **VAD vocal** (`0f..1f`) combinando energía RMS en banda vocal, relación banda/total
 *    y tasa de cruces por cero (ZCR) característica de voz humana cada `30 ms` (`480` muestras).
 *  - Calcula **Cromagrama de 12 clases de tono** (`C..B`) mediante banco de filtros Goertzel
 *    sobre 4 octavas armónicas (`C2`–`B5`, 48 semitonos exactos sobre ventana Hann de `2048` muestras).
 */
class SongAudioAnalyzer {

    companion object {
        const val TARGET_SAMPLE_RATE = 16_000
        const val WINDOW_SIZE = 2048 // 128 ms a 16 kHz (alta resolución en C2–B5)
        const val HOP_SIZE = 480     // 30 ms a 16 kHz (~33.3 fps)
        private const val FIRST_MIDI = 36 // C2 (~65.41 Hz)
        private const val LAST_MIDI = 83  // B5 (~987.77 Hz)
        private const val NOTE_COUNT = LAST_MIDI - FIRST_MIDI + 1 // 48 semitonos (4 octavas)
    }

    // Ventana Hann precomputada (cero GC por frame)
    private val hann = FloatArray(WINDOW_SIZE) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (WINDOW_SIZE - 1))).toFloat()
    }

    // Banco Goertzel precomputado: 48 semitonos de C2 (36) a B5 (83) a 16 kHz
    private val goertzelCoeff = FloatArray(NOTE_COUNT)
    private val goertzelPitchClass = IntArray(NOTE_COUNT)
    private val goertzelOctaveWeight = FloatArray(NOTE_COUNT)

    // Biquad pasabanda vocal a 16 kHz: High-Pass 300 Hz + Low-Pass 3400 Hz (Q = 0.7071)
    private val hpCoeffs: BiquadCoeffs
    private val lpCoeffs: BiquadCoeffs
    private val hpState = BiquadState()
    private val lpState = BiquadState()

    // Búfer deslizante de entrada (crudo a 16 kHz para cromagrama y filtrado vocal para VAD)
    private val rawRing = FloatArray(WINDOW_SIZE)
    private val vocalRing = FloatArray(WINDOW_SIZE)
    private var ringWrite = 0
    private var totalWritten = 0
    private var sinceLastHop = 0

    // Re-muestreo continuo entre bloques
    private var resamplePhase = 0.0
    private var lastInputSample = 0f
    private var hasLastInputSample = false

    // Suavizado temporal suave para VAD y cromagrama
    private var smoothVad = 0f
    private val smoothChroma = FloatArray(12)

    // Arreglos de trabajo reutilizables (evitan presión de GC en Dispatchers.Default)
    private val windowedRaw = FloatArray(WINDOW_SIZE)
    private val pitchClassEnergy = DoubleArray(12)

    init {
        for (idx in 0 until NOTE_COUNT) {
            val midi = FIRST_MIDI + idx
            val freqHz = 440.0 * 2.0.pow((midi - 69) / 12.0)
            val omega = 2.0 * PI * freqHz / TARGET_SAMPLE_RATE
            goertzelCoeff[idx] = (2.0 * cos(omega)).toFloat()
            goertzelPitchClass[idx] = ((midi % 12) + 12) % 12
            val octave = (midi / 12) - 1
            // Mayor peso en octavas vocales y armónicas principales (3 y 4)
            goertzelOctaveWeight[idx] = when (octave) {
                3, 4 -> 1.0f
                5 -> 0.82f
                else -> 0.75f
            }
        }
        hpCoeffs = designHighPass(300.0, TARGET_SAMPLE_RATE.toDouble(), 0.70710678)
        lpCoeffs = designLowPass(3400.0, TARGET_SAMPLE_RATE.toDouble(), 0.70710678)
    }

    fun reset() {
        rawRing.fill(0f)
        vocalRing.fill(0f)
        ringWrite = 0
        totalWritten = 0
        sinceLastHop = 0
        resamplePhase = 0.0
        lastInputSample = 0f
        hasLastInputSample = false
        hpState.reset()
        lpState.reset()
        smoothVad = 0f
        smoothChroma.fill(0f)
    }

    /**
     * Alimenta un bloque PCM mono (`Mid = (L + R) / 2`) en `[-1f, 1f]` y devuelve 0 o más
     * [SongAudioFrame] emitidos cada `30 ms` (`480` muestras a 16 kHz).
     */
    fun feed(
        monoSamples: FloatArray,
        inputSampleRate: Int,
        timestampMs: Long,
        count: Int = monoSamples.size,
    ): List<SongAudioFrame> {
        val n = count.coerceIn(0, monoSamples.size)
        if (n == 0 || inputSampleRate <= 0) return emptyList()

        val emitted = ArrayList<SongAudioFrame>(2)
        if (inputSampleRate == TARGET_SAMPLE_RATE) {
            for (i in 0 until n) {
                push16kSample(monoSamples[i], timestampMs, emitted)
            }
        } else {
            val step = inputSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
            var pos = resamplePhase
            while (pos < n) {
                val i0 = pos.toInt()
                val frac = (pos - i0).toFloat()
                val s0 = if (i0 == 0 && !hasLastInputSample) {
                    monoSamples[0]
                } else if (i0 < 0) {
                    lastInputSample
                } else {
                    monoSamples[i0]
                }
                val s1 = if (i0 + 1 < n) monoSamples[i0 + 1] else monoSamples[n - 1]
                val interp = s0 + (s1 - s0) * frac
                push16kSample(interp, timestampMs, emitted)
                pos += step
            }
            resamplePhase = pos - n
            lastInputSample = monoSamples[n - 1]
            hasLastInputSample = true
        }
        return emitted
    }

    /**
     * Análisis directo de una ventana de audio ya a `16,000 Hz` (útil para pruebas determinísticas).
     * No depende de suavizado previo.
     */
    fun analyzeWindow(mono16k: FloatArray, timestampMs: Long = 0L): SongAudioFrame {
        val len = mono16k.size.coerceAtMost(WINDOW_SIZE)
        val localHp = BiquadState()
        val localLp = BiquadState()
        var bandSumSq = 0.0
        var fullSumSq = 0.0
        var zeroCrossings = 0
        var prevVocal = 0f

        windowedRaw.fill(0f)
        for (i in 0 until len) {
            val s = mono16k[i]
            val v = localLp.process(localHp.process(s, hpCoeffs), lpCoeffs)
            fullSumSq += (s * s).toDouble()
            bandSumSq += (v * v).toDouble()
            if (i > 0 && ((v >= 0f && prevVocal < 0f) || (v < 0f && prevVocal >= 0f))) {
                zeroCrossings++
            }
            prevVocal = v
            windowedRaw[i] = s * hann[i]
        }

        val chroma = computeChromaFromWindowed(windowedRaw)
        val fullRms = if (len > 0) sqrt(fullSumSq / len).toFloat() else 0f
        val bandRms = if (len > 0) sqrt(bandSumSq / len).toFloat() else 0f
        val zcr = if (len > 1) zeroCrossings.toFloat() / (len - 1) else 0f
        val vad = computeVadScore(bandRms, fullRms, zcr, chroma)
        return SongAudioFrame(
            timestampMs = timestampMs,
            chroma12 = chroma,
            vocalActivity = vad,
            dominantPitchClasses = extractDominantClasses(chroma),
        )
    }

    private fun push16kSample(sample: Float, timestampMs: Long, emitted: MutableList<SongAudioFrame>) {
        val clean = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
        val vocal = lpState.process(hpState.process(clean, hpCoeffs), lpCoeffs)

        rawRing[ringWrite] = clean
        vocalRing[ringWrite] = vocal
        ringWrite = (ringWrite + 1) % WINDOW_SIZE
        if (totalWritten < WINDOW_SIZE) totalWritten++
        sinceLastHop++

        if (sinceLastHop >= HOP_SIZE && totalWritten >= WINDOW_SIZE / 2) {
            sinceLastHop = 0
            emitted.add(computeCurrentFrame(timestampMs))
        }
    }

    private fun computeCurrentFrame(timestampMs: Long): SongAudioFrame {
        // 1. Reconstruir ventana cronológica y aplicar ventana Hann para Goertzel
        for (i in 0 until WINDOW_SIZE) {
            val idx = (ringWrite + i) % WINDOW_SIZE
            windowedRaw[i] = rawRing[idx] * hann[i]
        }
        val rawChroma = computeChromaFromWindowed(windowedRaw)

        // Suavizado ligero del cromagrama (ataque rápido, decaimiento suave)
        val outChroma = FloatArray(12)
        for (c in 0 until 12) {
            val prev = smoothChroma[c]
            val target = rawChroma[c]
            val alpha = if (target > prev) 0.55f else 0.35f
            val v = prev + (target - prev) * alpha
            smoothChroma[c] = v
            outChroma[c] = v
        }

        // 2. VAD sobre el último hop de 30 ms (480 muestras) en banda vocal 300..3400 Hz
        var bandSumSq = 0.0
        var fullSumSq = 0.0
        var zc = 0
        var prevVocal = 0f
        val start = (ringWrite - HOP_SIZE + WINDOW_SIZE) % WINDOW_SIZE
        for (i in 0 until HOP_SIZE) {
            val idx = (start + i) % WINDOW_SIZE
            val s = rawRing[idx]
            val v = vocalRing[idx]
            fullSumSq += (s * s).toDouble()
            bandSumSq += (v * v).toDouble()
            if (i > 0 && ((v >= 0f && prevVocal < 0f) || (v < 0f && prevVocal >= 0f))) {
                zc++
            }
            prevVocal = v
        }
        val fullRms = sqrt(fullSumSq / HOP_SIZE).toFloat()
        val bandRms = sqrt(bandSumSq / HOP_SIZE).toFloat()
        val zcr = zc.toFloat() / (HOP_SIZE - 1)

        val instVad = computeVadScore(bandRms, fullRms, zcr, outChroma)
        val vadAlpha = if (instVad > smoothVad) 0.45f else 0.25f
        smoothVad = (smoothVad + (instVad - smoothVad) * vadAlpha).coerceIn(0f, 1f)

        return SongAudioFrame(
            timestampMs = timestampMs,
            chroma12 = outChroma,
            vocalActivity = smoothVad,
            dominantPitchClasses = extractDominantClasses(outChroma),
        )
    }

    private fun computeChromaFromWindowed(x: FloatArray): FloatArray {
        pitchClassEnergy.fill(0.0)
        for (idx in 0 until NOTE_COUNT) {
            val coeff = goertzelCoeff[idx]
            var sPrev = 0f
            var sPrev2 = 0f
            for (i in 0 until WINDOW_SIZE) {
                val s = x[i] + coeff * sPrev - sPrev2
                sPrev2 = sPrev
                sPrev = s
            }
            // Potencia Goertzel: sPrev^2 + sPrev2^2 - coeff * sPrev * sPrev2
            val power = (sPrev.toDouble() * sPrev + sPrev2.toDouble() * sPrev2 - coeff.toDouble() * sPrev * sPrev2)
                .coerceAtLeast(0.0)
            val mag = sqrt(power) * goertzelOctaveWeight[idx]
            pitchClassEnergy[goertzelPitchClass[idx]] += mag
        }

        var maxVal = 0.0
        for (c in 0 until 12) {
            if (pitchClassEnergy[c] > maxVal) maxVal = pitchClassEnergy[c]
        }
        val chroma = FloatArray(12)
        if (maxVal < 1.5) {
            // Piso de ruido / silencio: vector en ceros
            return chroma
        }
        for (c in 0 until 12) {
            chroma[c] = (pitchClassEnergy[c] / maxVal).toFloat().coerceIn(0f, 1f)
        }
        return chroma
    }

    private fun computeVadScore(
        bandRms: Float,
        fullRms: Float,
        zcr: Float,
        chroma: FloatArray,
    ): Float {
        if (bandRms < 0.008f) return 0f

        // 1. Energía normalizada en banda vocal 300–3400 Hz
        val energyScore = ((bandRms - 0.008f) / 0.14f).coerceIn(0f, 1f)

        // 2. Relación energía vocal / banda completa (distingue voz de puro sub-bajo)
        val bandRatio = (bandRms / (fullRms + 1e-4f)).coerceIn(0f, 1f)
        val ratioScore = ((bandRatio - 0.18f) / 0.55f).coerceIn(0f, 1f)

        // 3. Tasa de cruces por cero típica de voz cantada en 300–3400 Hz (0.04..0.34 a 16 kHz)
        val zcrScore = when {
            zcr in 0.04f..0.32f -> 1f
            zcr < 0.04f -> (zcr / 0.04f).coerceIn(0f, 1f)
            else -> (1f - (zcr - 0.32f) / 0.25f).coerceIn(0f, 1f)
        }

        // 4. Armonicidad: diferencia entre picos del cromagrama y su media (ruido blanco tiene cromagrama plano)
        var sum = 0f
        var max = 0f
        for (c in chroma) {
            sum += c
            if (c > max) max = c
        }
        val mean = sum / 12f
        val harmonicPeakiness = if (max > 0.05f) ((max - mean) / max).coerceIn(0f, 1f) else 0f

        return (energyScore * (0.45f + 0.25f * ratioScore + 0.15f * zcrScore + 0.15f * harmonicPeakiness))
            .coerceIn(0f, 1f)
    }

    private fun extractDominantClasses(chroma: FloatArray): List<Int> {
        val candidates = ArrayList<Pair<Int, Float>>(12)
        for (i in 0 until 12) {
            if (chroma[i] >= 0.35f) candidates.add(i to chroma[i])
        }
        candidates.sortByDescending { it.second }
        return candidates.take(4).map { it.first }
    }

    // ---------- Biquad ligero interno (Direct Form II Transposed) ----------
    private data class BiquadCoeffs(
        val b0: Float,
        val b1: Float,
        val b2: Float,
        val a1: Float,
        val a2: Float,
    )

    private class BiquadState {
        private var z1 = 0f
        private var z2 = 0f

        fun process(x: Float, c: BiquadCoeffs): Float {
            val y = c.b0 * x + z1
            z1 = c.b1 * x - c.a1 * y + z2
            z2 = c.b2 * x - c.a2 * y
            return y
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }
    }

    private fun designHighPass(fc: Double, fs: Double, q: Double): BiquadCoeffs {
        val w0 = 2.0 * PI * fc / fs
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        return BiquadCoeffs(
            b0 = (((1.0 + cosW0) / 2.0) / a0).toFloat(),
            b1 = (-(1.0 + cosW0) / a0).toFloat(),
            b2 = (((1.0 + cosW0) / 2.0) / a0).toFloat(),
            a1 = ((-2.0 * cosW0) / a0).toFloat(),
            a2 = ((1.0 - alpha) / a0).toFloat(),
        )
    }

    private fun designLowPass(fc: Double, fs: Double, q: Double): BiquadCoeffs {
        val w0 = 2.0 * PI * fc / fs
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val a0 = 1.0 + alpha
        return BiquadCoeffs(
            b0 = (((1.0 - cosW0) / 2.0) / a0).toFloat(),
            b1 = ((1.0 - cosW0) / a0).toFloat(),
            b2 = (((1.0 - cosW0) / 2.0) / a0).toFloat(),
            a1 = ((-2.0 * cosW0) / a0).toFloat(),
            a2 = ((1.0 - alpha) / a0).toFloat(),
        )
    }
}
