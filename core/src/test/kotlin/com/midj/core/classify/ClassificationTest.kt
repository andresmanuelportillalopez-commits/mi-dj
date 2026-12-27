package com.midj.core.classify

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas de Fase 2 (regla 11):
 *  - Punto 2 (género por canción, país por artista, varios géneros del artista → difícil)
 *  - Sin clave / IA apagada (0 llamadas a IA)
 *  - Con clave (solo difíciles van a IA, en lotes, guardando cada respuesta)
 *  - Error 429 (conserva lo confirmado y lo ya guardado, marca Por revisar, lee Retry-After / RetryInfo)
 *  - Baja confianza de IA (no inventa, conserva lo confirmado, marca Por revisar)
 *  - Corrección manual siempre gana + origen guardado por cada dato
 *  - Exportar/importar correcciones JSON
 */
class ClassificationTest {

    private fun track(
        id: Long,
        title: String = "Tema $id",
        tagGenres: List<String> = emptyList(),
        artistId: Long = 10L,
        artistName: String = "Artista $artistId",
        decadeFromDate: Int? = 1990,
        decadeConfirmed: Boolean = true,
    ) = TrackInput(
        trackId = id,
        title = title,
        album = "Álbum $id",
        albumArtist = artistName,
        date = decadeFromDate?.toString(),
        year = decadeFromDate,
        decadeFromDate = decadeFromDate,
        decadeConfirmed = decadeConfirmed,
        decadeReview = if (decadeConfirmed) null else "Parece reedición",
        tagGenres = tagGenres,
        isrc = null,
        mainArtistId = artistId,
        mainArtistName = artistName,
        allArtists = listOf(artistName),
    )

    // ---------- Punto 2: género por canción, país por artista ----------

    @Test fun artistaConVariosGenerosNoAsignaTodosYMarcaDificil() {
        val artist = RuleClassifier.classifyArtist(
            artistId = 1,
            manual = null,
            mb = MbArtistInfo(mbid = "mb-1", country = "CO", genres = listOf("Salsa", "Cumbia", "Vallenato")),
        )
        val res = RuleClassifier.classifyTrack(
            input = track(id = 100, tagGenres = emptyList(), artistId = 1),
            manualTrack = null,
            artistClass = artist,
            mbTrack = null,
        )
        // País del artista sí queda confirmado por MusicBrainz.
        assertEquals("CO", res.country?.value)
        assertEquals(DataSource.MUSICBRAINZ, res.country?.source)
        // Género NO se rellena con los 3 del artista: queda vacío y difícil.
        assertTrue(res.genres.isEmpty())
        assertTrue(res.isDifficult)
        assertTrue(ReviewReason.MULTIPLE_ARTIST_GENRES in res.reviewReasons)
        assertEquals(listOf("salsa", "cumbia", "vallenato"), res.genreHints)
    }

    @Test fun artistaConUnSoloGeneroSiSeAsigna() {
        val artist = RuleClassifier.classifyArtist(
            artistId = 2,
            manual = null,
            mb = MbArtistInfo(mbid = "mb-2", country = "PE", genres = listOf("Chicha")),
        )
        val res = RuleClassifier.classifyTrack(
            input = track(id = 101, tagGenres = emptyList(), artistId = 2),
            manualTrack = null,
            artistClass = artist,
            mbTrack = null,
        )
        assertEquals(listOf("cumbia"), res.genres.map { it.value })
        assertEquals(listOf("chicha"), res.subgenres.map { it.value })
        assertEquals(DataSource.MUSICBRAINZ, res.genres.first().source)
        assertFalse(res.isDifficult)
        assertFalse(res.needsReview)
    }

    @Test fun generoDeCancionGanaSobreGenerosMultiplesDelArtista() {
        val artist = RuleClassifier.classifyArtist(
            artistId = 3,
            manual = null,
            mb = MbArtistInfo(mbid = "mb-3", country = "PR", genres = listOf("Salsa", "Pop", "Balada")),
        )
        val res = RuleClassifier.classifyTrack(
            input = track(id = 102, tagGenres = listOf("Salsa"), artistId = 3),
            manualTrack = null,
            artistClass = artist,
            mbTrack = null,
        )
        assertEquals(listOf("salsa"), res.genres.map { it.value })
        assertEquals(DataSource.TAG, res.genres.first().source)
        assertEquals("PR", res.country?.value)
        assertFalse(res.isDifficult)
    }

    @Test fun generoGeneralYDatosContradictoriosSonDificiles() {
        val artist = RuleClassifier.classifyArtist(4, null, MbArtistInfo(country = "PE"))

        val general = RuleClassifier.classifyTrack(
            input = track(id = 103, tagGenres = listOf("Latin"), artistId = 4),
            manualTrack = null,
            artistClass = artist,
            mbTrack = null,
        )
        assertTrue(general.genres.isEmpty())
        assertTrue(general.isDifficult)
        assertTrue(ReviewReason.TOO_GENERAL_GENRE in general.reviewReasons)

        val conflict = RuleClassifier.classifyTrack(
            input = track(id = 104, tagGenres = listOf("Salsa"), artistId = 4),
            manualTrack = null,
            artistClass = artist,
            mbTrack = MbTrackInfo(recordingGenres = listOf("Rock")),
        )
        assertTrue(conflict.genres.isEmpty())
        assertTrue(conflict.isDifficult)
        assertTrue(ReviewReason.CONFLICTING_GENRE in conflict.reviewReasons)
    }

    // ---------- Sin clave / con clave / solo difíciles en lotes ----------

    @Test fun sinClaveNoLlamaAIaYConservaConfirmados() = runBlocking {
        var aiCalls = 0
        val fakeAi = object : AiClassifierClient {
            override suspend fun classifyBatch(batch: List<AiTrackPrompt>): AiBatchResult {
                aiCalls++
                return AiBatchResult.Success(emptyList())
            }
        }
        val saved = LinkedHashMap<Long, TrackClassification>()
        val summary = ClassificationOrchestrator(fakeAi).run(
            tracks = listOf(
                track(1, tagGenres = listOf("Cumbia"), artistId = 1),
                track(2, tagGenres = listOf("Latin"), artistId = 1),
            ),
            manualTracks = emptyMap(),
            manualArtists = emptyMap(),
            mbTracks = emptyMap(),
            mbArtists = mapOf(1L to MbArtistInfo(country = "PE")),
            config = ClassificationConfig(aiEnabled = true, hasApiKey = false, isOnline = true),
            onSaveArtist = {},
            onSaveTracks = { list -> list.forEach { saved[it.trackId] = it } },
        )

        assertEquals(0, aiCalls)
        assertEquals(0, summary.aiBatchesSent)
        assertEquals(1, summary.difficultCount)
        // Canción 1 quedó completa por reglas; canción 2 conservó país PE y quedó Por revisar.
        assertFalse(saved[1L]!!.needsReview)
        assertEquals("PE", saved[2L]!!.country?.value)
        assertTrue(saved[2L]!!.needsReview)
        assertTrue(ReviewReason.TOO_GENERAL_GENRE in saved[2L]!!.reviewReasons)
    }

    @Test fun conClaveSoloEnviaDificilesEnLotesYGuardaCadaLote() = runBlocking {
        val sentIdsPerBatch = mutableListOf<List<Long>>()
        val fakeAi = object : AiClassifierClient {
            override suspend fun classifyBatch(batch: List<AiTrackPrompt>): AiBatchResult {
                sentIdsPerBatch += batch.map { it.trackId }
                return AiBatchResult.Success(batch.map { p ->
                    AiTrackPrediction(
                        trackId = p.trackId,
                        genres = listOf("cumbia"),
                        subgenres = listOf("chicha"),
                        country = "PE",
                        language = "es",
                        confidence = 0.92f,
                    )
                })
            }
        }
        val saveEvents = mutableListOf<List<Long>>()
        val saved = LinkedHashMap<Long, TrackClassification>()
        val tracks = listOf(
            track(1, tagGenres = listOf("Salsa"), artistId = 1),   // fácil (no debe ir a IA)
            track(2, tagGenres = listOf("Latin"), artistId = 1),   // difícil (sin género)
            track(3, tagGenres = emptyList(), artistId = 2),       // difícil (sin género ni país)
            track(4, tagGenres = listOf("Tropical"), artistId = 2),// difícil (general y sin país)
        )
        val summary = ClassificationOrchestrator(fakeAi).run(
            tracks = tracks,
            manualTracks = emptyMap(),
            manualArtists = emptyMap(),
            mbTracks = emptyMap(),
            mbArtists = mapOf(1L to MbArtistInfo(country = "CO")),
            config = ClassificationConfig(aiEnabled = true, hasApiKey = true, isOnline = true, batchSize = 2),
            onSaveArtist = {},
            onSaveTracks = { list ->
                saveEvents += list.map { it.trackId }
                list.forEach { saved[it.trackId] = it }
            },
        )

        // Solo 2, 3, 4 fueron a la IA (en 2 lotes de tamaño 2 y 1). La canción 1 nunca se envió.
        assertEquals(listOf(listOf(2L, 3L), listOf(4L)), sentIdsPerBatch)
        assertEquals(2, summary.aiBatchesSent)
        // Guardado incremental: 1 guardado de reglas + 1 por cada lote de IA = 3 guardados.
        assertEquals(3, saveEvents.size)
        // Canción 2: país CO de MB NO fue pisado por PE de la IA; género sí vino de IA.
        assertEquals("CO", saved[2L]!!.country?.value)
        assertEquals(DataSource.MUSICBRAINZ, saved[2L]!!.country?.source)
        assertEquals(listOf("cumbia"), saved[2L]!!.genres.map { it.value })
        assertEquals(listOf("chicha"), saved[2L]!!.subgenres.map { it.value })
        assertEquals(DataSource.AI, saved[2L]!!.genres.first().source)
        assertFalse(saved[2L]!!.needsReview)
        // Canción 3: obtuvo país PE y género de IA.
        assertEquals("PE", saved[3L]!!.country?.value)
        assertEquals(DataSource.AI, saved[3L]!!.country?.source)
    }

    // ---------- Error 429 y baja confianza ----------

    @Test fun error429ConservaConfirmadosYLotesPreviosYMarcaPorRevisar() = runBlocking {
        var call = 0
        val fakeAi = object : AiClassifierClient {
            override suspend fun classifyBatch(batch: List<AiTrackPrompt>): AiBatchResult {
                call++
                return if (call == 1) {
                    AiBatchResult.Success(batch.map {
                        AiTrackPrediction(it.trackId, genres = listOf("salsa"), confidence = 0.9f)
                    })
                } else {
                    AiBatchResult.RateLimited(retryAfterSeconds = 45, message = "HTTP 429")
                }
            }
        }
        val saved = LinkedHashMap<Long, TrackClassification>()
        val summary = ClassificationOrchestrator(fakeAi).run(
            tracks = listOf(
                track(1, tagGenres = emptyList(), artistId = 1),
                track(2, tagGenres = emptyList(), artistId = 1),
            ),
            manualTracks = emptyMap(),
            manualArtists = emptyMap(),
            mbTracks = emptyMap(),
            mbArtists = mapOf(1L to MbArtistInfo(country = "PE")),
            config = ClassificationConfig(aiEnabled = true, hasApiKey = true, isOnline = true, batchSize = 1),
            onSaveArtist = {},
            onSaveTracks = { list -> list.forEach { saved[it.trackId] = it } },
        )

        assertTrue(summary.rateLimited)
        assertEquals(45L, summary.retryAfterSeconds)
        // Lote 1 (canción 1) se guardó y sigue intacto.
        assertEquals(listOf("salsa"), saved[1L]!!.genres.map { it.value })
        assertFalse(saved[1L]!!.needsReview)
        // Lote 2 (canción 2) conservó país PE de MusicBrainz, no inventó género y quedó Por revisar (429).
        assertEquals("PE", saved[2L]!!.country?.value)
        assertEquals(DataSource.MUSICBRAINZ, saved[2L]!!.country?.source)
        assertTrue(saved[2L]!!.genres.isEmpty())
        assertTrue(ReviewReason.AI_RATE_LIMITED in saved[2L]!!.reviewReasons)
        assertTrue(saved[2L]!!.needsReview)
    }

    @Test fun bajaConfianzaNoInventaYMarcaPorRevisar() {
        val base = RuleClassifier.classifyTrack(
            input = track(50, tagGenres = listOf("Latin"), artistId = 1),
            manualTrack = null,
            artistClass = RuleClassifier.classifyArtist(1, null, MbArtistInfo(country = "MX")),
            mbTrack = null,
        )
        val (merged, artistCountry) = AiResultMerger.merge(
            base = base,
            prediction = AiTrackPrediction(50, genres = listOf("rock"), country = "US", confidence = 0.45f),
            manualTrack = null,
            manualArtist = null,
        )
        assertNull(artistCountry)
        assertEquals("MX", merged.country?.value)
        assertTrue(merged.genres.isEmpty())
        assertTrue(ReviewReason.LOW_AI_CONFIDENCE in merged.reviewReasons)
    }

    @Test fun parseaRetryAfterYRetryInfoYRespuestaGemini() {
        assertEquals(30L, GeminiJsonCodec.parseRetryAfterSeconds("30", null))
        val errJson = """{"error":{"code":429,"details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"42.2s"}]}}"""
        assertEquals(43L, GeminiJsonCodec.parseRetryAfterSeconds(null, errJson))

        val okJson = """{"candidates":[{"content":{"parts":[{"text":"{\"items\":[{\"trackId\":7,\"genres\":[\"cumbia\"],\"subgenres\":[\"chicha\"],\"country\":\"PE\",\"language\":\"es\",\"confidence\":0.91}]}"}]}}]}"""
        val parsed = GeminiJsonCodec.parseGenerateContentResponse(okJson)
        assertEquals(1, parsed.size)
        assertEquals(7L, parsed[0].trackId)
        assertEquals(listOf("chicha"), parsed[0].subgenres)
    }

    // ---------- Corrección manual gana siempre ----------

    @Test fun correccionManualGanaSobreEtiquetaMbEIa() = runBlocking {
        val fakeAi = object : AiClassifierClient {
            override suspend fun classifyBatch(batch: List<AiTrackPrompt>): AiBatchResult {
                return AiBatchResult.Success(batch.map {
                    AiTrackPrediction(
                        trackId = it.trackId,
                        genres = listOf("rock"),
                        subgenres = listOf("hard_rock"),
                        country = "US",
                        language = "en",
                        confidence = 0.99f,
                    )
                })
            }
        }
        val saved = LinkedHashMap<Long, TrackClassification>()
        // Canción con género manual (chicha) y país faltante → es difícil por país, pero género manual NO se toca.
        ClassificationOrchestrator(fakeAi).run(
            tracks = listOf(track(9, tagGenres = listOf("Salsa"), artistId = 9, decadeFromDate = 2015, decadeConfirmed = false)),
            manualTracks = mapOf(9L to ManualTrackOverride(subgenres = listOf("chicha"), decade = 1980)),
            manualArtists = mapOf(9L to ManualArtistOverride(country = "PE")),
            mbTracks = mapOf(9L to MbTrackInfo(recordingGenres = listOf("Pop"))),
            mbArtists = mapOf(9L to MbArtistInfo(country = "CO", genres = listOf("Vallenato"))),
            config = ClassificationConfig(aiEnabled = true, hasApiKey = true, isOnline = true),
            onSaveArtist = {},
            onSaveTracks = { list -> list.forEach { saved[it.trackId] = it } },
        )

        val r = saved[9L]!!
        assertEquals(listOf("cumbia"), r.genres.map { it.value })
        assertEquals(listOf("chicha"), r.subgenres.map { it.value })
        assertEquals(DataSource.MANUAL, r.genres.first().source)
        assertEquals(DataSource.MANUAL, r.subgenres.first().source)
        assertEquals("PE", r.country?.value)
        assertEquals(DataSource.MANUAL, r.country?.source)
        assertEquals(1980, r.decade?.value)
        assertEquals(DataSource.MANUAL, r.decade?.source)
        assertFalse(r.needsReview)
    }

    @Test fun iaSoloCompletaLoFaltanteYNoPisaManual() {
        val artist = RuleClassifier.classifyArtist(1, null, null) // sin país
        val manualTrack = ManualTrackOverride(genres = listOf("salsa"))
        val base = RuleClassifier.classifyTrack(
            input = track(77, tagGenres = emptyList(), artistId = 1),
            manualTrack = manualTrack,
            artistClass = artist,
            mbTrack = null,
        )
        // Difícil porque falta país del artista, aunque el género ya es manual.
        assertTrue(base.isDifficult)

        val (merged, newCountry) = AiResultMerger.merge(
            base = base,
            prediction = AiTrackPrediction(77, genres = listOf("rock"), country = "PR", language = "es", confidence = 0.95f),
            manualTrack = manualTrack,
            manualArtist = null,
        )
        // Género manual queda intacto; país e idioma faltantes se completan con origen IA.
        assertEquals(listOf("salsa"), merged.genres.map { it.value })
        assertEquals(DataSource.MANUAL, merged.genres.first().source)
        assertEquals("PR", merged.country?.value)
        assertEquals(DataSource.AI, merged.country?.source)
        assertNotNull(newCountry)
        assertEquals("es", merged.language?.value)
        assertEquals(DataSource.AI, merged.language?.source)
        assertFalse(merged.needsReview)
    }

    @Test fun exportarEImportarCorreccionesIdaYVuelta() {
        val original = CorrectionsExport(
            exportedAt = 1735300000L,
            artists = listOf(ArtistCorrectionItem("los shapis", "Los Shapis", "PE")),
            tracks = listOf(
                TrackCorrectionItem(
                    isrc = "PE001",
                    fileName = "aguajal.flac",
                    titleNormalized = "el aguajal",
                    artistNormalized = "los shapis",
                    genres = listOf("cumbia"),
                    subgenres = listOf("chicha"),
                    language = "es",
                    decade = 1980,
                )
            ),
        )
        val raw = CorrectionsCodec.encode(original)
        assertFalse(raw.contains("apiKey", ignoreCase = true))
        val restored = CorrectionsCodec.decode(raw)
        assertEquals(original, restored)
    }

    // ---------- Fase 4: Cascada gratuita (Deezer, iTunes, Wikidata) ----------

    @Test fun cascadaGratuitaResuelveConDeezerYWikidataSinIa() {
        val artist = RuleClassifier.classifyArtist(
            artistId = 50,
            manual = null,
            mb = MbArtistInfo(wikidataCountry = "PE", wikidataEntityId = "Q12345"),
        )
        val res = RuleClassifier.classifyTrack(
            input = track(500, tagGenres = listOf("Latin"), artistId = 50, decadeFromDate = null, decadeConfirmed = false),
            manualTrack = null,
            artistClass = artist,
            mbTrack = null,
            externalTrack = ExternalTrackInfo(deezerGenres = listOf("Cumbia"), deezerYear = 2008),
        )
        assertEquals(listOf("cumbia"), res.genres.map { it.value })
        assertEquals(DataSource.DEEZER, res.genres.first().source)
        assertEquals("PE", res.country?.value)
        assertEquals(DataSource.WIKIDATA, res.country?.source)
        assertEquals(2000, res.decade?.value)
        assertEquals(DataSource.DEEZER, res.decade?.source)
        assertFalse(res.isDifficult)
        assertFalse(res.needsReview)
    }

    @Test fun itunesActuaComoRespaldoCuandoFaltanMbYDeezer() {
        val artist = RuleClassifier.classifyArtist(
            artistId = 51,
            manual = null,
            mb = MbArtistInfo(wikidataCountry = "RU", wikidataGenres = listOf("Brutal Death Metal")),
        )
        val res = RuleClassifier.classifyTrack(
            input = track(501, tagGenres = emptyList(), artistId = 51, decadeFromDate = null, decadeConfirmed = false),
            manualTrack = null,
            artistClass = artist,
            mbTrack = null,
            externalTrack = ExternalTrackInfo(itunesGenres = listOf("Heavy Metal"), itunesYear = 2012),
        )
        assertEquals(listOf("metal"), res.genres.map { it.value })
        assertEquals(listOf("heavy_metal"), res.subgenres.map { it.value })
        assertEquals(DataSource.ITUNES, res.genres.first().source)
        assertEquals("RU", res.country?.value)
        assertEquals(DataSource.WIKIDATA, res.country?.source)
        assertEquals(2010, res.decade?.value)
        assertEquals(DataSource.ITUNES, res.decade?.source)
    }

    @Test fun wikidataResuelveMetalExtremoSinMezclarConRock() {
        val artist = RuleClassifier.classifyArtist(
            artistId = 52,
            manual = null,
            mb = MbArtistInfo(wikidataCountry = "RU", wikidataGenres = listOf("Slamming brutal death metal")),
        )
        val res = RuleClassifier.classifyTrack(
            input = track(502, tagGenres = emptyList(), artistId = 52),
            manualTrack = null,
            artistClass = artist,
            mbTrack = null,
        )
        assertEquals(listOf("metal"), res.genres.map { it.value })
        assertEquals(listOf("extreme_metal"), res.subgenres.map { it.value })
        assertEquals(DataSource.WIKIDATA, res.genres.first().source)
    }
}
