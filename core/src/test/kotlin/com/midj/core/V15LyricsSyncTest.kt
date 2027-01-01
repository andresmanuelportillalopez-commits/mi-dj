package com.midj.core

import com.midj.core.audio.ElasticSweepCalculator
import com.midj.core.lyrics.KaraokeTimeline
import com.midj.core.lyrics.LrcLine
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LrclibCandidateScorer
import com.midj.core.lyrics.LyricsCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias Pulsar v1.5:
 *  1. Puntaje estricto de candidatos LRCLIB por duración, syncedLyrics y coincidencia limpia.
 *  2. Cálculo de duración silábica (`singingDurationMs`) y progreso `0f..1f` sin estirarse en silencios
 *     ni dejar palabras sin pintar al cambiar de línea.
 *  3. Cálculo exacto de `Tap-to-Sync` con desfases grandes (> 3 segundos, positivos y negativos).
 */
class V15LyricsSyncTest {

    @Test fun puntajeLrclibPriorizaSyncedDuracionExactaYTituloLimpioDescartandoEnVivo() {
        val targetDuration = 240 // 4:00 exactos
        val studioExact = LyricsCandidate(
            id = 1L,
            trackName = "Here Without You (Remastered)",
            artistName = "3 Doors Down",
            albumName = "Away from the Sun",
            durationSec = 239, // diff = 1 s (<= 2 s -> puntaje máximo)
            syncedLyrics = "[00:15.00]A hundred days have made me older",
            plainLyrics = "A hundred days have made me older",
            instrumental = false,
        )
        val mediumDiff = LyricsCandidate(
            id = 2L,
            trackName = "Here Without You",
            artistName = "3 Doors Down",
            albumName = "Greatest Hits",
            durationSec = 244, // diff = 4 s (3..5 s -> puntaje medio)
            syncedLyrics = "[00:15.00]A hundred days have made me older",
            plainLyrics = "A hundred days have made me older",
            instrumental = false,
        )
        val liveLong = LyricsCandidate(
            id = 3L,
            trackName = "Here Without You [Live]",
            artistName = "3 Doors Down",
            albumName = "Live Acoustic",
            durationSec = 285, // diff = 45 s (> 6 s -> penalización fuerte + pista Live)
            syncedLyrics = "[00:25.00]A hundred days have made me older",
            plainLyrics = "A hundred days have made me older",
            instrumental = false,
        )
        val radioEditShort = LyricsCandidate(
            id = 4L,
            trackName = "Here Without You (Radio Edit)",
            artistName = "3 Doors Down",
            albumName = "Single",
            durationSec = 215, // diff = 25 s (> 6 s -> penalización fuerte)
            syncedLyrics = "[00:12.00]A hundred days have made me older",
            plainLyrics = "A hundred days have made me older",
            instrumental = false,
        )
        val plainOnlyExact = LyricsCandidate(
            id = 5L,
            trackName = "Here Without You",
            artistName = "3 Doors Down",
            albumName = "Away from the Sun",
            durationSec = 240,
            syncedLyrics = null,
            plainLyrics = "A hundred days have made me older",
            instrumental = false,
        )

        val ranked = LrclibCandidateScorer.rankWithScores(
            candidates = listOf(liveLong, plainOnlyExact, radioEditShort, mediumDiff, studioExact),
            targetTitle = "Here Without You (Official Audio)",
            targetArtist = "3 Doors Down",
            targetDurationSec = targetDuration,
        )

        assertEquals("El candidato sincronizado con duración <= 2 s debe quedar 1.º", 1L, ranked[0].candidate.id)
        assertEquals("El candidato sincronizado con duración 3–5 s debe quedar 2.º", 2L, ranked[1].candidate.id)

        val scoreExact = ranked.first { it.candidate.id == 1L }.score
        val scoreMed = ranked.first { it.candidate.id == 2L }.score
        val scoreLive = ranked.first { it.candidate.id == 3L }.score
        val scoreRadio = ranked.first { it.candidate.id == 4L }.score
        val scorePlain = ranked.first { it.candidate.id == 5L }.score

        assertTrue("Exacta (<=2s) debe superar a media (3-5s): $scoreExact vs $scoreMed", scoreExact > scoreMed)
        assertTrue("Media (3-5s) debe superar ampliamente a versión Live (>6s): $scoreMed vs $scoreLive", scoreMed > scoreLive + 500)
        assertTrue("Exacta synced debe superar a Radio Edit (>6s): $scoreExact vs $scoreRadio", scoreExact > scoreRadio + 700)
        assertTrue("Exacta synced debe superar a texto plano sin timestamps: $scoreExact vs $scorePlain", scoreExact > scorePlain + 800)
    }

    @Test fun ritmoSilabicoPintaAl100AntesDeSilenciosLargosYRespetaMinimoYLimite92PorCiento() {
        // 1. Frase de 25 caracteres (~2000 ms a 12.5 chars/s) con pausa larga de 8,000 ms hasta el siguiente verso
        val text25 = "1234567890123456789012345"
        assertEquals(25, text25.length)
        val singingDurLongGap = KaraokeTimeline.estimateSingingDurationMs(text25, availableGapMs = 8_000L)
        assertEquals(2_000L, singingDurLongGap)

        val lineLongGap = LrcLine(timeMs = 10_000L, text = text25)
        // A mitad de los 2,000 ms (11,000 ms) debe ir en 0.50f (no estirado en 1/8 = 0.125f)
        val midSweep = KaraokeTimeline.computeSweepFraction(lineLongGap, lineEndMs = 18_000L, effectivePosMs = 11_000L)
        assertEquals(0.50f, midSweep, 0.01f)
        // Al acabar de cantarse (12,000 ms) y durante toda la pausa (15,000 ms) permanece al 100 % (1.0f)
        assertEquals(1.0f, KaraokeTimeline.computeSweepFraction(lineLongGap, lineEndMs = 18_000L, effectivePosMs = 12_000L), 0.001f)
        assertEquals(1.0f, KaraokeTimeline.computeSweepFraction(lineLongGap, lineEndMs = 18_000L, effectivePosMs = 15_000L), 0.001f)

        // 2. Frase muy corta ("Oh") respeta el mínimo de 900 ms si el hueco lo permite
        assertEquals(900L, KaraokeTimeline.estimateSingingDurationMs("Oh", availableGapMs = 3_000L))

        // 3. Frase larga en hueco apretado (2,000 ms) se topa al 92 % (1,840 ms) para terminar antes del cambio de línea
        val longText = "Esta es una frase rapidisima de cuarenta y cinco caracteres"
        val cappedDur = KaraokeTimeline.estimateSingingDurationMs(longText, availableGapMs = 2_000L)
        assertEquals(1_840L, cappedDur)
        val atCap = KaraokeTimeline.computeSweepFraction(LrcLine(0L, longText), lineEndMs = 2_000L, effectivePosMs = 1_840L)
        assertEquals(1.0f, atCap, 0.001f)

        // 4. Barrido elástico suavizado nunca deja palabras sin pintar al terminar el verso (incluso con VAD = 0)
        val elastic = ElasticSweepCalculator()
        var lastP = 0f
        for (ms in 0L..1_840L step 33L) {
            val base = (ms.toFloat() / 1_840f).coerceIn(0f, 1f)
            lastP = elastic.update(0, base, ms, 1_840L, vocalActivity = 0.0f, enabled = true)
        }
        val finalP = elastic.update(0, 1.0f, 1_840L, 1_840L, vocalActivity = 0.0f, enabled = true)
        assertEquals(1.0f, finalP, 0.001f)
        assertTrue("Al 98 % del verso el barrido elástico no debe quedarse atrás (fue $lastP)", lastP >= 0.95f)
    }

    @Test fun tapToSyncCalculaOffsetExactoConDesfasesMayoresATresSegundos() {
        val lrc = """
            [00:15.00]Primera frase cantada
            [00:19.00]Segunda frase cantada
            [00:24.00]Tercera frase cantada
        """.trimIndent()
        val parsed = LrcParser.parse(lrc)
        val firstLine = KaraokeTimeline.firstSungLine(parsed.lines)!!
        assertEquals(15_000L, firstLine.timeMs)

        // Caso A: La letra va 5.2 s TARDE (el cantante entra en 00:09.8, LRC dice 00:15.0) -> offset = +5,200 ms (> 3 s)
        val offsetLateLyrics = KaraokeTimeline.computeTapToSyncOffset(
            targetLineTimeMs = firstLine.timeMs,
            currentPositionMs = 9_800L,
        )
        assertEquals(5_200L, offsetLateLyrics)
        val timelineA = KaraokeTimeline.compute(
            lines = parsed.lines,
            positionMs = 9_800L,
            trackDurationMs = 180_000L,
            offsetMs = offsetLateLyrics,
        )
        assertEquals("Al aplicar Tap-to-Sync positivo (> 3 s), debe activarse la 1.ª frase al instante", 0, timelineA.activeIndex)
        assertEquals(15_000L, timelineA.effectivePositionMs)

        // Caso B: La letra va 6.4 s ADELANTADA (el cantante entra en 00:21.4, LRC dice 00:15.0) -> offset = -6,400 ms (<-3 s)
        val offsetEarlyLyrics = KaraokeTimeline.computeTapToSyncOffset(
            targetLineTimeMs = firstLine.timeMs,
            currentPositionMs = 21_400L,
        )
        assertEquals(-6_400L, offsetEarlyLyrics)
        val timelineB = KaraokeTimeline.compute(
            lines = parsed.lines,
            positionMs = 21_400L,
            trackDurationMs = 180_000L,
            offsetMs = offsetEarlyLyrics,
        )
        assertEquals("Al aplicar Tap-to-Sync negativo (< -3 s), debe activarse la 1.ª frase al instante", 0, timelineB.activeIndex)
        assertEquals(15_000L, timelineB.effectivePositionMs)
    }
}
