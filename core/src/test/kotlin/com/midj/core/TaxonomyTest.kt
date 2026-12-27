package com.midj.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regla 10: chicha está dentro de cumbia; aparece al pedir "cumbia" y también sola. */
class TaxonomyTest {

    @Test fun chichaEsHijaDeCumbia() {
        assertEquals("cumbia", Taxonomy.parentOf("chicha"))
    }

    @Test fun pedirCumbiaIncluyeChicha() {
        assertTrue(Taxonomy.matches(setOf("cumbia"), setOf("chicha"), genreFilter = "cumbia"))
        // Aunque solo se guarde el subgénero, el género padre se deduce.
        assertTrue(Taxonomy.matches(emptySet(), setOf("chicha"), genreFilter = "cumbia"))
    }

    @Test fun pedirChichaSoloDaChicha() {
        assertTrue(Taxonomy.matches(setOf("cumbia"), setOf("chicha"), subgenreFilter = "chicha"))
        assertFalse(Taxonomy.matches(setOf("cumbia"), emptySet(), subgenreFilter = "chicha"))
        assertFalse(Taxonomy.matches(setOf("cumbia"), setOf("cumbia_villera"), subgenreFilter = "chicha"))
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
        assertEquals("reggaeton", Taxonomy.matchTag("REGUETÓN").genreId)
    }
}
