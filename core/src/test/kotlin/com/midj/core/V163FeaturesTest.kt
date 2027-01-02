package com.midj.core

import com.midj.core.audio.StemAudioMixer
import com.midj.core.audio.StemMixPreset
import com.midj.core.lyrics.CtcViterbiAligner
import com.midj.core.lyrics.TimedWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias Pulsar v1.6.3:
 *  1. `StemAudioMixer` con ganancias independientes (`instrumentalGain = 0f` Solo Voz, mezcla personalizada y presets).
 *  2. `CtcViterbiAligner` con `blankId != 0`, pausas instrumentales largas (intro + pausa de 9 s),
 *     detección de `blankId` desde `vocab.json`, métricas Viterbi DP, `topTokens` y `greedyDecode`.
 *  3. Recorte de «islas vocales» en palabras `> 2.5 s` con valle de silencio interno `>= 300 ms`.
 */
class V163FeaturesTest {

    @Test fun stemAudioMixerSoportaSoloVozMezclaPersonalizadaYPresetsSinClipping() {
        // 1. Solo Voz (instrumentalGain = 0f, vocalGain = 1f) silencia completamente la música
        val soloSample = StemAudioMixer.mixSample(
            instrumental = 0.75f,
            vocals = 0.48f,
            vocalGain = StemMixPreset.VOCALS_ONLY.vocalGain,
            instrumentalGain = StemMixPreset.VOCALS_ONLY.instrumentalGain,
        )
        assertEquals(0.48f, soloSample, 0.0001f)

        // 2. Mezcla personalizada (instrumental 60%, voz 35%) = 0.50*0.60 + 0.40*0.35 = 0.44
        val customSample = StemAudioMixer.mixSample(
            instrumental = 0.50f,
            vocals = 0.40f,
            vocalGain = 0.35f,
            instrumentalGain = 0.60f,
        )
        assertEquals(0.44f, customSample, 0.0001f)

        // 3. Guía / Acústico (voz 20%, música 100%)
        val guideSample = StemAudioMixer.mixSample(
            instrumental = 0.40f,
            vocals = 0.50f,
            vocalGain = StemMixPreset.GUIDE_ACOUSTIC.vocalGain,
            instrumentalGain = StemMixPreset.GUIDE_ACOUSTIC.instrumentalGain,
        )
        assertEquals(0.50f, guideSample, 0.0001f)

        // 4. Buffer completo en Solo Voz + silencio total + protección anti-clipping en Original
        val inst = floatArrayOf(0.95f, -0.80f, 0.60f, -0.95f)
        val voc = floatArrayOf(0.30f, -0.45f, 0.90f, -0.90f)

        val soloBuf = StemAudioMixer.mixBuffers(inst, voc, vocalGain = 1f, instrumentalGain = 0f)
        assertEquals(0.30f, soloBuf[0], 0.0001f)
        assertEquals(-0.45f, soloBuf[1], 0.0001f)
        assertEquals(0.90f, soloBuf[2], 0.0001f)

        val mutedBuf = StemAudioMixer.mixBuffers(inst, voc, vocalGain = 0f, instrumentalGain = 0f)
        for (s in mutedBuf) assertEquals(0f, s, 0.0001f)

        val origBuf = StemAudioMixer.mixBuffers(
            inst,
            voc,
            vocalGain = StemMixPreset.ORIGINAL.vocalGain,
            instrumentalGain = StemMixPreset.ORIGINAL.instrumentalGain,
        )
        for (s in origBuf) {
            assertTrue("Salida fuera de [-1, 1]: $s", s.isFinite() && s in -1.0f..1.0f)
        }
        assertTrue(StemMixPreset.GUIDE_ACOUSTIC.matches(0.20f, 1.0f))
        assertTrue(StemMixPreset.VOCALS_ONLY.matches(1.0f, 0.0f))
    }

    @Test fun ctcViterbiConBlankNoCeroRespetaPausasLargasYGeneraGreedyDecodeYMetricas() {
        // Vocabulario donde <blank> está en índice 11 (NO en 0), simulando modelos con blankId != 0
        val vocab = linkedMapOf(
            "a" to 0,
            "h" to 1,
            "o" to 2,
            "l" to 3,
            "s" to 4,
            "m" to 5,
            "u" to 6,
            "n" to 7,
            "d" to 8,
            "|" to 9,
            "e" to 10,
            "<blank>" to 11,
        )
        val vSize = vocab.size
        val blankRes = CtcViterbiAligner.detectBlankToken(vocab, outputVocabSize = vSize)
        assertEquals(11, blankRes.blankId)
        assertEquals("<blank>", blankRes.symbol)
        assertTrue(blankRes.vocabMatchesOutput)

        // Prioridad exacta: <pad> gana sobre <blank>, "blank" funciona y "|" sirve como último recurso
        assertEquals(7, CtcViterbiAligner.detectBlankToken(mapOf("a" to 0, "<blank>" to 3, "<pad>" to 7)).blankId)
        assertEquals(4, CtcViterbiAligner.detectBlankToken(mapOf("a" to 0, "blank" to 4, "|" to 2)).blankId)
        assertEquals(2, CtcViterbiAligner.detectBlankToken(mapOf("a" to 0, "|" to 2)).blankId)
        assertFalse(CtcViterbiAligner.detectBlankToken(vocab, outputVocabSize = 32).vocabMatchesOutput)

        // 700 frames * 20 ms = 14,000 ms totales:
        //  - Intro instrumental de 2.0 s (frames 0..99 en blankId = 11)
        //  - Palabra 1 "hola" en frames 100..123 (2,000..2,480 ms)
        //  - Pausa instrumental larga de 9.0 s en frames 124..573 (2,480..11,480 ms)
        //  - Palabra 2 "mundo" en frames 574..603 (11,480..12,080 ms)
        val totalFrames = 700
        val rawLogits = Array(totalFrames) {
            FloatArray(vSize) { id -> if (id == blankRes.blankId) 6.0f else -2.0f }
        }

        fun paint(startFrame: Int, endFrame: Int, sym: String) {
            val id = vocab[sym]!!
            for (f in startFrame..endFrame) {
                rawLogits[f].fill(-2.0f)
                rawLogits[f][id] = 6.0f
            }
        }

        // "hola" -> frames 100..123
        paint(100, 105, "h")
        paint(106, 111, "o")
        paint(112, 117, "l")
        paint(118, 123, "a")

        // Pequeño delimitador '|' dentro de la pausa de 9 s
        paint(340, 342, "|")

        // "mundo" -> frames 574..603
        paint(574, 579, "m")
        paint(580, 585, "u")
        paint(586, 591, "n")
        paint(592, 597, "d")
        paint(598, 603, "o")

        // Verificar detección automática logits vs log_softmax
        assertFalse(CtcViterbiAligner.isAlreadyLogSoftmax(rawLogits.take(10)))
        val logProbs = Array(totalFrames) { t -> CtcViterbiAligner.logSoftmaxFrame(rawLogits[t]) }
        assertTrue(CtcViterbiAligner.isAlreadyLogSoftmax(logProbs.take(10)))

        // Greedy decode diagnóstico: colapsa repeticiones y blanks -> "hola mundo"
        val greedy = CtcViterbiAligner.greedyDecode(logProbs, vocab, blankId = blankRes.blankId, maxChars = 80)
        assertEquals("hola mundo", greedy)

        // Top tokens: <blank> debe dominar (> 85 %)
        val topTokens = CtcViterbiAligner.computeTopTokens(logProbs, vocab, topN = 5)
        assertTrue(topTokens.isNotEmpty())
        assertEquals("<blank>", topTokens[0].symbol)
        assertTrue("El token <blank> debe superar 85 % (fue ${topTokens[0].percentage})", topTokens[0].percentage > 85f)

        // Viterbi DP con blankId = 11: no fuerza la primera palabra a 00:00.00 y respeta la pausa de 9 s
        val aligned = CtcViterbiAligner.alignLinesWithMetrics(
            rawLines = listOf("Hola mundo"),
            logProbs = logProbs,
            vocab = vocab,
            blankId = blankRes.blankId,
            frameDurationMs = 20.0,
        )

        assertEquals(1, aligned.lines.size)
        val words = aligned.lines[0].words
        assertEquals(2, words.size)
        assertTrue("Palabra 1 debe iniciar cerca de 2000 ms y NO en 0 ms (fue ${words[0].startMs})", words[0].startMs in 1_960L..2_040L)
        assertTrue("Palabra 1 debe terminar cerca de 2480 ms (fue ${words[0].endMs})", words[0].endMs in 2_440L..2_520L)
        assertTrue("Palabra 2 debe iniciar tras la pausa de 9 s (~11480 ms, fue ${words[1].startMs})", words[1].startMs in 11_440L..11_520L)
        assertTrue("Palabra 2 debe terminar ~12080 ms (fue ${words[1].endMs})", words[1].endMs in 12_040L..12_120L)

        val pauseMs = words[1].startMs - words[0].endMs
        assertTrue("Debe preservar la pausa de ~9000 ms (fue $pauseMs ms)", pauseMs in 8_800L..9_200L)

        // Métricas internas de Viterbi
        val m = aligned.metrics
        assertTrue("argmaxBlankPct alto (> 85%, fue ${m.argmaxBlankPct})", m.argmaxBlankPct > 85f)
        assertTrue("viterbiBlankPct alto (> 85%, fue ${m.viterbiBlankPct})", m.viterbiBlankPct > 85f)
        assertTrue("avgLogProb finito y cercano a 0 (fue ${m.avgLogProb})", m.avgLogProb.isFinite() && m.avgLogProb > -0.25f)
    }

    @Test fun recorteDeIslasVocalesEnPalabrasMayoresA2500msDescartaEcoPrevioYConservaIslaPrincipal() {
        // 550 frames * 20 ms = 11,000 ms. Piso de ruido = 0.002f, voz = 0.20f.
        val frameRms = FloatArray(550) { 0.002f }

        // Palabra 1 estirada por error de [0..9600 ms] (9.6 s > 2500 ms):
        //  - Eco/residuo instrumental temprano en [1000..1300 ms] (frames 50..64)
        //  - Valle de silencio interno de 7.5 s [1300..8800 ms] (>= 300 ms)
        //  - Isla vocal principal real en [8800..9500 ms] (frames 440..474), pegada a la palabra 2
        for (f in 50 until 65) frameRms[f] = 0.14f
        for (f in 440 until 475) frameRms[f] = 0.21f

        // Palabra 2 vecina inmediata en [9600..10200 ms] (frames 480..509)
        for (f in 480 until 510) frameRms[f] = 0.20f

        val rawWords = listOf(
            TimedWord("Cuando", startMs = 0L, endMs = 9_600L),
            TimedWord("llegas", startMs = 9_600L, endMs = 10_200L),
        )

        val result = CtcViterbiAligner.trimWordBoundsByVocalEnergy(
            words = rawWords,
            frameRms = frameRms,
            frameDurationMs = 20.0,
        )

        assertEquals(2, result.words.size)
        val w1 = result.words[0]
        val w2 = result.words[1]

        // Debe descartar el eco [1000..1300 ms] y conservar la isla vocal principal [8800..9500 ms]
        assertEquals(8_800L, w1.startMs)
        assertEquals(9_500L, w1.endMs)
        assertEquals(9_600L, w2.startMs)
        assertEquals(10_200L, w2.endMs)

        assertEquals(1, result.stats.islandSplitsCount)
        assertTrue("Debe haberse limpiado > 8 s de eco/silencio", result.stats.totalMsTrimmed >= 8_000L)
        assertTrue("No deben quedar alertas > 3.5 s tras aislar la isla vocal", result.stats.longWordAlerts.isEmpty())
    }
}
