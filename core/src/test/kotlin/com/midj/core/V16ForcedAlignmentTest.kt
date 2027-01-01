package com.midj.core

import com.midj.core.lyrics.CtcViterbiAligner
import com.midj.core.lyrics.KaraokeTimeline
import com.midj.core.lyrics.LrcLine
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LrcWord
import com.midj.core.lyrics.TimedWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias Pulsar v1.6 Parte 2:
 *  1. `CtcViterbiAligner` con matriz sintética `logProbs` de 3 palabras separadas por una pausa real
 *     -> recupera `[startMs, endMs]` respetando la pausa intermedia y tildes/`ñ`.
 *  2. Parser y serializador de Enhanced LRC (`<mm:ss.xx>`) ida y vuelta sin perder acentos ni `ñ`.
 *  3. Progreso palabra por palabra en pausa intermedia: se congela exactamente durante la pausa
 *     y retoma limpiamente al iniciar la siguiente palabra.
 */
class V16ForcedAlignmentTest {

    @Test fun ctcViterbiRecuperaTiemposDeTresPalabrasConPausaIntermediaYConservaTildesYNie() {
        // Vocabulario sintético estilo Wav2Vec2/MMS (blank = 0, '|' = 1, letras minúsculas incluyendo 'ñ')
        val vocab = mapOf(
            "<pad>" to 0,
            "|" to 1,
            "n" to 2, "i" to 3, "ñ" to 4, "a" to 5,
            "c" to 6, "o" to 7, "r" to 8, "z" to 9,
            "m" to 10,
        )
        val blankId = 0
        val vSize = 12
        val totalFrames = 140 // 140 * 20 ms = 2,800 ms

        // Inicializar toda la matriz con probabilidad alta de blank (silencio)
        val logProbs = Array(totalFrames) {
            FloatArray(vSize) { id -> if (id == blankId) -0.05f else -6.0f }
        }

        fun paintSpan(startFrame: Int, endFrame: Int, token: String) {
            val id = vocab[token]!!
            for (f in startFrame..endFrame) {
                for (v in 0 until vSize) logProbs[f][v] = -6.0f
                logProbs[f][id] = -0.05f
            }
        }

        // Palabra 1: "Niña" -> tokens [n, i, ñ, a] en frames 10..25 (200 ms .. 520 ms)
        paintSpan(10, 13, "n")
        paintSpan(14, 17, "i")
        paintSpan(18, 21, "ñ")
        paintSpan(22, 25, "a")

        // PAUSA REAL DE ~800 ms entre frames 26..65 (delimitador '|' al centro de la pausa)
        paintSpan(44, 46, "|")

        // Palabra 2: "corazón" -> tokens [c, o, r, a, z, o, n] en frames 66..93 (1320 ms .. 1880 ms)
        paintSpan(66, 69, "c")
        paintSpan(70, 73, "o")
        paintSpan(74, 77, "r")
        paintSpan(78, 81, "a")
        paintSpan(82, 85, "z")
        paintSpan(86, 89, "o")
        paintSpan(90, 93, "n")

        paintSpan(96, 97, "|")

        // Palabra 3: "mío" -> tokens [m, i, o] en frames 100..114 (2000 ms .. 2300 ms)
        paintSpan(100, 104, "m")
        paintSpan(105, 109, "i")
        paintSpan(110, 114, "o")

        val aligned = CtcViterbiAligner.alignLines(
            rawLines = listOf("¡Niña, corazón mío!"),
            logProbs = logProbs,
            vocab = vocab,
            blankId = blankId,
            frameDurationMs = 20.0,
            baseOffsetMs = 0L,
        )

        assertEquals(1, aligned.size)
        val words = aligned[0].words
        assertEquals(3, words.size)
        assertEquals("¡Niña,", words[0].text)
        assertEquals("corazón", words[1].text)
        assertEquals("mío!", words[2].text)

        // Verificar tiempos recuperados y la pausa exacta (~800 ms) entre "¡Niña," y "corazón"
        assertTrue("Inicio palabra 1 ~200 ms (fue ${words[0].startMs})", words[0].startMs in 180L..240L)
        assertTrue("Fin palabra 1 ~520 ms (fue ${words[0].endMs})", words[0].endMs in 500L..560L)
        assertTrue("Inicio palabra 2 ~1320 ms (fue ${words[1].startMs})", words[1].startMs in 1280L..1360L)
        assertTrue("Fin palabra 2 ~1880 ms (fue ${words[1].endMs})", words[1].endMs in 1840L..1920L)
        assertTrue("Inicio palabra 3 ~2000 ms (fue ${words[2].startMs})", words[2].startMs in 1960L..2040L)
        assertTrue("Fin palabra 3 ~2300 ms (fue ${words[2].endMs})", words[2].endMs in 2260L..2340L)

        val pauseBetweenW1W2 = words[1].startMs - words[0].endMs
        assertTrue(
            "Debe preservar la pausa de ~800 ms entre palabra 1 y 2 (fue ${pauseBetweenW1W2} ms)",
            pauseBetweenW1W2 in 720L..880L,
        )
    }

    @Test fun enhancedLrcIdaYVueltaConservaAcentosNieYPausasEntrePalabras() {
        val original = listOf(
            LrcLine(
                timeMs = 10_250L,
                text = "¿Dónde estás, corazón mío?",
                words = listOf(
                    LrcWord(10_250L, "¿Dónde", endTimeMs = 10_800L),
                    LrcWord(10_900L, "estás,", endTimeMs = 11_400L),
                    LrcWord(12_200L, "corazón", endTimeMs = 13_050L),
                    LrcWord(13_100L, "mío?", endTimeMs = 13_900L),
                ),
            ),
            LrcLine(
                timeMs = 15_000L,
                text = "Sueño con tu voz, niña",
                words = listOf(
                    LrcWord(15_000L, "Sueño", endTimeMs = 15_600L),
                    LrcWord(15_650L, "con", endTimeMs = 15_900L),
                    LrcWord(15_950L, "tu", endTimeMs = 16_150L),
                    LrcWord(16_200L, "voz,", endTimeMs = 16_800L),
                    LrcWord(17_500L, "niña", endTimeMs = 18_300L),
                ),
            ),
        )

        val serialized = LrcParser.serializeEnhancedLrc(original)
        assertTrue("Debe serializar formato Enhanced LRC con <mm:ss.xx>", serialized.contains("<00:10.25>¿Dónde<00:10.80>"))
        assertTrue("Debe conservar ñ y acentos intactos", serialized.contains("niña") && serialized.contains("corazón") && serialized.contains("Sueño"))

        val reparsed = LrcParser.parse(serialized)
        assertTrue(reparsed.isSynced)
        assertEquals(2, reparsed.lines.size)
        assertEquals("¿Dónde estás, corazón mío?", reparsed.lines[0].text)
        assertEquals("Sueño con tu voz, niña", reparsed.lines[1].text)
        assertEquals(4, reparsed.lines[0].words.size)
        assertEquals(5, reparsed.lines[1].words.size)

        // Verificar que la pausa explícita (11_400 -> 12_200 = 800 ms) sobrevive al round-trip exacto
        assertEquals(11_400L, reparsed.lines[0].words[1].endTimeMs)
        assertEquals(12_200L, reparsed.lines[0].words[2].timeMs)
        assertEquals("niña", reparsed.lines[1].words[4].text)
        assertEquals(18_300L, reparsed.lines[1].words[4].endTimeMs)
    }

    @Test fun progresoPalabraPorPalabraSeCongelaEnPausaIntermediaYRetomaAlEntrarSiguientePalabra() {
        // Dos palabras de 4 letras separadas por una pausa exacta de 0.8 s (10.5s .. 11.3s)
        val words = listOf(
            TimedWord("Hola", startMs = 10_000L, endMs = 10_500L),
            TimedWord("amor", startMs = 11_300L, endMs = 12_300L),
        )

        // 1. Mitad de palabra 1 (10.25 s): palabra 1 al 50 %, global al 25 %
        assertEquals(0.50f, KaraokeTimeline.computeWordFill(words[0], 10_250L), 0.001f)
        assertEquals(0.00f, KaraokeTimeline.computeWordFill(words[1], 10_250L), 0.001f)
        assertEquals(0.25f, KaraokeTimeline.computeTimedWordsSweepFraction(words, 10_250L), 0.001f)

        // 2. Durante la pausa de 0.8 s (10.50 s, 10.90 s, 11.29 s): el progreso se CONGELA exactamente en 0.50f
        val atPauseStart = KaraokeTimeline.computeTimedWordsSweepFraction(words, 10_500L)
        val atPauseMid = KaraokeTimeline.computeTimedWordsSweepFraction(words, 10_900L)
        val atPauseEnd = KaraokeTimeline.computeTimedWordsSweepFraction(words, 11_290L)
        assertEquals(0.50f, atPauseStart, 0.001f)
        assertEquals(0.50f, atPauseMid, 0.001f)
        assertEquals(0.50f, atPauseEnd, 0.001f)
        assertEquals(0.00f, KaraokeTimeline.computeWordFill(words[1], 11_290L), 0.001f)

        // 3. Al entrar palabra 2 (11.80 s = mitad de "amor"): palabra 2 al 50 %, global al 75 %
        assertEquals(0.50f, KaraokeTimeline.computeWordFill(words[1], 11_800L), 0.001f)
        assertEquals(0.75f, KaraokeTimeline.computeTimedWordsSweepFraction(words, 11_800L), 0.001f)

        // 4. Al terminar palabra 2 (12.30 s): 100 %
        assertEquals(1.00f, KaraokeTimeline.computeTimedWordsSweepFraction(words, 12_300L), 0.001f)
    }

    @Test fun trimWordBoundsByVocalEnergyRecortaSilenciosRespetaMinimo140msYEmiteMetricas() {
        // 300 frames de 20 ms = 6,000 ms totales. Piso de silencio = 0.002f, voz activa = 0.18f.
        val frameRms = FloatArray(300) { 0.002f }

        // Palabra 1 estirada [1000..2600] (1600 ms), pero la voz real solo suena en [1400..2000] (frames 70..99)
        for (f in 70 until 100) frameRms[f] = 0.18f

        // Palabra 2 corta [2700..3300] (600 ms), pico vocal breve de solo 2 frames [2980..3020] (40 ms -> debe garantizar >= 140 ms)
        frameRms[149] = 0.19f
        frameRms[150] = 0.19f

        // Palabra 3 sostenida muy larga [3400..7200] (aunque el RMS llega a 6000 ms, probamos alerta > 3500 ms)
        // Extendemos el arreglo a 400 frames (8000 ms) para probar alerta > 3500 ms con claridad
        val rms8s = FloatArray(400) { i -> if (i < frameRms.size) frameRms[i] else 0.002f }
        for (f in 175 until 360) rms8s[f] = 0.16f // 3500..7200 ms = 3700 ms reales (> 3500 ms)

        val rawWords = listOf(
            TimedWord("estirada", startMs = 1_000L, endMs = 2_600L),
            TimedWord("breve", startMs = 2_700L, endMs = 3_300L),
            TimedWord("sostenida", startMs = 3_400L, endMs = 7_300L),
        )

        val result = CtcViterbiAligner.trimWordBoundsByVocalEnergy(
            words = rawWords,
            frameRms = rms8s,
            frameDurationMs = 20.0,
        )

        assertEquals(3, result.words.size)

        // 1. Palabra 1 recortada exactamente a [1400..2000] (1000 ms de silencio limpiados)
        val w1 = result.words[0]
        assertEquals(1_400L, w1.startMs)
        assertEquals(2_000L, w1.endMs)

        // 2. Palabra 2 respeta duración mínima segura >= 140 ms dentro de sus límites originales y sin solapar
        val w2 = result.words[1]
        assertTrue("Duración mínima >= 140 ms (fue ${w2.endMs - w2.startMs})", (w2.endMs - w2.startMs) >= 140L)
        assertTrue("Sin invertir ni solapar w1", w2.startMs >= w1.endMs && w2.startMs < w2.endMs)
        assertTrue("Centrada en el pico vocal ~3000 ms", w2.startMs <= 2_980L && w2.endMs >= 3_020L)

        // 3. Palabra 3 se recorta a [3500..7200] (3700 ms) y dispara alerta > 3500 ms
        val w3 = result.words[2]
        assertEquals(3_500L, w3.startMs)
        assertEquals(7_200L, w3.endMs)
        assertTrue("Sin solapar w2", w3.startMs >= w2.endMs)

        // 4. Métricas de diagnóstico exactas
        val stats = result.stats
        assertEquals(3, stats.trimmedWordsCount)
        assertTrue("Debe haber limpiado > 1500 ms totales (fue ${stats.totalMsTrimmed})", stats.totalMsTrimmed > 1_500L)
        assertTrue("noiseFloorRms bajo (~0.002)", stats.noiseFloorRms in 0.001f..0.005f)
        assertTrue("thresholdRms por encima del piso y debajo de la voz", stats.thresholdRms > stats.noiseFloorRms && stats.thresholdRms < 0.16f)
        assertEquals(1, stats.longWordAlerts.size)
        assertTrue(stats.longWordAlerts[0].contains("sostenida"))
        assertEquals(3, stats.firstSamples.size)
        assertEquals(1_000L, stats.firstSamples[0].beforeStartMs)
        assertEquals(1_400L, stats.firstSamples[0].afterStartMs)
        assertEquals(600L, stats.firstSamples[0].finalDurationMs)
    }
}
