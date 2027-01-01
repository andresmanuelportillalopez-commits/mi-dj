package com.midj.core

import com.midj.core.classify.BulkCatalogArtist
import com.midj.core.classify.BulkCatalogTrack
import com.midj.core.classify.BulkLibraryCatalog
import com.midj.core.classify.BulkTextClassifier
import com.midj.core.classify.DataSource
import com.midj.core.classify.ReviewReason
import com.midj.core.classify.SourcedValue
import com.midj.core.classify.TrackClassification
import com.midj.core.theme.AccentColorMath
import com.midj.core.theme.AccentMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias v1.3 Parte 1:
 *  - Motor unificado de color de acento HSL con garantía de contraste AMOLED (L >= 0.55, S in 0.55..0.88).
 *  - Desmarcado automático de «Por revisar» en canciones coincidentes al importar `.txt`.
 */
class V13Part1Test {

    @Test fun contrasteHslElevaPortadasOscurasYRespetaSaturacionYRespaldo() {
        // Portadas muy oscuras con distintos matices deben elevarse a L >= 0.55 y S en [0.55, 0.88]
        val darkCovers = listOf(
            0xFF220508.toInt(), // rojo oscuro
            0xFF040B28.toInt(), // azul marino muy oscuro
            0xFF051E0D.toInt(), // verde bosque oscuro
            0xFF2A1D03.toInt(), // ámbar apagado oscuro
        )
        for (raw in darkCovers) {
            val adjusted = AccentColorMath.ensureAmoledContrast(raw)
            val hsl = AccentColorMath.rgbToHsl(adjusted)
            assertTrue("Luminosidad debe ser >= 0.55 (fue ${hsl[2]})", hsl[2] >= 0.54f)
            assertTrue("Saturación debe estar en [0.55, 0.88] (fue ${hsl[1]})", hsl[1] in 0.54f..0.89f)
            // Alpha opaco garantizado
            assertEquals(0xFF, (adjusted ushr 24) and 0xFF)
        }

        // Negro puro, gris plano y blanco puro (acromáticos) caen al respaldo Verde Neón (#22E568)
        assertEquals(AccentColorMath.FALLBACK_ACCENT_ARGB, AccentColorMath.ensureAmoledContrast(0xFF000000.toInt()))
        assertEquals(AccentColorMath.FALLBACK_ACCENT_ARGB, AccentColorMath.ensureAmoledContrast(0xFF141414.toInt()))
        assertEquals(AccentColorMath.FALLBACK_ACCENT_ARGB, AccentColorMath.ensureAmoledContrast(0xFFFFFFFF.toInt()))

        // Modos fijos exactos y respaldo sin carátula en modo Dinámico
        assertEquals(0xFF22E568.toInt(), AccentColorMath.resolveAccentArgb(AccentMode.NEON_GREEN, 0xFF123456.toInt()))
        assertEquals(0xFFFF5A5F.toInt(), AccentColorMath.resolveAccentArgb(AccentMode.CORAL, null))
        assertEquals(0xFF00E5FF.toInt(), AccentColorMath.resolveAccentArgb(AccentMode.CYAN, null))
        assertEquals(0xFFFFB300.toInt(), AccentColorMath.resolveAccentArgb(AccentMode.AMBER, null))
        assertEquals(AccentColorMath.FALLBACK_ACCENT_ARGB, AccentColorMath.resolveAccentArgb(AccentMode.DYNAMIC, null))
    }

    @Test fun importarTxtDesmarcaAutomaticamentePorRevisarSoloEnCancionesImportadas() {
        val catalog = BulkLibraryCatalog(
            artists = listOf(
                BulkCatalogArtist(1L, "Antología", hasManualCountry = false),
                BulkCatalogArtist(2L, "3 Doors Down", hasManualCountry = false),
                BulkCatalogArtist(3L, "Sin Importar", hasManualCountry = false),
            ),
            tracks = listOf(
                BulkCatalogTrack(101L, "Niña", 1L, "Antología", setOf(1L), false, false, false),
                BulkCatalogTrack(102L, "Noche", 1L, "Antología", setOf(1L), false, false, false),
                BulkCatalogTrack(201L, "Here Without You", 2L, "3 Doors Down", setOf(2L), false, false, false),
                BulkCatalogTrack(301L, "Tema Pendiente", 3L, "Sin Importar", setOf(3L), false, false, false),
            ),
        )

        val rawTxt = """
            Antologia | Folclore andino | Huayno | PE | es | Romántico
            3 Doors Down :: Here Without You | Rock | Rock alternativo | US | en | Melancólico / Triste
        """.trimIndent()

        val preview = BulkTextClassifier.previewImport(rawTxt, catalog, overwriteManual = false)
        assertEquals(setOf(101L, 102L, 201L), preview.matchedTrackIds)

        val pendingAntologia = TrackClassification(
            trackId = 101L,
            mainArtistId = 1L,
            genres = listOf(SourcedValue("folklore_andino", DataSource.MANUAL)),
            subgenres = listOf(SourcedValue("huayno", DataSource.MANUAL)),
            country = SourcedValue("PE", DataSource.MANUAL),
            language = SourcedValue("es", DataSource.MANUAL),
            decade = null,
            reviewReasons = setOf(ReviewReason.DECADE_REVIEW),
            moods = listOf(SourcedValue("romantico", DataSource.MANUAL)),
        )
        val pendingUnmatched = pendingAntologia.copy(trackId = 301L, mainArtistId = 3L)

        // Con checkbox activado (por defecto): la pista importada sale de «Por revisar» y la no importada sigue pendiente
        val afterReviewed = BulkTextClassifier.applyReviewState(pendingAntologia, preview.matchedTrackIds, markAsReviewed = true)
        assertFalse(afterReviewed.needsReview)
        assertTrue(afterReviewed.reviewReasons.isEmpty())

        val unmatchedAfter = BulkTextClassifier.applyReviewState(pendingUnmatched, preview.matchedTrackIds, markAsReviewed = true)
        assertTrue(unmatchedAfter.needsReview)
        assertEquals(1, unmatchedAfter.reviewReasons.size)

        // Con checkbox desactivado: conserva «Por revisar» intacto
        val keptPending = BulkTextClassifier.applyReviewState(pendingAntologia, preview.matchedTrackIds, markAsReviewed = false)
        assertTrue(keptPending.needsReview)
        assertEquals(setOf(ReviewReason.DECADE_REVIEW), keptPending.reviewReasons)
    }
}
