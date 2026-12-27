package com.midj.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regla 3: década por canción según DATE; reediciones/recopilaciones → Por revisar. */
class DecadeRulesTest {

    @Test fun decadaDesdeDateCompleto() {
        val r = DecadeRules.evaluate("1987-05-12", "Vivir", "Tema", "Artista")
        assertEquals(1987, r.year)
        assertEquals(1980, r.decade)
        assertTrue(r.confirmed)
        assertNull(r.reviewReason)
    }

    @Test fun decadaDesdeAnio() {
        val r = DecadeRules.evaluate("2003", "Álbum", "Tema", null)
        assertEquals(2000, r.decade)
        assertTrue(r.confirmed)
    }

    @Test fun sinFechaVaAPorRevisar() {
        val r = DecadeRules.evaluate(null, "Álbum", "Tema", null)
        assertNull(r.decade)
        assertFalse(r.confirmed)
        assertTrue(r.reviewReason!!.contains("fecha"))
    }

    @Test fun fechaInvalida() {
        assertFalse(DecadeRules.evaluate("0000", "A", "T", null).confirmed)
        assertFalse(DecadeRules.evaluate("desconocido", "A", "T", null).confirmed)
    }

    @Test fun remasterEnTitulo() {
        val r = DecadeRules.evaluate("2011", "Album", "Bohemian Rhapsody - Remastered 2011", null)
        assertEquals(2010, r.decade)
        assertFalse(r.confirmed)
    }

    @Test fun grandesExitosEnAlbum() {
        val r = DecadeRules.evaluate("2005", "Grandes Éxitos", "Tema de 1975", "Los Shapis")
        assertFalse(r.confirmed)
        assertTrue(r.reviewReason!!.contains("recopilación"))
    }

    @Test fun variousArtists() {
        assertFalse(DecadeRules.evaluate("2010", "Cumbias del Recuerdo", "T", "Various Artists").confirmed)
    }

    @Test fun deluxe() {
        assertFalse(DecadeRules.evaluate("2020", "Disco (Deluxe Edition)", "T", null).confirmed)
    }

    @Test fun tituloConPalabrasComunesNoEsRecopilacion() {
        // "Lo mejor de mi vida" es un título normal: las palabras de recopilación solo se buscan en el álbum.
        val r = DecadeRules.evaluate("2009", "Álbum normal", "Lo mejor de mi vida", null)
        assertTrue(r.confirmed)
    }

    @Test fun palabraDentroDeOtraNoCuenta() {
        // "Chitos" contiene "hits" pero no es la palabra "hits".
        assertTrue(DecadeRules.evaluate("1999", "Chitos y más", "T", null).confirmed)
    }
}
