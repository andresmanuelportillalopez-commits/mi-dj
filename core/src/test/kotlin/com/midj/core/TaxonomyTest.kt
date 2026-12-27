package com.midj.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regla 10 + Fase 4: chicha dentro de cumbia; Metal independiente de Rock; migración heredada. */
class TaxonomyTest {

    @Test fun chichaEsHijaDeCumbia() {
        assertEquals("cumbia", Taxonomy.parentOf("chicha"))
    }

    @Test fun pedirCumbiaIncluyeChicha() {
        assertTrue(Taxonomy.matches(setOf("cumbia"), setOf("chicha"), genreFilter = "cumbia"))
        assertTrue(Taxonomy.matches(emptySet(), setOf("chicha"), genreFilter = "cumbia"))
    }

    @Test fun pedirChichaSoloDaChicha() {
        assertTrue(Taxonomy.matches(setOf("cumbia"), setOf("chicha"), subgenreFilter = "chicha"))
        assertFalse(Taxonomy.matches(setOf("cumbia"), emptySet(), subgenreFilter = "chicha"))
        assertFalse(Taxonomy.matches(setOf("cumbia"), setOf("cumbia_nortena"), subgenreFilter = "chicha"))
    }

    @Test fun metalEsGeneroIndependienteDeRock() {
        val brutal = Taxonomy.matchTag("Brutal Death Metal")
        assertEquals("metal", brutal.genreId)
        assertEquals("extreme_metal", brutal.subgenreId)

        val slam = Taxonomy.matchTag("Slamming Brutal Death Metal")
        assertEquals("metal", slam.genreId)
        assertEquals("extreme_metal", slam.subgenreId)

        val thrash = Taxonomy.matchTag("Thrash Metal")
        assertEquals("metal", thrash.genreId)
        assertEquals("thrash_metal", thrash.subgenreId)

        // Una pista de Metal NO aparece al pedir Rock, y Rock NO aparece al pedir Metal.
        assertFalse(Taxonomy.matches(setOf("metal"), setOf("extreme_metal"), genreFilter = "rock"))
        assertTrue(Taxonomy.matches(setOf("metal"), setOf("extreme_metal"), genreFilter = "metal"))
        assertFalse(Taxonomy.matches(setOf("rock"), setOf("hard_rock"), genreFilter = "metal"))
    }

    @Test fun migracionHeredadaSeparaRockYMetal() {
        val (genres, subs) = Taxonomy.migrateLegacy(listOf("rock"), listOf("metal"))
        assertEquals(listOf("metal"), genres)
        assertTrue(subs.isEmpty())
    }

    @Test fun fusionApareceEnCadaGenero() {
        val g = setOf("cumbia", "rock")
        assertTrue(Taxonomy.matches(g, emptySet(), genreFilter = "cumbia"))
        assertTrue(Taxonomy.matches(g, emptySet(), genreFilter = "rock"))
        assertFalse(Taxonomy.matches(g, emptySet(), genreFilter = "salsa"))
    }

    @Test fun etiquetaChicha() {
        val m = Taxonomy.matchTag("Chicha")
        assertEquals("cumbia", m.genreId)
        assertEquals("chicha", m.subgenreId)
    }

    @Test fun etiquetaCumbiaPeruanaDaPistaDePais() {
        val m = Taxonomy.matchTag("Cumbia Peruana")
        assertEquals("cumbia", m.genreId)
        assertNull(m.subgenreId)
        assertEquals("PE", m.countryHint)
    }

    @Test fun etiquetaGeneralNoConfirma() {
        val m = Taxonomy.matchTag("Latin")
        assertTrue(m.tooGeneral)
        assertNull(m.genreId)
    }

    @Test fun etiquetaDesconocidaNoInventa() {
        val m = Taxonomy.matchTag("Zzz raro")
        assertNull(m.genreId)
        assertNull(m.subgenreId)
        assertFalse(m.tooGeneral)
    }

    @Test fun acentosYMayusculas() {
        assertEquals("urbano_reggaeton", Taxonomy.matchTag("REGUETÓN").genreId)
    }
}
