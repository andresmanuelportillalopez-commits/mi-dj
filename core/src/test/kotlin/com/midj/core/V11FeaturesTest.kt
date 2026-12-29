package com.midj.core

import com.midj.core.audio.DspConfig
import com.midj.core.audio.DspMath
import com.midj.core.audio.DspPreset
import com.midj.core.classify.BulkTextParser
import com.midj.core.classify.DataSource
import com.midj.core.filter.DjFilter
import com.midj.core.filter.DjFilterCodec
import com.midj.core.filter.FacetEngine
import com.midj.core.filter.FilterEngine
import com.midj.core.filter.FilterableTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias v1.1:
 *  - Filtrado facetado por `artists` (OR entre artistas, AND con otros filtros, orden descendente sin ceros, JSON)
 *  - Taxonomía completa (0 avisos al importar todos los subgéneros pedidos en v1.1)
 *  - Motor DSP de 15 bandas: presets, frecuencias 25 Hz..16 kHz, Bass/Treble shelf y clamping seguro
 */
class V11FeaturesTest {

    // ---------- 1. Filtrado facetado por Artistas ----------

    private val library = listOf(
        FilterableTrack(
            1, "Motor y Motivo", "A", "Grupo 5", setOf("grupo 5"),
            setOf("cumbia"), setOf("cumbia_nortena"), setOf("fiesta"), "PE", "es", 2000,
            setOf(DataSource.MANUAL), false, mapOf("grupo 5" to "Grupo 5"),
        ),
        FilterableTrack(
            2, "Apostemos Que Me Caso", "A", "Grupo 5", setOf("grupo 5"),
            setOf("cumbia"), setOf("cumbia_nortena"), setOf("fiesta"), "PE", "es", 2000,
            setOf(DataSource.MANUAL), false, mapOf("grupo 5" to "Grupo 5"),
        ),
        FilterableTrack(
            3, "El Embrujo", "B", "Grupo 5", setOf("grupo 5"),
            setOf("cumbia"), setOf("cumbia_nortena"), setOf("fiesta"), "PE", "es", 2000,
            setOf(DataSource.MANUAL), false, mapOf("grupo 5" to "Grupo 5"),
        ),
        FilterableTrack(
            4, "Niña", "C", "Antología", setOf("antologia"),
            setOf("folklore_andino"), setOf("huayno"), setOf("romantico"), "PE", "es", 2000,
            setOf(DataSource.MANUAL), false, mapOf("antologia" to "Antología"),
        ),
        FilterableTrack(
            5, "Noche", "C", "Antología", setOf("antologia"),
            setOf("folklore_andino"), setOf("huayno"), setOf("melancolico"), "PE", "es", 2000,
            setOf(DataSource.MANUAL), false, mapOf("antologia" to "Antología"),
        ),
        FilterableTrack(
            6, "Here Without You", "D", "3 Doors Down", setOf("3 doors down"),
            setOf("rock"), setOf("alternativo_indie"), setOf("melancolico"), "US", "en", 2000,
            setOf(DataSource.MANUAL), false, mapOf("3 doors down" to "3 Doors Down"),
        ),
    )

    @Test fun artistasFacetaOrdenaDescendenteSinCerosYCombinaOrYAnd() {
        // Sin filtros: Grupo 5 (3), Antología (2), 3 Doors Down (1)
        val allFacets = FacetEngine.compute(library, DjFilter(), emptyList(), "2026-12-28")
        assertEquals(listOf("grupo 5", "antologia", "3 doors down"), allFacets.artists.map { it.value })
        assertEquals(listOf(3, 2, 1), allFacets.artists.map { it.count })
        assertEquals("Antología", allFacets.artists[1].label)

        // Al filtrar por país PE: 3 Doors Down (US) desaparece de la fila de Artistas (cero chips muertos)
        val peFacets = FacetEngine.compute(library, DjFilter(countries = setOf("PE")), emptyList(), "2026-12-28")
        assertEquals(listOf("grupo 5", "antologia"), peFacets.artists.map { it.value })

        // OR entre dos artistas (Grupo 5 O 3 Doors Down) → 4 canciones
        val orFilter = DjFilter(artists = setOf("grupo 5", "3 doors down"))
        val orMatched = FilterEngine.filter(library, orFilter, emptyList(), "2026-12-28")
        assertEquals(setOf(1L, 2L, 3L, 6L), orMatched.map { it.trackId }.toSet())

        // AND entre Artistas y Ánimo (Melancólico) → solo track 6 (3 Doors Down)
        val andFilter = DjFilter(artists = setOf("grupo 5", "3 doors down"), moods = setOf("melancolico"))
        val andMatched = FilterEngine.filter(library, andFilter, emptyList(), "2026-12-28")
        assertEquals(listOf(6L), andMatched.map { it.trackId })

        // Serialización de listas guardadas conserva `artists`
        val encoded = DjFilterCodec.encode(orFilter)
        val decoded = DjFilterCodec.decode(encoded)
        assertEquals(setOf("grupo 5", "3 doors down"), decoded.artists)
        assertFalse(decoded.isEmpty)

        // Modo avanzado muestra subgéneros aunque no haya género marcado
        val advFacets = FacetEngine.compute(library, DjFilter(), emptyList(), "2026-12-28", showAllSubgenres = true)
        assertTrue(advFacets.subgenres.isNotEmpty())
        assertTrue(advFacets.subgenres.all { it.count > 0 })
    }

    // ---------- 2. Taxonomía completa (0 avisos al importar) ----------

    @Test fun todosLosSubgenerosV11MapeanSinAvisosAlImportar() {
        val expectedByGenre: List<Pair<String, String>> = listOf(
            // Cumbia
            "Cumbia sanjuanera" to "cumbia",
            "Cumbia norteña" to "cumbia",
            "Cumbia sureña" to "cumbia",
            "Cumbia peruana" to "cumbia",
            "Cumbia colombiana" to "cumbia",
            "Cumbia amazónica" to "cumbia",
            "Chicha / Cumbia amazónica" to "cumbia",
            // Folclore andino
            "Huayno" to "folklore_andino",
            "Música andina contemporánea" to "folklore_andino",
            "Instrumental andino" to "folklore_andino",
            "Carnaval cajamarquino" to "folklore_andino",
            "Caporales / Saya" to "folklore_andino",
            // Rock
            "Rock clásico" to "rock",
            "Rock alternativo" to "rock",
            "Rock en español" to "rock",
            "Hard rock" to "rock",
            "Soft rock" to "rock",
            "Pop rock" to "rock",
            "Punk rock" to "rock",
            "Indie rock" to "rock",
            "Post-punk" to "rock",
            "Grunge" to "rock",
            "Blues rock" to "rock",
            // Metal
            "Heavy metal" to "metal",
            "Thrash metal" to "metal",
            "Nu metal" to "metal",
            "Metal extremo" to "metal",
            "Power metal" to "metal",
            "Metalcore" to "metal",
            "Metal sinfónico" to "metal",
            "Folk metal" to "metal",
            // Electrónica
            "EDM" to "electronica",
            "Eurodance / Dance" to "electronica",
            "Dubstep" to "electronica",
            "House" to "electronica",
            "Phonk" to "electronica",
            "Electropop" to "electronica",
            // Pop / Balada / Otros
            "Synth-pop" to "electronica",
            "Disco" to "electronica",
            "Pop latino" to "pop",
            "K-Pop" to "pop",
            "Soul / R&B" to "balada",
            "Banda" to "regional_mexicano",
            "Ranchera" to "regional_mexicano",
            "Vals peruano" to "criolla",
            "Salsa clásica" to "salsa",
            "Salsa romántica" to "salsa",
            "Bandas sonoras" to "bandas_sonoras_clasica",
            "Clásica" to "bandas_sonoras_clasica",
            "Instrumental" to "bandas_sonoras_clasica",
        )

        for ((label, expectedGenre) in expectedByGenre) {
            val match = Taxonomy.matchTag(label)
            assertNotNull("«$label» debería reconocerse en Taxonomy", match.genreId)
            assertEquals("«$label» debería mapear a $expectedGenre", expectedGenre, match.genreId)
        }

        // Verificar que BulkTextParser importa todos esos subgéneros con 0 avisos
        val bulkLines = expectedByGenre.mapIndexed { idx, (subLabel, genreId) ->
            val genreName = Taxonomy.genre(genreId)!!.name
            "Artista $idx | $genreName | $subLabel | PE | es | Fiesta / Bailable"
        }.joinToString("\n")

        val parsed = BulkTextParser.parse(bulkLines)
        assertTrue("No debe haber avisos al importar subgéneros v1.1: ${parsed.issues}", parsed.issues.isEmpty())
        assertEquals(expectedByGenre.size, parsed.entries.size)
    }

    // ---------- 3. Motor DSP 15 bandas: presets y clamping ----------

    @Test fun dsp15BandasPresetsYClampingSeguro() {
        assertEquals(15, DspMath.BAND_FREQUENCIES_HZ.size)
        assertEquals(25, DspMath.BAND_FREQUENCIES_HZ.first())
        assertEquals(16000, DspMath.BAND_FREQUENCIES_HZ.last())

        // Todos los presets tienen exactamente 15 bandas dentro de [-12, +12]
        for (preset in DspPreset.entries) {
            assertEquals("Preset ${preset.id} debe tener 15 bandas", 15, preset.bandGainsDb.size)
            assertTrue(preset.bandGainsDb.all { it in DspMath.MIN_BAND_DB..DspMath.MAX_BAND_DB })
            val cfg = DspMath.fromPreset(preset, enabled = true)
            val eff = DspMath.effectiveBandGains(cfg)
            assertEquals(15, eff.size)
            assertTrue(eff.all { it in DspMath.MIN_EFFECTIVE_DB..DspMath.MAX_EFFECTIVE_DB })
        }

        // Clamping ante valores extremos, NaN o lista incompleta
        val dirty = DspConfig(
            enabled = true,
            preset = DspPreset.CUSTOM,
            preampDb = 99f,
            bassDb = 50f,
            trebleDb = -50f,
            limiterEnabled = true,
            bandGainsDb = listOf(25f, -30f, Float.NaN, Float.POSITIVE_INFINITY),
        )
        val clean = DspMath.sanitize(dirty)
        assertEquals(DspMath.MAX_PREAMP_DB, clean.preampDb, 0.001f)
        assertEquals(DspMath.MAX_TONE_DB, clean.bassDb, 0.001f)
        assertEquals(DspMath.MIN_TONE_DB, clean.trebleDb, 0.001f)
        assertEquals(15, clean.bandGainsDb.size)
        assertEquals(DspMath.MAX_BAND_DB, clean.bandGainsDb[0], 0.001f)
        assertEquals(DspMath.MIN_BAND_DB, clean.bandGainsDb[1], 0.001f)
        assertEquals(0f, clean.bandGainsDb[2], 0.001f)
        assertEquals(0f, clean.bandGainsDb[3], 0.001f)

        // Effective gains: banda 0 (12 + 10 = 22) queda clamped en +15 dB; banda 14 (0 - 10 = -10) queda en -10 dB
        val eff = DspMath.effectiveBandGains(clean)
        assertEquals(DspMath.MAX_EFFECTIVE_DB, eff[0], 0.001f)
        assertEquals(-10f, eff[14], 0.001f)
    }

    // ---------- 4. YearRangeParser (sintaxis tipo impresora) y filtrado por años ----------

    @Test fun yearRangeParserValidaExactosRangosCombinacionesYErrores() {
        val exact = com.midj.core.filter.YearRangeParser.parse("1994")
        assertTrue(exact.isValid)
        assertTrue(exact.matches(1994))
        assertFalse(exact.matches(1995))
        assertFalse(exact.matches(null))

        val range = com.midj.core.filter.YearRangeParser.parse("1990-1998")
        assertTrue(range.isValid)
        assertTrue(range.matches(1990))
        assertTrue(range.matches(1994))
        assertTrue(range.matches(1998))
        assertFalse(range.matches(1989))
        assertFalse(range.matches(1999))

        val combo = com.midj.core.filter.YearRangeParser.parse("1985; 1990-1995, 2002")
        assertTrue(combo.isValid)
        assertTrue(combo.matches(1985))
        assertTrue(combo.matches(1992))
        assertTrue(combo.matches(2002))
        assertFalse(combo.matches(1986))
        assertFalse(combo.matches(1996))

        // Errores claros en vivo
        val inverted = com.midj.core.filter.YearRangeParser.parse("1998-1990")
        assertFalse(inverted.isValid)
        assertNotNull(inverted.error)

        val bad = com.midj.core.filter.YearRangeParser.parse("199x; 2001")
        assertFalse(bad.isValid)
        assertNotNull(bad.error)

        val outOfRange = com.midj.core.filter.YearRangeParser.parse("1750")
        assertFalse(outOfRange.isValid)
    }

    @Test fun filtroYFacetasPorAniosExactosYArtistas() {
        val dated = listOf(
            library[0].copy(year = 2006),
            library[1].copy(year = 2008),
            library[2].copy(year = 1998),
            library[3].copy(year = 2002),
            library[4].copy(year = 1994),
            library[5].copy(year = 2003),
        )
        val filter = DjFilter(yearExpression = "1994; 2002-2006")
        val matched = FilterEngine.filter(dated, filter, emptyList(), "2026-12-28")
        assertEquals(setOf(1L, 4L, 5L, 6L), matched.map { it.trackId }.toSet())

        // FacetEngine calcula minYear y maxYear reales del conjunto
        val facets = FacetEngine.compute(dated, DjFilter(countries = setOf("PE")), emptyList(), "2026-12-28")
        assertEquals(1994, facets.minYear)
        assertEquals(2008, facets.maxYear)

        // Etiquetas nuevas de Mood mantienen compatibilidad total con etiquetas previas
        assertEquals(com.midj.core.classify.Mood.FIESTA, com.midj.core.classify.Mood.parse("Alegre / Fiesta"))
        assertEquals(com.midj.core.classify.Mood.FIESTA, com.midj.core.classify.Mood.parse("Fiesta / Bailable"))
        assertEquals(com.midj.core.classify.Mood.ROMANTICO, com.midj.core.classify.Mood.parse("Romántico / Ternura"))
        assertEquals(com.midj.core.classify.Mood.ROMANTICO, com.midj.core.classify.Mood.parse("Romántico"))
    }

    // ---------- 5. TrackSortEngine (ordenamiento y agrupación) ----------

    @Test fun trackSortEngineOrdenaYAgrupaPorTituloArtistaAnioYDuracion() {
        val items = listOf(
            com.midj.core.filter.SortableTrackMeta(1, "Zamba", "Grupo 5", "B", 2008, 240_000, 100L),
            com.midj.core.filter.SortableTrackMeta(2, "Ángel", "Antología", "A", 1999, 180_000, 300L),
            com.midj.core.filter.SortableTrackMeta(3, "Motor", "Grupo 5", "A", null, 210_000, 200L),
            com.midj.core.filter.SortableTrackMeta(4, "Niña", "Antología", "B", 2005, 300_000, 400L),
        )

        // Título A→Z (normalizando tildes: Ángel va primero)
        val byTitleAsc = com.midj.core.filter.TrackSortEngine.sort(
            items,
            com.midj.core.filter.TrackSortConfig(com.midj.core.filter.TrackSortField.TITLE, com.midj.core.filter.SortDirection.ASC),
        ) { it }
        assertEquals(listOf(2L, 3L, 4L, 1L), byTitleAsc.map { it.id })

        // Título Z→A
        val byTitleDesc = com.midj.core.filter.TrackSortEngine.sort(
            items,
            com.midj.core.filter.TrackSortConfig(com.midj.core.filter.TrackSortField.TITLE, com.midj.core.filter.SortDirection.DESC),
        ) { it }
        assertEquals(listOf(1L, 4L, 3L, 2L), byTitleDesc.map { it.id })

        // Artista agrupado A→Z: todas las de Antología juntas, luego todas las de Grupo 5 juntas
        val byArtistAsc = com.midj.core.filter.TrackSortEngine.sort(
            items,
            com.midj.core.filter.TrackSortConfig(com.midj.core.filter.TrackSortField.ARTIST, com.midj.core.filter.SortDirection.ASC),
        ) { it }
        assertEquals(listOf("Antología", "Antología", "Grupo 5", "Grupo 5"), byArtistAsc.map { it.artist })

        // Artista agrupado Z→A: Grupo 5 primero, Antología después
        val byArtistDesc = com.midj.core.filter.TrackSortEngine.sort(
            items,
            com.midj.core.filter.TrackSortConfig(com.midj.core.filter.TrackSortField.ARTIST, com.midj.core.filter.SortDirection.DESC),
        ) { it }
        assertEquals(listOf("Grupo 5", "Grupo 5", "Antología", "Antología"), byArtistDesc.map { it.artist })

        // Año DESC (más recientes primero, sin año siempre al final)
        val byYearDesc = com.midj.core.filter.TrackSortEngine.sort(
            items,
            com.midj.core.filter.TrackSortConfig(com.midj.core.filter.TrackSortField.YEAR, com.midj.core.filter.SortDirection.DESC),
        ) { it }
        assertEquals(listOf(1L, 4L, 2L, 3L), byYearDesc.map { it.id })

        // Duración ASC (más cortas primero)
        val byDurAsc = com.midj.core.filter.TrackSortEngine.sort(
            items,
            com.midj.core.filter.TrackSortConfig(com.midj.core.filter.TrackSortField.DURATION, com.midj.core.filter.SortDirection.ASC),
        ) { it }
        assertEquals(listOf(2L, 3L, 1L, 4L), byDurAsc.map { it.id })
    }

    // ---------- 6. ShufflePlan (recorrido 100 % sin truncar + nuevo ciclo sin repetir la última) ----------

    @Test fun shufflePlanRecorreEl100PorCientoDesdeStartYNoRepiteUltimaEnNuevoCiclo() {
        val rng = kotlin.random.Random(42)
        val size = 50
        for (start in listOf(0, 17, 49)) {
            val order = com.midj.core.audio.ShufflePlan.buildStartingWith(size, start, rng)
            assertEquals(size, order.size)
            assertEquals("La canción actual debe ir primera para no truncar el ciclo", start, order[0])
            assertEquals("Debe cubrir el 100 % de índices sin duplicados", (0 until size).toSet(), order.toSet())
        }

        // Al regenerar ciclo evitando la última canción reproducida, jamás repite inmediatamente
        repeat(40) { iter ->
            val lastPlayed = iter % size
            val nextCycle = com.midj.core.audio.ShufflePlan.buildNextCycle(size, avoidFirst = lastPlayed, random = rng)
            assertEquals(size, nextCycle.size)
            assertEquals((0 until size).toSet(), nextCycle.toSet())
            assertTrue("No debe repetir inmediatamente la última canción", nextCycle[0] != lastPlayed)
        }
    }
}
