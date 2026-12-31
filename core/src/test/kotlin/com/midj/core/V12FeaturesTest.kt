package com.midj.core

import com.midj.core.filter.FastScrollLabelFormatter
import com.midj.core.filter.SortDirection
import com.midj.core.filter.SortableTrackMeta
import com.midj.core.filter.TrackSortConfig
import com.midj.core.filter.TrackSortEngine
import com.midj.core.filter.TrackSortField
import com.midj.core.lyrics.LrcParser
import com.midj.core.lyrics.LyricsQueryCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Pruebas unitarias v1.2:
 *  - Orden cronológico por DATE_MODIFIED (modifiedAt) con desempate DATE_ADDED y título + trackNumber en álbumes
 *  - Etiquetas coherentes del Fast Scroller (A–Z, #, "Dic 2026", "Nov 2026", año, duración)
 *  - Limpieza de consultas LRCLIB y parser nativo `.lrc` con búsqueda binaria de verso activo
 */
class V12FeaturesTest {

    @Test fun ordenFechaUsaDateModifiedAntesQueDateAddedYDesempataPorAddedYTitulo() {
        val nov2026Sec = ZonedDateTime.of(2026, 11, 10, 12, 0, 0, 0, ZoneOffset.UTC).toEpochSecond()
        val dic2026Ms = ZonedDateTime.of(2026, 12, 20, 12, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val scanHoyMs = ZonedDateTime.of(2026, 12, 31, 15, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()

        // Simula descargas de Telegram movidas a Música: todas tienen el mismo scannedAt (scanHoyMs),
        // pero su DATE_MODIFIED real es diferente (mezclando segundos y milisegundos).
        val items = listOf(
            SortableTrackMeta(1, "Vieja", "A", null, 2020, 180_000, addedAt = scanHoyMs, modifiedAt = nov2026Sec),
            SortableTrackMeta(2, "Beta", "B", null, 2024, 200_000, addedAt = scanHoyMs, modifiedAt = dic2026Ms),
            SortableTrackMeta(3, "Alfa", "C", null, 2024, 210_000, addedAt = scanHoyMs, modifiedAt = dic2026Ms),
            SortableTrackMeta(4, "Reciente2", "D", null, 2025, 190_000, addedAt = scanHoyMs + 5000, modifiedAt = dic2026Ms),
        )

        // Más recientes primero (DESC):
        // dic2026Ms gana sobre nov2026Sec; entre los de dic2026Ms, desempata addedAt DESC (4 va primero),
        // y entre 2 y 3 (mismo modifiedAt y mismo addedAt), desempata título A→Z (Alfa antes que Beta).
        val sortedDesc = TrackSortEngine.sort(
            items,
            TrackSortConfig(TrackSortField.DATE_ADDED, SortDirection.DESC),
        ) { it }
        assertEquals(listOf(4L, 3L, 2L, 1L), sortedDesc.map { it.id })
    }

    @Test fun ordenPorAlbumYArtistaRespetaNumeroDePista() {
        val items = listOf(
            SortableTrackMeta(1, "Canción Z", "Grupo 5", "Éxitos", 2005, 180_000, 100L, trackNumber = 1),
            SortableTrackMeta(2, "Canción A", "Grupo 5", "Éxitos", 2005, 180_000, 100L, trackNumber = 2),
            SortableTrackMeta(3, "Sin número", "Grupo 5", "Éxitos", 2005, 180_000, 100L, trackNumber = null),
        )
        val byAlbum = TrackSortEngine.sort(items, TrackSortConfig(TrackSortField.ALBUM, SortDirection.ASC)) { it }
        assertEquals(listOf(1L, 2L, 3L), byAlbum.map { it.id })

        val byArtist = TrackSortEngine.sort(items, TrackSortConfig(TrackSortField.ARTIST, SortDirection.ASC)) { it }
        assertEquals(listOf(1L, 2L, 3L), byArtist.map { it.id })
    }

    @Test fun fastScrollLabelsSonCoherentesConCadaOrden() {
        val dic2026 = ZonedDateTime.of(2026, 12, 15, 10, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        val nov2026Sec = ZonedDateTime.of(2026, 11, 3, 10, 0, 0, 0, ZoneOffset.UTC).toEpochSecond()

        val angel = SortableTrackMeta(1, "Ángel Caído", "3 Doors Down", "Away", 2002, 237_000, 0L, modifiedAt = dic2026)
        val numTrack = SortableTrackMeta(2, "21 Guns", "Óscar D'León", "Clásicos", 2009, 321_000, 0L, modifiedAt = nov2026Sec)

        // Título -> A–Z (sin tilde) y #
        assertEquals("A", FastScrollLabelFormatter.labelForTrack(angel, TrackSortField.TITLE, 0, zoneId = ZoneOffset.UTC))
        assertEquals("#", FastScrollLabelFormatter.labelForTrack(numTrack, TrackSortField.TITLE, 1, zoneId = ZoneOffset.UTC))

        // Artista -> A–Z y #
        assertEquals("#", FastScrollLabelFormatter.labelForTrack(angel, TrackSortField.ARTIST, 0, zoneId = ZoneOffset.UTC))
        assertEquals("O", FastScrollLabelFormatter.labelForTrack(numTrack, TrackSortField.ARTIST, 1, zoneId = ZoneOffset.UTC))

        // Fecha de agregado -> "Dic 2026", "Nov 2026"
        assertEquals("Dic 2026", FastScrollLabelFormatter.labelForTrack(angel, TrackSortField.DATE_ADDED, 0, zoneId = ZoneOffset.UTC))
        assertEquals("Nov 2026", FastScrollLabelFormatter.labelForTrack(numTrack, TrackSortField.DATE_ADDED, 1, zoneId = ZoneOffset.UTC))

        // Año y duración
        assertEquals("2002", FastScrollLabelFormatter.labelForTrack(angel, TrackSortField.YEAR, 0, zoneId = ZoneOffset.UTC))
        assertEquals("3:57", FastScrollLabelFormatter.labelForTrack(angel, TrackSortField.DURATION, 0, zoneId = ZoneOffset.UTC))
    }

    @Test fun limpiadorDeConsultasLrclibEliminaRuidoDeTitulosYArtistas() {
        assertEquals("Lamento Boliviano", LyricsQueryCleaner.cleanTitle("Lamento Boliviano (En Vivo)"))
        assertEquals("Bohemian Rhapsody", LyricsQueryCleaner.cleanTitle("Bohemian Rhapsody - Remastered 2011"))
        assertEquals("Motor y Motivo", LyricsQueryCleaner.cleanTitle("Motor y Motivo [Official Video] (HD)"))
        assertEquals("Here Without You", LyricsQueryCleaner.cleanTitle("Here Without You (Radio Edit)"))
        assertEquals("La Bilirrubina", LyricsQueryCleaner.cleanTitle("La Bilirrubina (feat. Juan Luis Guerra)"))
        assertEquals("Grupo 5", LyricsQueryCleaner.cleanArtist("Grupo 5 feat. Alberto Barros"))
        assertEquals("Marc Anthony", LyricsQueryCleaner.cleanArtist("Marc Anthony, Bad Bunny"))
    }

    @Test fun parserLrcSoportaMultiplesMarcasOffsetYSincronizacionEnTiempoReal() {
        val lrc = """
            [ar:Artista Prueba]
            [ti:Canción Prueba]
            [offset:0]
            [00:05.50]Primer verso
            [00:12.00][00:45.250]Estribillo repetido
            [00:20.10]<00:20.50>Verso con etiquetas inline
        """.trimIndent()

        val parsed = LrcParser.parse(lrc)
        assertTrue(parsed.isSynced)
        assertEquals(4, parsed.lines.size)
        assertEquals(5_500L, parsed.lines[0].timeMs)
        assertEquals("Primer verso", parsed.lines[0].text)
        assertEquals(12_000L, parsed.lines[1].timeMs)
        assertEquals("Estribillo repetido", parsed.lines[1].text)
        assertEquals(20_100L, parsed.lines[2].timeMs)
        assertEquals("Verso con etiquetas inline", parsed.lines[2].text)
        assertEquals(45_250L, parsed.lines[3].timeMs)
        assertEquals("Estribillo repetido", parsed.lines[3].text)

        // Sincronización por búsqueda binaria
        assertEquals(-1, LrcParser.findActiveLineIndex(parsed.lines, 2_000L))
        assertEquals(0, LrcParser.findActiveLineIndex(parsed.lines, 5_500L))
        assertEquals(0, LrcParser.findActiveLineIndex(parsed.lines, 11_999L))
        assertEquals(1, LrcParser.findActiveLineIndex(parsed.lines, 15_000L))
        assertEquals(2, LrcParser.findActiveLineIndex(parsed.lines, 30_000L))
        assertEquals(3, LrcParser.findActiveLineIndex(parsed.lines, 60_000L))

        // Respaldo a texto plano sin marcas de tiempo
        val plain = LrcParser.parse(null, "Línea uno\nLínea dos")
        assertFalse(plain.isSynced)
        assertEquals("Línea uno\nLínea dos", plain.plainText)
    }
}
