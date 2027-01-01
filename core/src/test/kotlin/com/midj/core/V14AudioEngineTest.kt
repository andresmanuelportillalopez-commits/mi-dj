package com.midj.core

import com.midj.core.audio.AutoSyncEstimator
import com.midj.core.audio.ElasticSweepCalculator
import com.midj.core.audio.HarmonicMatchState
import com.midj.core.audio.HarmonicVocalComparator
import com.midj.core.audio.SongAudioAnalyzer
import com.midj.core.audio.SongAudioFrame
import com.midj.core.audio.YinPitchResult
import com.midj.core.lyrics.LrcLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * Pruebas unitarias Pulsar v1.4 — Motor de Audio DSP Unificado (0 % IA, 100 % offline):
 *  1. Cromagrama de senoide pura 440 Hz -> pico máximo en clase de tono A (índice 9) + VAD vocal activo.
 *  2. Comparador armónico (compensado por latencia): voz A4 sobre canción con energía en A -> >= 85 %
 *     (EN_TONO); voz D#4 (tritono) -> baja afinación (DESAFINADO).
 *  3. Detector de quiebres vocales ("Gallos"): salto >= 6 semitonos en 50 ms con caída de confianza
 *     -> vocalBreakDetected == true (con enfriamiento 600 ms); vibrato suave ±0.5 semitonos -> false.
 *  4. Barrido elástico (VAD): siempre monótono creciente, acotado en 0f..1f y converge a 1.0f al final.
 *  5. AutoSyncEstimator: estima desfase claro (>= 300 ms) por correlación cruzada tras >= 10 s.
 */
class V14AudioEngineTest {

    private fun sineWave(
        freqHz: Double,
        sampleRate: Int = SongAudioAnalyzer.TARGET_SAMPLE_RATE,
        size: Int = SongAudioAnalyzer.WINDOW_SIZE,
        amp: Float = 0.5f,
    ): FloatArray = FloatArray(size) { n ->
        (amp * sin(2.0 * PI * freqHz * n / sampleRate)).toFloat()
    }

    @Test fun cromagrama440HzTienePicoMaximoEnClaseAYResamplea48kHz() {
        val analyzer = SongAudioAnalyzer()

        // 1. Análisis directo a 16 kHz con 440 Hz (A4 -> índice 9)
        val frame16k = analyzer.analyzeWindow(sineWave(440.0, sampleRate = 16_000, size = 2048), timestampMs = 100L)
        val peakIndex16k = frame16k.chroma12.indices.maxByOrNull { frame16k.chroma12[it] } ?: -1
        assertEquals("Senoide de 440 Hz debe tener pico máximo en A (índice 9)", 9, peakIndex16k)
        assertEquals(1.0f, frame16k.chroma12[9], 0.001f)
        assertTrue("Actividad vocal en 440 Hz debe ser > 0.3 (fue ${frame16k.vocalActivity})", frame16k.vocalActivity > 0.3f)
        assertTrue("Clase 9 debe estar entre las notas dominantes", frame16k.dominantPitchClasses.contains(9))

        // 2. Streaming con remuestreo desde 48 kHz (tasa típica de ExoPlayer)
        analyzer.reset()
        val block48k = sineWave(440.0, sampleRate = 48_000, size = 9_600) // 200 ms a 48 kHz
        val frames = analyzer.feed(block48k, inputSampleRate = 48_000, timestampMs = 200L)
        assertTrue("Debe emitir al menos un SongAudioFrame", frames.isNotEmpty())
        val last = frames.last()
        val peakIndex48k = last.chroma12.indices.maxByOrNull { last.chroma12[it] } ?: -1
        assertEquals("Remuestreo 48 kHz -> 16 kHz debe mantener pico en A (índice 9)", 9, peakIndex48k)
    }

    @Test fun comparadorArmonicoPremiaA4SobreAYCastigaTritonoDSharp4ConCompensacionBluetooth() {
        val comparator = HarmonicVocalComparator()

        // Canción con energía fuerte en A (índice 9) hace 160 ms (t = 1000 ms), y silencio armónico diferente en t = 1160 ms
        val chromaA = FloatArray(12).apply { this[9] = 1.0f; this[4] = 0.65f } // A + E (quinta)
        val chromaOther = FloatArray(12).apply { this[0] = 1.0f } // C en el presente (todavía en camino por Bluetooth)
        comparator.pushSongFrame(SongAudioFrame(timestampMs = 1000L, chroma12 = chromaA, vocalActivity = 0.8f))
        comparator.pushSongFrame(SongAudioFrame(timestampMs = 1160L, chroma12 = chromaOther, vocalActivity = 0.8f))

        // Voz en A4 (MIDI 69, pitch class 9) evaluada en t = 1160 ms con compensación Bluetooth de 160 ms -> compara con t = 1000 ms (A)
        val voiceA4 = YinPitchResult(
            frequencyHz = 440f,
            noteName = "A4",
            midiNote = 69,
            continuousMidi = 69.05f,
            centsOffset = 5f,
            tuningAccuracyPercent = 90,
            rms = 0.45f,
            confidence = 0.92f,
        )
        val matchA = comparator.evaluate(voiceA4, nowMs = 1160L, latencyMs = 160L)
        assertTrue("Debe haberse comparado con el cromagrama de la canción", matchA.comparedWithSong)
        assertNotNull(matchA.harmonicAccuracyPercent)
        assertTrue(
            "Voz A4 sobre energía en A debe dar afinación >= 85% (fue ${matchA.harmonicAccuracyPercent}%)",
            matchA.harmonicAccuracyPercent!! >= 85,
        )
        assertEquals(HarmonicMatchState.EN_TONO, matchA.matchState)

        // Voz en D#4 (MIDI 63, pitch class 3 = tritono respecto a A) sobre la misma canción en A -> baja afinación
        val voiceDSharp4 = YinPitchResult(
            frequencyHz = 311.13f,
            noteName = "D#4",
            midiNote = 63,
            continuousMidi = 63.0f,
            centsOffset = 0f,
            tuningAccuracyPercent = 100,
            rms = 0.45f,
            confidence = 0.90f,
        )
        val clash = comparator.evaluate(voiceDSharp4, nowMs = 1160L, latencyMs = 160L)
        assertNotNull(clash.harmonicAccuracyPercent)
        assertTrue(
            "Voz D#4 (tritono) sobre canción en A debe dar baja afinación < 40% (fue ${clash.harmonicAccuracyPercent}%)",
            clash.harmonicAccuracyPercent!! < 40,
        )
        assertEquals(HarmonicMatchState.DESAFINADO, clash.matchState)
    }

    @Test fun detectorDeGallosDetectaSaltoBruscoYIgnoraVibratoSuaveYRespetaEnfriamiento() {
        val comparator = HarmonicVocalComparator()
        val chromaA = FloatArray(12).apply { this[9] = 1.0f }
        comparator.pushSongFrame(SongAudioFrame(timestampMs = 500L, chroma12 = chromaA, vocalActivity = 0.8f))

        // 1. Vibrato suave de ±0.5 semitonos alrededor de A4 (MIDI 69) con alta confianza -> NO es gallo
        val vibratoSeq = listOf(69.0f, 69.4f, 68.6f, 69.3f, 68.8f, 69.0f)
        var t = 1000L
        for (m in vibratoSeq) {
            val res = comparator.evaluate(
                pitch = YinPitchResult(
                    frequencyHz = 440f,
                    noteName = "A4",
                    midiNote = 69,
                    continuousMidi = m,
                    centsOffset = (m - 69f) * 100f,
                    tuningAccuracyPercent = 85,
                    rms = 0.40f,
                    confidence = 0.88f,
                ),
                nowMs = t,
                latencyMs = 40L,
            )
            assertFalse("Vibrato suave ±0.5 semitonos nunca debe disparar quiebre", res.vocalBreakDetected)
            t += 50L
        }

        // 2. Salto repentino de +6.5 semitonos en 50 ms con caída brusca de confianza YIN y RMS activo -> GALLO = true
        val crack = comparator.evaluate(
            pitch = YinPitchResult(
                frequencyHz = 640f,
                noteName = "D#5",
                midiNote = 75,
                continuousMidi = 75.5f,
                centsOffset = 50f,
                tuningAccuracyPercent = 10,
                rms = 0.38f,
                confidence = 0.52f, // caída desde 0.88 -> 0.52 (-0.36)
            ),
            nowMs = t,
            latencyMs = 40L,
        )
        assertTrue("Salto >= 6 semitonos en 50 ms con caída de confianza debe detectar quiebre vocal", crack.vocalBreakDetected)

        // 3. Dentro del enfriamiento de 600 ms (t + 100 ms) NO debe volver a disparar
        val duringCooldown = comparator.evaluate(
            pitch = YinPitchResult(
                frequencyHz = 440f,
                noteName = "A4",
                midiNote = 69,
                continuousMidi = 69.0f,
                centsOffset = 0f,
                tuningAccuracyPercent = 90,
                rms = 0.40f,
                confidence = 0.40f,
            ),
            nowMs = t + 100L,
            latencyMs = 40L,
        )
        assertFalse("Durante enfriamiento de 600 ms no debe parpadear otro quiebre", duringCooldown.vocalBreakDetected)
    }

    @Test fun barridoElasticoEsSiempreMonotonoAcotadoYConvergeAUno() {
        val calc = ElasticSweepCalculator()
        val lineDurMs = 4_000L
        var prev = 0f
        var sawFasterThanLinear = false
        var sawSlowerThanLinear = false

        // Simular una línea de 4 segundos en pasos de 33 ms alternando voz intensa y micro-pausas
        var posMs = 0L
        while (posMs <= lineDurMs) {
            val baseFrac = (posMs.toFloat() / lineDurMs.toFloat()).coerceIn(0f, 1f)
            val vad = when {
                posMs in 200L..1200L -> 1.0f   // voz activa -> acelera hasta 1.35x
                posMs in 1500L..2700L -> 0.0f  // micro-pausa -> frena suavemente hasta 0.60x
                else -> 0.65f
            }
            val p = calc.update(
                lineIndex = 0,
                baseFraction = baseFrac,
                positionMs = posMs,
                lineDurationMs = lineDurMs,
                vocalActivity = vad,
                enabled = true,
            )
            assertTrue("El progreso debe estar acotado en 0..1 (fue $p)", p in 0f..1f)
            assertTrue("El barrido debe ser estrictamente monótono creciente ($p < $prev)", p >= prev - 1e-6f)
            if (posMs in 600L..1100L && p > baseFrac + 0.01f) sawFasterThanLinear = true
            if (posMs in 2200L..2700L && p < baseFrac - 0.005f) sawSlowerThanLinear = true
            prev = p
            posMs += 33L
        }

        // Asegurar convergencia exacta a 1.0f al final de la línea
        val finalP = calc.update(0, 1.0f, lineDurMs, lineDurMs, vocalActivity = 0.0f, enabled = true)
        assertEquals(1.0f, finalP, 0.001f)
        assertTrue("Debe acelerar ligeramente cuando hay voz activa", sawFasterThanLinear)
        assertTrue("Debe frenar suavemente en micro-pausas", sawSlowerThanLinear)
    }

    @Test fun autoSyncEstimatorDetectaDesfaseClaroTrasDiezSegundos() {
        val estimator = AutoSyncEstimator()
        // LRC con frases cada 4 segundos (2s cantando + 2s silencio explícito)
        val lines = listOf(
            LrcLine(2_000L, "Primera frase"),
            LrcLine(4_000L, ""),
            LrcLine(6_000L, "Segunda frase"),
            LrcLine(8_000L, ""),
            LrcLine(10_000L, "Tercera frase"),
            LrcLine(12_000L, ""),
            LrcLine(14_000L, "Cuarta frase"),
            LrcLine(16_000L, ""),
        )

        // La voz real en el audio entra 600 ms ANTES que las marcas LRC -> se necesita offset +600 ms
        val trueShiftMs = 600L
        var suggestion = estimator.observe(1L, 0L, 0f, lines, 0L, 20_000L)
        for (posMs in 100L..15_000L step 100L) {
            val shifted = posMs + trueShiftMs
            val inSungWindow = (shifted in 2_000L..4_000L) ||
                (shifted in 6_000L..8_000L) ||
                (shifted in 10_000L..12_000L) ||
                (shifted in 14_000L..16_000L)
            val vad = if (inSungWindow) 0.9f else 0.05f
            suggestion = estimator.observe(1L, posMs, vad, lines, 0L, 20_000L)
        }
        assertNotNull("Debe sugerir ajuste tras >= 10 s con desfase de 600 ms", suggestion)
        assertTrue(
            "El ajuste sugerido debe estar cerca de +600 ms (fue ${suggestion!!.suggestedDeltaMs} ms)",
            suggestion.suggestedDeltaMs in 400L..800L,
        )
    }
}
