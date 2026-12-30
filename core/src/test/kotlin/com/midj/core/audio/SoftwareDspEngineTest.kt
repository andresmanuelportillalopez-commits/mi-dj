package com.midj.core.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pruebas unitarias v1.1.1 del motor DSP por software en 32-bit Float (Biquad IIR):
 *  1. Perfil Plano (0 dB): salida numéricamente igual a la entrada (sin NaN, sin Inf, sin ruido).
 *  2. Graves (+6 dB): aumenta la amplitud de una senoidal de 60 Hz mientras 4000 Hz queda estable.
 *  3. 15 bandas + aislamiento estéreo L/R: cero cruce entre canales.
 *  4. Limitador suave activo con señal saturada (+12 dB): todas las muestras quedan en [-1.0f, 1.0f] sin wrap-around.
 */
class SoftwareDspEngineTest {

    private fun sineBufferMono(freqHz: Double, sampleRate: Int, frames: Int, amplitude: Float = 0.25f): FloatArray =
        FloatArray(frames) { n ->
            (amplitude * sin(2.0 * PI * freqHz * n / sampleRate)).toFloat()
        }

    private fun rms(samples: FloatArray, skipInitial: Int = 2000): Double {
        var sumSq = 0.0
        var count = 0
        for (i in skipInitial until samples.size) {
            val v = samples[i].toDouble()
            sumSq += v * v
            count++
        }
        return sqrt(sumSq / count.coerceAtLeast(1))
    }

    @Test fun perfilPlanoEsTransparenteSinRuidoNiNaN() {
        val sr = 48_000
        val frames = 4096
        val input = sineBufferMono(440.0, sr, frames, amplitude = 0.5f)

        // 1) Plano sin limitador → bypass exacto bit a bit
        val engineNoLim = SoftwareDspEngine()
        engineNoLim.configure(sr, channelCount = 1)
        engineNoLim.updateConfig(DspMath.fromPreset(DspPreset.FLAT, enabled = true, limiterEnabled = false))
        assertTrue(engineNoLim.plan.isBypass)

        val outNoLim = input.copyOf()
        engineNoLim.processInterleaved(outNoLim, frames)
        for (i in input.indices) {
            assertTrue(outNoLim[i].isFinite())
            assertEquals(input[i], outNoLim[i], 1e-6f)
        }

        // 2) Plano CON limitador activo por debajo de -1 dBFS (amplitud 0.5f < 0.89f) → igual a la entrada
        val engineWithLim = SoftwareDspEngine()
        engineWithLim.configure(sr, channelCount = 1)
        engineWithLim.updateConfig(DspMath.fromPreset(DspPreset.FLAT, enabled = true, limiterEnabled = true))
        val outWithLim = input.copyOf()
        engineWithLim.processInterleaved(outWithLim, frames)
        for (i in input.indices) {
            assertTrue(outWithLim[i].isFinite())
            assertEquals(input[i], outWithLim[i], 1e-5f)
        }
    }

    @Test fun subirGravesAumenta60HzYMantieneEstable4000Hz() {
        val sr = 48_000
        val frames = 8192

        val engine = SoftwareDspEngine()
        engine.configure(sr, channelCount = 1)
        engine.updateConfig(
            DspConfig(
                enabled = true,
                preset = DspPreset.CUSTOM,
                preampDb = 0f,
                bassDb = 6.0f,
                trebleDb = 0f,
                limiterEnabled = true,
                bandGainsDb = DspPreset.FLAT.bandGainsDb,
            )
        )

        // Senoidal 60 Hz → debe amplificarse claramente (~ +4.5 a +6 dB, factor > 1.6x)
        val lowIn = sineBufferMono(60.0, sr, frames, amplitude = 0.2f)
        val lowOut = lowIn.copyOf()
        engine.processInterleaved(lowOut, frames)
        val lowRatio = rms(lowOut) / rms(lowIn)
        assertTrue("60 Hz debe amplificarse con Bass +6 dB (ratio=$lowRatio)", lowRatio > 1.55)

        // Senoidal 4000 Hz → debe permanecer estable (~ 1.0x ± 3%)
        engine.resetStates()
        val highIn = sineBufferMono(4000.0, sr, frames, amplitude = 0.2f)
        val highOut = highIn.copyOf()
        engine.processInterleaved(highOut, frames)
        val highRatio = rms(highOut) / rms(highIn)
        assertTrue("4000 Hz debe permanecer estable (ratio=$highRatio)", highRatio in 0.97..1.03)
    }

    @Test fun bandasEstereoIndependientesYSinCruce() {
        val sr = 48_000
        val frames = 4096
        val engine = SoftwareDspEngine()
        engine.configure(sr, channelCount = 2)

        val bands = DspPreset.FLAT.bandGainsDb.toMutableList()
        bands[8] = 6.0f // 1000 Hz +6 dB
        engine.updateConfig(
            DspConfig(
                enabled = true,
                preset = DspPreset.CUSTOM,
                preampDb = 0f,
                bassDb = 0f,
                trebleDb = 0f,
                limiterEnabled = false,
                bandGainsDb = bands,
            )
        )

        // Canal L = senoidal 1000 Hz, Canal R = silencio absoluto (0f)
        val stereo = FloatArray(frames * 2)
        for (n in 0 until frames) {
            stereo[n * 2] = (0.25 * sin(2.0 * PI * 1000.0 * n / sr)).toFloat()
            stereo[n * 2 + 1] = 0f
        }
        engine.processInterleaved(stereo, frames)

        var maxRight = 0f
        var sumSqLeft = 0.0
        for (n in 1000 until frames) {
            val l = stereo[n * 2]
            val r = stereo[n * 2 + 1]
            assertTrue(l.isFinite() && r.isFinite())
            sumSqLeft += l * l
            if (abs(r) > maxRight) maxRight = abs(r)
        }
        val leftRms = sqrt(sumSqLeft / (frames - 1000))
        val expectedInputRms = 0.25 / sqrt(2.0)
        assertTrue("1000 Hz en L debe subir ~+6 dB", leftRms / expectedInputRms > 1.8)
        assertEquals("Canal R en silencio debe permanecer exactamente en 0 (cero cruce)", 0f, maxRight, 0f)
    }

    @Test fun limitadorSuaveProtegeSenalSaturadaMas12dBSinWrapAround() {
        val sr = 48_000
        val frames = 4096
        val engine = SoftwareDspEngine()
        engine.configure(sr, channelCount = 2)

        // +12 dB preamp + +6 dB bass + preset Bass Boost → señal brutalmente saturada
        engine.updateConfig(
            DspConfig(
                enabled = true,
                preset = DspPreset.BASS_BOOST,
                preampDb = 12.0f,
                bassDb = 6.0f,
                trebleDb = 4.0f,
                limiterEnabled = true,
                bandGainsDb = DspPreset.BASS_BOOST.bandGainsDb,
            )
        )

        val stereo = FloatArray(frames * 2)
        for (n in 0 until frames) {
            val s = (0.95 * sin(2.0 * PI * 80.0 * n / sr)).toFloat()
            stereo[n * 2] = s
            stereo[n * 2 + 1] = -s
        }
        engine.processInterleaved(stereo, frames)

        var peak = 0f
        for (i in stereo.indices) {
            val v = stereo[i]
            assertTrue("Ninguna muestra puede ser NaN/Inf", v.isFinite())
            assertTrue("Muestra $v fuera de [-1.0, 1.0]", v in -1.0f..1.0f)
            if (abs(v) > peak) peak = abs(v)
        }
        assertTrue("Debe comprimir cerca del techo sin colapsar a 0", peak in 0.90f..1.0f)

        // Verificar que la conversión a PCM 16-bit nunca hace wrap-around
        val pcm16 = ShortArray(stereo.size) { idx ->
            (stereo[idx] * 32767f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        for (n in 500 until frames) {
            val l = pcm16[n * 2]
            val r = pcm16[n * 2 + 1]
            // L y R tienen signos opuestos (o ambos 0) — si hubiera wrap-around el signo se invertiría bruscamente.
            if (abs(l.toInt()) > 5000 && abs(r.toInt()) > 5000) {
                assertTrue("Signo invertido sugiere wrap-around: L=$l, R=$r", (l > 0 && r < 0) || (l < 0 && r > 0))
            }
        }
    }
}
