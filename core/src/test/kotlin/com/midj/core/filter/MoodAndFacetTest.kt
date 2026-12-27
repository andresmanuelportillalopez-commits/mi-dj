package com.midj.core.filter

import com.midj.core.classify.DataSource
import com.midj.core.classify.Mood
import com.midj.core.classify.MoodClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de Fase 5:
 *  - MoodClassifier (5 bloques, conservador, orígenes Manual / Etiqueta / Reglas, nunca inventa)
 *  - FacetEngine (mapa de 3 niveles, cero chips muertos, OR dentro de fila / AND entre filas)
 *  - CommandParser con estados de ánimo ("rock triste", "música romántica sin bachata", "metal con energía")
 */
class MoodAndFacetTest {

    // ---------- 1. MoodClassifier ----------

    @Test fun reglasConservadorasPorGeneroYSubgenero() {
        val balada = MoodClassifier.classify(emptyList(), listOf("balada"), emptyList(), emptyList())
        assertEquals(listOf(Mood.ROMANTICO.id), balada.map { it.value })
        assertEquals(DataSource.RULES, balada.first().source)

        val cumbiaNortena = MoodClassifier.classify(emptyList(), listOf("cumbia"), listOf("cumbia_nortena"), emptyList())
        assertEquals(listOf(Mood.FIESTA.id), cumbiaNortena.map { it.value })

        val cumbiaRom = MoodClassifier.classify(emptyList(), listOf("cumbia"), listOf("cumbia_romantica"), emptyList())
        assertEquals(listOf(Mood.ROMANTICO.id), cumbiaRom.map { it.value })

        val metal = MoodClassifier.classify(emptyList(), listOf("metal"), listOf("extreme_metal"), emptyList())
        assertEquals(listOf(Mood.ENERGIA.id), metal.map { it.value })

        val andino = MoodClassifier.classify(emptyList(), listOf("folklore_andino"), listOf("instrumental_andino"), emptyList())
        assertEquals(listOf(Mood.TRANQUILO.id), andino.map { it.value })

        val ost = MoodClassifier.classify(emptyList(), listOf("bandas_sonoras_clasica"), emptyList(), emptyList())
        assertEquals(listOf(Mood.TRANQUILO.id), ost.map { it.value })
    }

    @Test fun sinSenalClaraNoInventaEstadoDeAnimo() {
        val pop = MoodClassifier.classify(emptyList(), listOf("pop"), emptyList(), emptyList())
        assertTrue(pop.isEmpty())

        val rockClasico = MoodClassifier.classify(emptyList(), listOf("rock"), listOf("rock_clasico"), emptyList())
        assertTrue(rockClasico.isEmpty())
    }

    @Test fun etiquetaExplicitaYManualMandan() {
        val fromTag = MoodClassifier.classify(emptyList(), listOf("rock"), emptyList(), listOf("Sad"))
        assertEquals(listOf(Mood.MELANCOLICO.id), fromTag.map { it.value })
        assertEquals(DataSource.TAG, fromTag.first().source)

        val manual = MoodClassifier.classify(
            manualMoods = listOf(Mood.TRANQUILO.id),
            genres = listOf("metal"),
            subgenres = listOf("thrash_metal"),
            fileTagGenres = listOf("Sad"),
        )
        assertEquals(listOf(Mood.TRANQUILO.id), manual.map { it.value })
        assertEquals(DataSource.MANUAL, manual.first().source)
    }

    // ---------- 2. FacetEngine (3 niveles, cero chips muertos) ----------

    private val library = listOf(
        // 1. Rock triste de Perú
        FilterableTrack(
            1, "Tristeza", "A", "Libido", setOf("libido"),
            genres = setOf("rock"), subgenres = setOf("alternativo_indie"),
            moods = setOf("melancolico"), country = "PE", language = "es", decade = 2000,
            sources = setOf(DataSource.TAG, DataSource.RULES), needsReview = false,
        ),
        // 2. Rock triste de Argentina
        FilterableTrack(
            2, "Té Para Tres", "Canción Animal", "Soda Stereo", setOf("soda stereo"),
            genres = setOf("rock"), subgenres = setOf("rock_clasico"),
            moods = setOf("melancolico"), country = "AR", language = "es", decade = 1990,
            sources = setOf(DataSource.TAG, DataSource.MANUAL), needsReview = false,
        ),
        // 3. Balada triste y romántica de México
        FilterableTrack(
            3, "El Triste", "El Triste", "José José", setOf("jose jose"),
            genres = setOf("balada"), subgenres = emptySet(),
            moods = setOf("melancolico", "romantico"), country = "MX", language = "es", decade = 1970,
            sources = setOf(DataSource.DEEZER, DataSource.RULES), needsReview = false,
        ),
        // 4. Metal triste (Doom) y potente de Reino Unido
        FilterableTrack(
            4, "Doom Song", "D", "My Dying Bride", setOf("my dying bride"),
            genres = setOf("metal"), subgenres = setOf("heavy_metal"),
            moods = setOf("melancolico", "energia"), country = "GB", language = "en", decade = 1990,
            sources = setOf(DataSource.MUSICBRAINZ, DataSource.RULES), needsReview = false,
        ),
        // 5. Metal extremo potente de Rusia
        FilterableTrack(
            5, "Slam", "Anomalies", "Abominable Putridity", setOf("abominable putridity"),
            genres = setOf("metal"), subgenres = setOf("extreme_metal"),
            moods = setOf("energia"), country = "RU", language = "en", decade = 2010,
            sources = setOf(DataSource.WIKIDATA, DataSource.RULES), needsReview = false,
        ),
        // 6. Cumbia fiestera de Perú
        FilterableTrack(
            6, "Motor y Motivo", "G5", "Grupo 5", setOf("grupo 5"),
            genres = setOf("cumbia"), subgenres = setOf("cumbia_nortena"),
            moods = setOf("fiesta"), country = "PE", language = "es", decade = 2000,
            sources = setOf(DataSource.DEEZER, DataSource.WIKIDATA, DataSource.RULES), needsReview = false,
        ),
        // 7. Merengue fiestero de Venezuela (sin rock de Venezuela)
        FilterableTrack(
            7, "Merengue VE", "M", "Orquesta VE", setOf("orquesta ve"),
            genres = setOf("merengue"), subgenres = emptySet(),
            moods = setOf("fiesta"), country = "VE", language = "es", decade = 1990,
            sources = setOf(DataSource.ITUNES, DataSource.RULES), needsReview = false,
        ),
        // 8. Bachata romántica de República Dominicana
        FilterableTrack(
            8, "Bachata", "B", "Aventura", setOf("aventura"),
            genres = setOf("bachata"), subgenres = emptySet(),
            moods = setOf("romantico"), country = "DO", language = "es", decade = 2000,
            sources = setOf(DataSource.TAG, DataSource.RULES), needsReview = false,
        ),
    )

    @Test fun ceroChipsVaciosYNivel2OcultoSinGenero() {
        val f = FacetEngine.compute(library, DjFilter(), emptyList(), "2026-12-27")
        // Nivel 2 (subgéneros) oculto cuando no hay ningún género seleccionado.
        assertTrue(f.subgenres.isEmpty())
        // Ningún chip tiene count == 0 (ej. Tranquilo / Enfoque no aparece porque tiene 0 canciones).
        assertTrue(f.moods.all { it.count > 0 })
        assertFalse(f.moods.any { it.value == "tranquilo" })
        assertTrue(f.genres.all { it.count > 0 })
        // Ordenados de mayor a menor cantidad.
        assertEquals(f.genres.sortedByDescending { it.count }.map { it.count }, f.genres.map { it.count })
    }

    @Test fun ejemplo1TristeFiltraGenerosYPermiteOrRockOBalada() {
        val f1 = FacetEngine.compute(library, DjFilter(moods = setOf("melancolico")), emptyList(), "2026-12-27")
        val genreIds = f1.genres.map { it.value }
        assertEquals(setOf("rock", "balada", "metal"), genreIds.toSet())
        assertFalse("cumbia" in genreIds)
        assertFalse("merengue" in genreIds)

        // Al marcar Rock y Balada → (Rock OR Balada) AND Melancólico, dejando fuera Metal (4).
        val filter = DjFilter(moods = setOf("melancolico"), genres = setOf("rock", "balada"))
        val res = FilterEngine.filter(library, filter, emptyList(), "2026-12-27").map { it.trackId }
        assertEquals(listOf(1L, 2L, 3L), res)
    }

    @Test fun ejemplo2EnergiaYMetalMuestraSoloSubgenerosDeMetalDisponibles() {
        val f = FacetEngine.compute(
            library,
            DjFilter(moods = setOf("energia"), genres = setOf("metal")),
            emptyList(),
            "2026-12-27",
        )
        assertEquals(setOf("heavy_metal", "extreme_metal"), f.subgenres.map { it.value }.toSet())
        assertFalse(f.subgenres.any { it.value == "thrash_metal" })
        assertFalse(f.subgenres.any { it.value == "hard_rock" })
    }

    @Test fun ejemplo3RockEnMasFiltrosOcultaPaisesSinRock() {
        val f = FacetEngine.compute(library, DjFilter(genres = setOf("rock")), emptyList(), "2026-12-27")
        val countryCodes = f.countries.map { it.value }.toSet()
        assertEquals(setOf("PE", "AR"), countryCodes)
        assertFalse("VE" in countryCodes)
        assertFalse("RU" in countryCodes)
    }

    // ---------- 3. CommandParser con estados de ánimo ----------

    @Test fun parserReconoceEstadosDeAnimoConGenerosYExclusiones() {
        val p1 = CommandParser.parse("rock triste")
        assertEquals(setOf("rock"), p1.genres)
        assertEquals(setOf("melancolico"), p1.moods)
        assertNull(p1.freeText)
        assertEquals(listOf(1L, 2L), FilterEngine.filter(library, p1, emptyList(), "2026-12-27").map { it.trackId })

        val p2 = CommandParser.parse("música romántica sin bachata")
        assertEquals(setOf("romantico"), p2.moods)
        assertEquals(setOf("bachata"), p2.excludeGenres)
        assertNull(p2.freeText)
        assertEquals(listOf(3L), FilterEngine.filter(library, p2, emptyList(), "2026-12-27").map { it.trackId })

        val p3 = CommandParser.parse("metal con energía")
        assertEquals(setOf("metal"), p3.genres)
        assertEquals(setOf("energia"), p3.moods)
        assertNull(p3.freeText)
        assertEquals(listOf(4L, 5L), FilterEngine.filter(library, p3, emptyList(), "2026-12-27").map { it.trackId })

        // "cumbia romántica" sigue siendo subgénero de cumbia sin romperse.
        val p4 = CommandParser.parse("cumbia romántica")
        assertEquals(setOf("cumbia_romantica"), p4.subgenres)
        assertTrue(p4.moods.isEmpty())
    }
}
