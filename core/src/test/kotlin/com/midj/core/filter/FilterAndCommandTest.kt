package com.midj.core.filter

import com.midj.core.classify.DataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de Fase 3 y Fase 4: órdenes en español sin conexión, filtros OR/AND multiselección,
 * Metal independiente de Rock, exclusiones, colaboraciones, fusiones, origen y cero resultados sin rellenar.
 */
class FilterAndCommandTest {

    private val library = listOf(
        // 1. Cumbia peruana (subgénero chicha)
        FilterableTrack(
            trackId = 1, title = "El Aguajal", album = "Éxitos", artistDisplay = "Los Shapis",
            allArtistsNormalized = setOf("los shapis"),
            genres = setOf("cumbia"), subgenres = setOf("chicha"),
            country = "PE", language = "es", decade = 1980,
            sources = setOf(DataSource.MANUAL, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 2. Cumbia colombiana clásica
        FilterableTrack(
            trackId = 2, title = "La Pollera Colorá", album = "Clásicos", artistDisplay = "Wilson Choperena",
            allArtistsNormalized = setOf("wilson choperena"),
            genres = setOf("cumbia"), subgenres = setOf("cumbia_clasica"),
            country = "CO", language = "es", decade = 1960,
            sources = setOf(DataSource.TAG, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 3. Cumbia norteña peruana (Grupo 5, Deezer + Wikidata)
        FilterableTrack(
            trackId = 3, title = "Motor y Motivo", album = "El Ritmo de Mi Corazón", artistDisplay = "Grupo 5",
            allArtistsNormalized = setOf("grupo 5"),
            genres = setOf("cumbia"), subgenres = setOf("cumbia_nortena"),
            country = "PE", language = "es", decade = 2000,
            sources = setOf(DataSource.DEEZER, DataSource.WIKIDATA), needsReview = false,
        ),
        // 4. Salsa de Marc Anthony (solista)
        FilterableTrack(
            trackId = 4, title = "Vivir Mi Vida", album = "3.0", artistDisplay = "Marc Anthony",
            allArtistsNormalized = setOf("marc anthony"),
            genres = setOf("salsa"), subgenres = setOf("salsa_romantica"),
            country = "PR", language = "es", decade = 2010,
            sources = setOf(DataSource.TAG, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 5. Salsa de La India feat. Marc Anthony (colaboración!)
        FilterableTrack(
            trackId = 5, title = "Vivir Lo Nuestro", album = "Dicen Que Soy", artistDisplay = "La India feat. Marc Anthony",
            allArtistsNormalized = setOf("la india", "marc anthony"),
            genres = setOf("salsa"), subgenres = setOf("salsa_romantica"),
            country = "PR", language = "es", decade = 1990,
            sources = setOf(DataSource.TAG, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 6. Salsa de Héctor Lavoe (sin Marc Anthony)
        FilterableTrack(
            trackId = 6, title = "Periódico de Ayer", album = "De Ti Depende", artistDisplay = "Héctor Lavoe",
            allArtistsNormalized = setOf("hector lavoe"),
            genres = setOf("salsa"), subgenres = setOf("salsa_dura"),
            country = "PR", language = "es", decade = 1970,
            sources = setOf(DataSource.TAG, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 7. Rock en inglés de los 80 (EE. UU.)
        FilterableTrack(
            trackId = 7, title = "Livin' on a Prayer", album = "Slippery When Wet", artistDisplay = "Bon Jovi",
            allArtistsNormalized = setOf("bon jovi"),
            genres = setOf("rock"), subgenres = setOf("hard_rock"),
            country = "US", language = "en", decade = 1980,
            sources = setOf(DataSource.TAG, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 8. Fusión cumbia + rock (sin país confirmado → Por revisar)
        FilterableTrack(
            trackId = 8, title = "Fusión Andina", album = "Mestizo", artistDisplay = "Banda Fusión",
            allArtistsNormalized = setOf("banda fusion"),
            genres = setOf("cumbia", "rock"), subgenres = emptySet(),
            country = null, language = "es", decade = 2000,
            sources = setOf(DataSource.TAG), needsReview = true,
        ),
        // 9. Rock peruano (Libido)
        FilterableTrack(
            trackId = 9, title = "En Esta Habitación", album = "Hembra", artistDisplay = "Libido",
            allArtistsNormalized = setOf("libido"),
            genres = setOf("rock"), subgenres = setOf("alternativo_indie"),
            country = "PE", language = "es", decade = 2000,
            sources = setOf(DataSource.ITUNES, DataSource.WIKIDATA), needsReview = false,
        ),
        // 10. Rock argentino (Soda Stereo)
        FilterableTrack(
            trackId = 10, title = "De Música Ligera", album = "Canción Animal", artistDisplay = "Soda Stereo",
            allArtistsNormalized = setOf("soda stereo"),
            genres = setOf("rock"), subgenres = setOf("rock_clasico"),
            country = "AR", language = "es", decade = 1990,
            sources = setOf(DataSource.TAG, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 11. Metal extremo (Abominable Putridity — Rusia; NUNCA debe mezclarse con Rock)
        FilterableTrack(
            trackId = 11, title = "Remnants of the Tortured", album = "The Anomalies of Artificial Origin",
            artistDisplay = "Abominable Putridity",
            allArtistsNormalized = setOf("abominable putridity"),
            genres = setOf("metal"), subgenres = setOf("extreme_metal"),
            country = "RU", language = "en", decade = 2010,
            sources = setOf(DataSource.AI, DataSource.WIKIDATA), needsReview = false,
        ),
    )

    private fun runOrder(order: String, exclusions: List<ExclusionRule> = emptyList(), today: String = "2026-12-27"): List<Long> =
        FilterEngine.filter(library, CommandParser.parse(order), exclusions, today).map { it.trackId }

    @Test fun cumbiaTraeDeTodosLosPaisesIncluyendoChichaYFusion() {
        assertEquals(listOf(1L, 2L, 3L, 8L), runOrder("cumbia"))
    }

    @Test fun cumbiaPeruanaSoloTraeDePeru() {
        assertEquals(listOf(1L, 3L), runOrder("cumbia peruana"))
        assertEquals(listOf(1L, 3L), runOrder("cumbia de Perú"))
    }

    @Test fun chichaSoloTraeSubgeneroChicha() {
        assertEquals(listOf(1L), runOrder("chicha"))
    }

    @Test fun salsaSinMarcAnthonyExcluyeSolistaYColaboraciones() {
        assertEquals(listOf(6L), runOrder("salsa sin Marc Anthony"))
    }

    @Test fun rockEnInglesDeLos80() {
        assertEquals(listOf(7L), runOrder("rock en inglés de los 80"))
    }

    @Test fun fusionApareceEnAmbosGeneros() {
        assertTrue(8L in runOrder("cumbia"))
        assertTrue(8L in runOrder("rock"))
    }

    @Test fun metalSeparadoDeRockEnFiltrosYOrdenes() {
        // Pedir "rock" NO trae Abominable Putridity (11).
        val rock = runOrder("rock")
        assertEquals(listOf(7L, 8L, 9L, 10L), rock)
        // Pedir "metal" o "metal extremo" trae solo 11 (y ningún rock).
        assertEquals(listOf(11L), runOrder("metal"))
        assertEquals(listOf(11L), runOrder("metal extremo"))
    }

    @Test fun logicaOrDentroDeMismaFilaYAndEntreFilas() {
        // Rock + (Perú OR Argentina) → trae Libido (9) y Soda Stereo (10), excluye Bon Jovi (US) y cumbia PE.
        val f = DjFilter(genres = setOf("rock"), countries = setOf("PE", "AR"))
        assertEquals(listOf(9L, 10L), FilterEngine.filter(library, f, emptyList(), "2026-12-27").map { it.trackId })

        // (Cumbia OR Salsa) + Perú → solo cumbia/salsa peruana (1 y 3), excluye salsa PR y cumbia CO.
        val f2 = DjFilter(genres = setOf("cumbia", "salsa"), countries = setOf("PE"))
        assertEquals(listOf(1L, 3L), FilterEngine.filter(library, f2, emptyList(), "2026-12-27").map { it.trackId })
    }

    @Test fun parserSoportaMultiplesPaisesYGenerosSinConexion() {
        val p1 = CommandParser.parse("rock de perú y argentina")
        assertEquals(setOf("rock"), p1.genres)
        assertEquals(setOf("PE", "AR"), p1.countries)
        assertNull(p1.freeText)
        assertEquals(listOf(9L, 10L), runOrder("rock de perú y argentina"))

        val p2 = CommandParser.parse("cumbia y salsa sin grupo 5")
        assertEquals(setOf("cumbia", "salsa"), p2.genres)
        assertEquals(setOf("grupo 5"), p2.excludeArtists)
        assertNull(p2.freeText)
        assertEquals(listOf(1L, 2L, 4L, 5L, 6L, 8L), runOrder("cumbia y salsa sin grupo 5"))
    }

    @Test fun sinResultadosNoRellenaConOtrasCanciones() {
        assertTrue(runOrder("tango").isEmpty())
        assertTrue(runOrder("salsa japonesa").isEmpty())
        assertTrue(runOrder("cumbia de los 50").isEmpty())
        assertTrue(runOrder("artista inventado xyz").isEmpty())
    }

    @Test fun exclusionesPorHoyCaducanAlDiaSiguienteYParaSiemprePersisten() {
        val excl = listOf(
            ExclusionRule(1, ExclusionType.ARTIST, "marc anthony", "Marc Anthony", ExclusionScope.TODAY, "2026-12-27"),
            ExclusionRule(2, ExclusionType.TRACK, "6", "Periódico de Ayer", ExclusionScope.FOREVER, "2026-12-27"),
        )
        assertTrue(runOrder("salsa", excl, today = "2026-12-27").isEmpty())
        assertEquals(listOf(4L, 5L), runOrder("salsa", excl, today = "2026-12-28"))
    }

    @Test fun exclusionPorAlbumYPorGenero() {
        val excl = listOf(
            ExclusionRule(1, ExclusionType.ALBUM, "clasicos", "Clásicos", ExclusionScope.FOREVER, "2026-12-27"),
            ExclusionRule(2, ExclusionType.GENRE, "rock", "Rock", ExclusionScope.FOREVER, "2026-12-27"),
        )
        assertEquals(listOf(1L, 3L), runOrder("cumbia", excl))
    }

    @Test fun filtroPorOrigenIncluyendoDeezerItunesWikidata() {
        assertEquals(listOf(1L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.MANUAL)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(3L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.DEEZER)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(9L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.ITUNES)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(3L, 9L, 11L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.WIKIDATA)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(11L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.AI)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(8L), runOrder("cumbia por revisar"))
    }

    @Test fun serializacionDeFiltroParaListasGuardadas() {
        val f = CommandParser.parse("salsa de Puerto Rico sin Marc Anthony")
        val restored = DjFilterCodec.decode(DjFilterCodec.encode(f))
        assertEquals(f, restored)
    }
}
