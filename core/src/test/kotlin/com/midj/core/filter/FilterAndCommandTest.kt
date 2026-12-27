package com.midj.core.filter

import com.midj.core.classify.DataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de Fase 3: órdenes en español sin conexión, filtros exactos, exclusiones por hoy/siempre,
 * colaboraciones, fusiones, filtro por origen y cero resultados sin rellenar.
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
            genres = setOf("cumbia"), subgenres = setOf("cumbia_colombiana_clasica"),
            country = "CO", language = "es", decade = 1960,
            sources = setOf(DataSource.TAG, DataSource.MUSICBRAINZ), needsReview = false,
        ),
        // 3. Cumbia mexicana sonidera
        FilterableTrack(
            trackId = 3, title = "Nunca es suficiente", album = "De Plaza en Plaza", artistDisplay = "Los Ángeles Azules",
            allArtistsNormalized = setOf("los angeles azules", "natalia lafourcade"),
            genres = setOf("cumbia"), subgenres = setOf("cumbia_sonidera"),
            country = "MX", language = "es", decade = 2010,
            sources = setOf(DataSource.AI, DataSource.MUSICBRAINZ), needsReview = false,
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
        // 7. Rock en inglés de los 80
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
    )

    private fun runOrder(order: String, exclusions: List<ExclusionRule> = emptyList(), today: String = "2026-12-27"): List<Long> =
        FilterEngine.filter(library, CommandParser.parse(order), exclusions, today).map { it.trackId }

    @Test fun cumbiaTraeDeTodosLosPaisesIncluyendoChichaYFusion() {
        assertEquals(listOf(1L, 2L, 3L, 8L), runOrder("cumbia"))
    }

    @Test fun cumbiaPeruanaSoloTraeDePeru() {
        assertEquals(listOf(1L), runOrder("cumbia peruana"))
        assertEquals(listOf(1L), runOrder("cumbia de Perú"))
    }

    @Test fun chichaSoloTraeSubgeneroChicha() {
        assertEquals(listOf(1L), runOrder("chicha"))
    }

    @Test fun salsaSinMarcAnthonyExcluyeSolistaYColaboraciones() {
        // Excluye 4 (solista) y 5 (colaboración con La India); deja solo 6 (Héctor Lavoe).
        assertEquals(listOf(6L), runOrder("salsa sin Marc Anthony"))
    }

    @Test fun rockEnInglesDeLos80() {
        assertEquals(listOf(7L), runOrder("rock en inglés de los 80"))
    }

    @Test fun fusionApareceEnAmbosGeneros() {
        assertTrue(8L in runOrder("cumbia"))
        assertTrue(8L in runOrder("rock"))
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
        // Hoy: ni Marc Anthony (4 y 5) ni track 6 → salsa queda vacía.
        assertTrue(runOrder("salsa", excl, today = "2026-12-27").isEmpty())
        // Mañana: la exclusión "por hoy" caducó (vuelven 4 y 5), pero la "para siempre" (6) sigue activa.
        assertEquals(listOf(4L, 5L), runOrder("salsa", excl, today = "2026-12-28"))
    }

    @Test fun exclusionPorAlbumYPorGenero() {
        val excl = listOf(
            ExclusionRule(1, ExclusionType.ALBUM, "clasicos", "Clásicos", ExclusionScope.FOREVER, "2026-12-27"),
            ExclusionRule(2, ExclusionType.GENRE, "rock", "Rock", ExclusionScope.FOREVER, "2026-12-27"),
        )
        // Track 2 excluido por álbum; track 8 excluido por género fusión rock → quedan 1 y 3.
        assertEquals(listOf(1L, 3L), runOrder("cumbia", excl))
    }

    @Test fun filtroPorOrigenYPorRevisar() {
        assertEquals(listOf(1L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.MANUAL)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(3L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.AI)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(8L), FilterEngine.filter(library, DjFilter(origins = setOf(OriginFilter.NEEDS_REVIEW)), emptyList(), "2026-12-27").map { it.trackId })
        assertEquals(listOf(8L), runOrder("cumbia por revisar"))
    }

    @Test fun serializacionDeFiltroParaListasGuardadas() {
        val f = CommandParser.parse("salsa de Puerto Rico sin Marc Anthony")
        val restored = DjFilterCodec.decode(DjFilterCodec.encode(f))
        assertEquals(f, restored)
    }
}
