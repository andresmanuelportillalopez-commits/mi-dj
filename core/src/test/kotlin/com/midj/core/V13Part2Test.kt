package com.midj.core

import com.midj.core.audio.YinPitchDetector
import com.midj.core.lyrics.KaraokeTimeline
import com.midj.core.lyrics.LrcParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Pruebas unitarias v1.3 Parte 2:
 *  - Algoritmo YIN (440 Hz -> A4, 261.63 Hz -> C4, 196 Hz -> G3, silencio -> null)
 *  - KaraokeTimeline: siguiente entrada, pausa vocal (> 4 s), marcadores de onda (> 6 s),
 *    offsetMs y barrido por palabra en LRC mejorado.
 */
class V13Part2Test {

    private fun sineWave(freqHz: Double, sampleRate: Int = 16_000, size: Int = 2048, amp: Float = 0.5f): FloatArray =
        FloatArray(size) { n -> (amp * sin(2.0 * PI * freqHz * n / sampleRate)).toFloat() }

    @Test fun yinDetecta440HzComoA4y261HzComoC4YSilencioComoNull() {
        // 440.0 Hz -> A4
        val resA4 = YinPitchDetector.detectFloat(sineWave(440.0), sampleRate = 16_000, sensitivityPercent = 65)
        assertNotNull(resA4.frequencyHz)
        assertEquals("A4", resA4.noteName)
        assertTrue("Frecuencia esperada ~440 Hz (fue ${resA4.frequencyHz})", abs(resA4.frequencyHz!! - 440f) < 1.5f)
        assertTrue("Afinación esperada >= 90% (fue ${resA4.tuningAccuracyPercent})", (resA4.tuningAccuracyPercent ?: 0) >= 90)

        // 261.63 Hz -> C4
        val resC4 = YinPitchDetector.detectFloat(sineWave(261.63), sampleRate = 16_000, sensitivityPercent = 65)
        assertNotNull(resC4.frequencyHz)
        assertEquals("C4", resC4.noteName)
        assertTrue("Frecuencia esperada ~261.63 Hz (fue ${resC4.frequencyHz})", abs(resC4.frequencyHz!! - 261.63f) < 1.5f)
        assertTrue("Afinación esperada >= 90% (fue ${resC4.tuningAccuracyPercent})", (resC4.tuningAccuracyPercent ?: 0) >= 90)

        // 196.0 Hz -> G3 (voz grave/media)
        val resG3 = YinPitchDetector.detectFloat(sineWave(196.0), sampleRate = 16_000, sensitivityPercent = 65)
        assertEquals("G3", resG3.noteName)

        // Silencio -> null
        val silent = YinPitchDetector.detectFloat(FloatArray(2048), sampleRate = 16_000, sensitivityPercent = 80)
        assertNull(silent.frequencyHz)
        assertNull(silent.noteName)
        assertNull(silent.tuningAccuracyPercent)
    }

    @Test fun karaokeTimelineCalculaSiguienteEntradaPausaVocalOffsetYBarridoPorPalabra() {
        val lrc = """
            [00:08.00]<00:08.00>Hola <00:10.00>mundo
            [00:12.00]
            [00:22.00]Segundo verso tras pausa larga
            [00:26.00]Verso final
        """.trimIndent()

        val parsed = LrcParser.parse(lrc)
        assertTrue(parsed.isSynced)
        assertEquals(4, parsed.lines.size)
        assertEquals(2, parsed.lines[0].words.size)

        // 1. Intro antes del primer verso (pos = 3s -> faltan 5s para 00:08.00)
        val intro = KaraokeTimeline.compute(parsed.lines, positionMs = 3_000L, trackDurationMs = 40_000L)
        assertEquals(-1, intro.activeIndex)
        assertEquals(5_000L, intro.nextEntryInMs)
        assertEquals(5_000L, intro.vocalPauseMs)
        assertTrue(intro.showLeadInDots)
        assertTrue("Debe marcar pausas > 6000 ms (intro y descanso 12s..22s)", intro.pauseMarkersMs.containsAll(listOf(0L, 12_000L)))

        // 2. Durante el primer verso con timestamps por palabra (pos = 10s -> inicio de "mundo", ~50% barrido)
        val firstLine = KaraokeTimeline.compute(parsed.lines, positionMs = 10_000L, trackDurationMs = 40_000L)
        assertEquals(0, firstLine.activeIndex)
        assertEquals(2_000L, firstLine.phraseElapsedMs)
        assertEquals(2_000L, firstLine.phraseRemainingMs)
        assertEquals(12_000L, firstLine.nextEntryInMs) // hasta 00:22.00 (salta línea vacía)
        assertEquals(10_000L, firstLine.vocalPauseMs)  // próxima pausa instrumental (12s..22s = 10s)
        assertTrue("Barrido en mitad del verso debe rondar 0.5 (fue ${firstLine.sweepFraction})", firstLine.sweepFraction in 0.40f..0.65f)

        // 3. Durante la pausa instrumental explícita (pos = 15s -> faltan 7s para 00:22.00)
        val inBreak = KaraokeTimeline.compute(parsed.lines, positionMs = 15_000L, trackDurationMs = 40_000L)
        assertEquals(1, inBreak.activeIndex)
        assertTrue(inBreak.showLeadInDots)
        assertEquals(7_000L, inBreak.nextEntryInMs)
        assertEquals(7_000L, inBreak.vocalPauseMs)

        // 4. Offset fino +500 ms adelanta el reloj efectivo de letras
        val shifted = KaraokeTimeline.compute(parsed.lines, positionMs = 21_600L, trackDurationMs = 40_000L, offsetMs = 500L)
        assertEquals(2, shifted.activeIndex)
        assertEquals(22_100L, shifted.effectivePositionMs)
    }

    @Test fun barridoKaraokeSecuencialRenglonPorRenglon() {
        // Caso 2 líneas envueltas: ej. "It must've been something you" (300px) + "said" (100px) -> total 400px
        val twoLines = floatArrayOf(300f, 100f)

        val at0 = KaraokeTimeline.computeLineFillPx(twoLines, 0f)
        assertEquals(0f, at0[0], 0.001f)
        assertEquals(0f, at0[1], 0.001f)

        // Al 50% (200px recorridos): la línea 1 aún va en 200/300px y la línea 2 debe estar estrictamente en 0px
        val at50 = KaraokeTimeline.computeLineFillPx(twoLines, 0.5f)
        assertEquals(200f, at50[0], 0.001f)
        assertEquals(0f, at50[1], 0.001f)

        // Al 75% (300px recorridos): la línea 1 termina (300px) y la línea 2 apenas está en 0px
        val at75 = KaraokeTimeline.computeLineFillPx(twoLines, 0.75f)
        assertEquals(300f, at75[0], 0.001f)
        assertEquals(0f, at75[1], 0.001f)

        // Al 87.5% (350px recorridos): línea 1 llena (300px) y línea 2 a la mitad (50px)
        val at875 = KaraokeTimeline.computeLineFillPx(twoLines, 0.875f)
        assertEquals(300f, at875[0], 0.001f)
        assertEquals(50f, at875[1], 0.001f)

        // Al 100%: ambas líneas completas
        val at100 = KaraokeTimeline.computeLineFillPx(twoLines, 1f)
        assertEquals(300f, at100[0], 0.001f)
        assertEquals(100f, at100[1], 0.001f)

        // Caso 3 líneas envueltas: [200px, 200px, 100px] = 500px; al 60% = 300px -> [200, 100, 0]
        val threeLines = KaraokeTimeline.computeLineFillPx(floatArrayOf(200f, 200f, 100f), 0.6f)
        assertEquals(200f, threeLines[0], 0.001f)
        assertEquals(100f, threeLines[1], 0.001f)
        assertEquals(0f, threeLines[2], 0.001f)
    }
}

