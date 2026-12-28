package com.midj.core.classify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias de Fase 6:
 *  - BulkTextClassifier / BulkTextParser (exportación compacta, artistas, excepciones ::,
 *    normalización de tildes/signos, campos vacíos/-, protección Manual y detección de errores)
 *  - LanguageDetector offline conservador
 *  - MoodClassifier refinado con etiquetas crudas cacheadas de MusicBrainz/Deezer/iTunes/Wikidata
 */
class Phase6ClassifierTest {

    // ---------- 1. Exportador compacto para IA ----------

    @Test fun exportaListaCompactaTodosOIncompletosConHastaDosEjemplos() {
        val items = listOf(
            BulkArtistExportItem(1, "Antologia", listOf("Niña", "Noche", "Mentiras"), isIncomplete = true),
            BulkArtistExportItem(2, "3 Doors Down", listOf("Here Without You"), isIncomplete = false),
            BulkArtistExportItem(3, "Grupo 5", listOf("Motor y Motivo", "Motor y motivo", "Apostemos Que Me Caso"), isIncomplete = true),
        )

        val all = BulkTextClassifier.exportCompactArtistList(items, BulkExportMode.ALL)
        assertEquals(
            "3 Doors Down (ej: Here Without You)\n" +
                "Antologia (ej: Niña, Noche)\n" +
                "Grupo 5 (ej: Motor y Motivo, Apostemos Que Me Caso)",
            all,
        )

        val onlyIncomplete = BulkTextClassifier.exportCompactArtistList(items, BulkExportMode.INCOMPLETE_ONLY)
        assertEquals(
            "Antologia (ej: Niña, Noche)\n" +
                "Grupo 5 (ej: Motor y Motivo, Apostemos Que Me Caso)",
            onlyIncomplete,
        )
    }

    // ---------- 2. BulkTextParser y Vista previa ----------

    @Test fun parserAceptaArtistasExcepcionesTildesCamposVaciosYNombresCompletos() {
        val raw = """
            # Comentario ignorado
            Artista | Género | Subgénero | País | Idioma | Estado de ánimo

            Antología | Folclore andino | Huayno | Perú | Español | Romántico, Melancólico / Triste
            3 Doors Down | Rock | Rock clásico | Estados Unidos | Inglés | Energía / Potencia
            3 Doors Down :: Here Without You | Rock | Rock alternativo | US | en | Melancólico / Triste
            Grupo 5 | - | Cumbia norteña | PE | - | Fiesta / Bailable
        """.trimIndent()

        val parsed = BulkTextParser.parse(raw)
        assertTrue("No debería haber errores: ${parsed.issues}", parsed.issues.isEmpty())
        assertEquals(4, parsed.entries.size)

        val antologia = parsed.entries[0]
        assertFalse(antologia.isTrackException)
        assertEquals(listOf("folklore_andino"), antologia.genres)
        assertEquals(listOf("huayno"), antologia.subgenres)
        assertEquals("PE", antologia.country)
        assertEquals("es", antologia.language)
        assertEquals(listOf("romantico", "melancolico"), antologia.moods)

        val exception = parsed.entries[2]
        assertTrue(exception.isTrackException)
        assertEquals("3 Doors Down", exception.artistRaw)
        assertEquals("Here Without You", exception.trackTitleRaw)
        assertEquals(listOf("rock"), exception.genres)
        assertEquals(listOf("alternativo_indie"), exception.subgenres)
        assertEquals("US", exception.country)
        assertEquals("en", exception.language)
        assertEquals(listOf("melancolico"), exception.moods)

        val g5 = parsed.entries[3]
        // '-' en idioma no modifica ese campo; subgénero Cumbia norteña agrega padre cumbia automáticamente.
        assertEquals(listOf("cumbia"), g5.genres)
        assertEquals(listOf("cumbia_nortena"), g5.subgenres)
        assertEquals("PE", g5.country)
        assertNull(g5.language)
        assertEquals(listOf("fiesta"), g5.moods)
    }

    @Test fun vistaPreviaEmparejaSinTildesRespetaExcepcionesYProtegeManual() {
        val catalog = BulkLibraryCatalog(
            artists = listOf(
                BulkCatalogArtist(1L, "Antologia", hasManualCountry = false),
                BulkCatalogArtist(2L, "3 Doors Down", hasManualCountry = true),
            ),
            tracks = listOf(
                BulkCatalogTrack(10L, "Niña", 1L, "Antologia", setOf(1L), false, false, false),
                BulkCatalogTrack(11L, "Noche", 1L, "Antologia", setOf(1L), true, true, true),
                BulkCatalogTrack(20L, "Kryptonite", 2L, "3 Doors Down", setOf(2L), false, false, false),
                BulkCatalogTrack(21L, "Here Without You!", 2L, "3 Doors Down", setOf(2L), false, false, false),
            ),
        )

        val raw = """
            Antología | Folclore andino | Huayno | PE | es | Romántico
            3 Doors Down | Rock | Rock clásico | US | en | Energía / Potencia
            3 Doors Down :: Here Without You | Rock | Rock alternativo | US | en | Melancólico / Triste
        """.trimIndent()

        // Sin sobrescribir manual: protege país manual de 3 Doors Down y canción 11 (Noche) ya manual.
        val protectedPreview = BulkTextClassifier.previewImport(raw, catalog, overwriteManual = false)
        assertTrue(protectedPreview.issues.isEmpty())
        assertEquals(2, protectedPreview.matchedArtistCount)
        assertEquals(1, protectedPreview.trackExceptionCount)
        assertEquals(1, protectedPreview.skippedManualArtists)
        assertEquals(1, protectedPreview.skippedManualTracks)
        // Canciones afectadas: 10 (Niña), 11 (por país nuevo de Antología), 20 (Kryptonite), 21 (excepción Here Without You!)
        assertEquals(4, protectedPreview.matchedTrackCount)
        assertEquals(21L, protectedPreview.trackExceptions.single().trackId)
        assertEquals(listOf("melancolico"), protectedPreview.trackExceptions.single().moods)

        // Con sobrescribir manual activado: no omite ningún artista ni canción manual.
        val overwritePreview = BulkTextClassifier.previewImport(raw, catalog, overwriteManual = true)
        assertEquals(0, overwritePreview.skippedManualArtists)
        assertEquals(0, overwritePreview.skippedManualTracks)
        assertEquals(4, overwritePreview.matchedTrackCount)
    }

    @Test fun parserDetectaErroresDeFormatoTaxonomiaYArtistaNoEncontrado() {
        val catalog = BulkLibraryCatalog(
            artists = listOf(BulkCatalogArtist(1L, "Grupo 5", hasManualCountry = false)),
            tracks = listOf(BulkCatalogTrack(10L, "Motor y Motivo", 1L, "Grupo 5", setOf(1L), false, false, false)),
        )
        val raw = """
            Línea sin separador
            Grupo 5 | GeneroInventado | - | PE | es | AnimoDesconocido
            Artista Fantasma | Rock | - | AR | es | Energía / Potencia
            Grupo 5 :: Canción Inexistente | Cumbia | - | PE | es | Fiesta / Bailable
        """.trimIndent()

        val preview = BulkTextClassifier.previewImport(raw, catalog, overwriteManual = false)
        assertTrue(preview.issues.any { it.lineNumber == 1 && "separador" in it.message.lowercase() })
        assertTrue(preview.issues.any { it.lineNumber == 2 && "GeneroInventado" in it.message })
        assertTrue(preview.issues.any { it.lineNumber == 2 && "AnimoDesconocido" in it.message })
        assertTrue(preview.issues.any { it.lineNumber == 3 && "Artista Fantasma" in it.message })
        assertTrue(preview.issues.any { it.lineNumber == 4 && "Canción Inexistente" in it.message })
        // En la línea 2 sí aplicó PE + es (sin inventar género ni ánimo)
        assertEquals(1, preview.matchedArtistCount)
        assertEquals("PE", preview.artistRules.single().country)
        assertEquals("es", preview.artistRules.single().language)
        assertNull(preview.artistRules.single().genres)
        assertNull(preview.artistRules.single().moods)
    }

    // ---------- 3. LanguageDetector offline conservador ----------

    @Test fun languageDetectorIdentificaEspanolInglesInstrumentalYRespetaAmbiguedad() {
        // Español por título (ignorando sufijo técnico "(Remastered 2011)")
        assertEquals("es", LanguageDetector.detect("Lamento Boliviano (Remastered 2011)", "AR", listOf("rock")))
        assertEquals("es", LanguageDetector.detect("Niña", "PE", listOf("folklore_andino")))

        // Inglés por título incluso si artista es de país no angloparlante (ej. metal ruso)
        assertEquals("en", LanguageDetector.detect("Remnants of the Tortured", "RU", listOf("metal")))
        assertEquals("en", LanguageDetector.detect("Here Without You", "US", listOf("rock")))

        // Instrumental
        assertEquals("instrumental", LanguageDetector.detect("El Cóndor Pasa (Instrumental)", "PE", listOf("folklore_andino")))
        assertEquals("instrumental", LanguageDetector.detect("Zampoñas del Altiplano", "PE", listOf("folklore_andino"), listOf("instrumental_andino")))
        assertEquals("instrumental", LanguageDetector.detect("Main Theme", "US", listOf("bandas_sonoras_clasica")))

        // País US con género hispano (salsa) y título sin palabras inglesas → NO inventa inglés
        assertNull(LanguageDetector.detect("Valió", "US", listOf("salsa")).takeIf { it == "en" })
        assertNull(LanguageDetector.detect("Vivir Mi Vida", "US", listOf("salsa")).takeIf { it == "en" })
        assertNull(LanguageDetector.detect("Aguanile", "US", listOf("salsa")))

        // Otros idiomas / sin señal clara → Sin confirmar (null)
        assertNull(LanguageDetector.detect("Du Hast", "DE", listOf("metal")))
        assertNull(LanguageDetector.detect("Tema 77", null, emptyList()))
        assertNull(LanguageDetector.detect("Corazón & Heart", null, emptyList()))
    }

    // ---------- 4. MoodClassifier con etiquetas crudas cacheadas ----------

    @Test fun moodClassifierEvaluaEtiquetasCrudasCacheadasYRespetaManual() {
        // dance / disco / euro-disco → Fiesta / Bailable
        val disco = MoodClassifier.classify(
            manualMoods = emptyList(),
            genres = listOf("pop"),
            subgenres = emptyList(),
            fileTagGenres = emptyList(),
            externalGenreTags = listOf("Euro-Disco", "Disco"),
        )
        assertEquals(listOf(Mood.FIESTA.id), disco.map { it.value })
        assertEquals(DataSource.RULES, disco.first().source)

        // ballad / soft rock → Romántico
        val softRock = MoodClassifier.classify(
            manualMoods = emptyList(),
            genres = listOf("rock"),
            subgenres = emptyList(),
            fileTagGenres = emptyList(),
            externalGenreTags = listOf("Rock/Soft Rock", "Power Ballad"),
        )
        assertEquals(listOf(Mood.ROMANTICO.id), softRock.map { it.value })

        // sad / melancholic / doom → Melancólico / Triste
        val doom = MoodClassifier.classify(
            manualMoods = emptyList(),
            genres = emptyList(),
            subgenres = emptyList(),
            fileTagGenres = emptyList(),
            externalGenreTags = listOf("Melancholic", "Doom"),
        )
        assertEquals(listOf(Mood.MELANCOLICO.id), doom.map { it.value })

        // metal / hard rock / punk → Energía / Potencia
        val punk = MoodClassifier.classify(
            manualMoods = emptyList(),
            genres = emptyList(),
            subgenres = emptyList(),
            fileTagGenres = emptyList(),
            externalGenreTags = listOf("Hard Rock", "Punk"),
        )
        assertEquals(listOf(Mood.ENERGIA.id), punk.map { it.value })

        // ambient / soundtrack / classical → Tranquilo / Enfoque
        val ambient = MoodClassifier.classify(
            manualMoods = emptyList(),
            genres = emptyList(),
            subgenres = emptyList(),
            fileTagGenres = emptyList(),
            externalGenreTags = listOf("Ambient", "Film Score"),
        )
        assertEquals(listOf(Mood.TRANQUILO.id), ambient.map { it.value })

        // Manual nunca se sobrescribe aunque las etiquetas externas digan otra cosa
        val manual = MoodClassifier.classify(
            manualMoods = listOf(Mood.TRANQUILO.id),
            genres = listOf("metal"),
            subgenres = listOf("extreme_metal"),
            fileTagGenres = listOf("Thrash"),
            externalGenreTags = listOf("Euro-Disco", "Doom", "Hard Rock"),
        )
        assertEquals(listOf(Mood.TRANQUILO.id), manual.map { it.value })
        assertEquals(DataSource.MANUAL, manual.first().source)
    }
}
