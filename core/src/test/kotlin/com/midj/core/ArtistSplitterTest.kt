package com.midj.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Regla 9: separación de artistas. */
class ArtistSplitterTest {

    private fun names(list: List<ArtistCredit>) = list.map { it.name }

    @Test fun usaArtistsPrimero() {
        val r = ArtistSplitter.split(listOf("Grupo 5", "Marc Anthony"), "Grupo 5 & Marc Anthony", "Tema")
        assertEquals(listOf("Grupo 5", "Marc Anthony"), names(r))
        assert(r.all { it.role == ArtistRole.MAIN })
    }

    @Test fun artistsConPuntoYComaEnUnSoloValor() {
        val r = ArtistSplitter.split(listOf("Bad Bunny; Jhay Cortez"), "Bad Bunny & Jhay Cortez", null)
        assertEquals(listOf("Bad Bunny", "Jhay Cortez"), names(r))
    }

    @Test fun noCortaPorAmpersand() {
        val r = ArtistSplitter.split(emptyList(), "Hermanos Yaipén & Corazón Serrano", null)
        assertEquals(listOf("Hermanos Yaipén & Corazón Serrano"), names(r))
    }

    @Test fun noCortaPorX() {
        val r = ArtistSplitter.split(emptyList(), "Rauw Alejandro x Mr. Naisgai", null)
        assertEquals(listOf("Rauw Alejandro x Mr. Naisgai"), names(r))
    }

    @Test fun noCortaPorCon() {
        val r = ArtistSplitter.split(emptyList(), "Pedro Suárez-Vértiz con Orquesta", null)
        assertEquals(listOf("Pedro Suárez-Vértiz con Orquesta"), names(r))
    }

    @Test fun noCortaNombresConY() {
        val r = ArtistSplitter.split(emptyList(), "Jesse y Joy", null)
        assertEquals(listOf("Jesse y Joy"), names(r))
    }

    @Test fun featComoRespaldoEnArtist() {
        val r = ArtistSplitter.split(emptyList(), "Marc Anthony feat. Will Smith", null)
        assertEquals(listOf("Marc Anthony", "Will Smith"), names(r))
        assertEquals(ArtistRole.MAIN, r[0].role)
        assertEquals(ArtistRole.FEAT, r[1].role)
    }

    @Test fun ftEntreParentesisEnArtist() {
        val r = ArtistSplitter.split(emptyList(), "Gilberto Santa Rosa (ft. Victor Manuelle)", null)
        assertEquals(listOf("Gilberto Santa Rosa", "Victor Manuelle"), names(r))
    }

    @Test fun featEnTituloSoloSiNoHayArtists() {
        val r = ArtistSplitter.split(emptyList(), "India", "Vivir lo nuestro (feat. Marc Anthony)")
        assertEquals(listOf("India", "Marc Anthony"), names(r))
        assertEquals(ArtistRole.FEAT, r[1].role)
    }

    @Test fun featNoCortaElColaboradorPorAmpersand() {
        val r = ArtistSplitter.split(emptyList(), "Daddy Yankee feat. Wisin & Yandel", null)
        assertEquals(listOf("Daddy Yankee", "Wisin & Yandel"), names(r))
    }

    @Test fun sinDuplicados() {
        val r = ArtistSplitter.split(listOf("Marc Anthony", "marc anthony"), null, null)
        assertEquals(1, r.size)
    }

    @Test fun vacio() {
        assertEquals(0, ArtistSplitter.split(emptyList(), "  ", null).size)
    }
}
