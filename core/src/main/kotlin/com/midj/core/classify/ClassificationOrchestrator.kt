package com.midj.core.classify

import com.midj.core.Taxonomy

/**
 * Fusiona la predicción de la IA con la clasificación ya confirmada por reglas/manual.
 * Regla 6 y 7:
 *  - Si confidence < MIN_CONFIDENCE: no aplica nada, conserva lo confirmado y marca LOW_AI_CONFIDENCE.
 *  - Nunca pisa datos MANUAL ni datos ya confirmados por TAG/MUSICBRAINZ.
 *  - Solo completa campos vacíos o precisa con un subgénero compatible con el género confirmado.
 *  - Rechaza cualquier género/subgénero fuera de la taxonomía cerrada.
 */
object AiResultMerger {

    const val MIN_CONFIDENCE = 0.70f

    fun merge(
        base: TrackClassification,
        prediction: AiTrackPrediction?,
        manualTrack: ManualTrackOverride?,
        manualArtist: ManualArtistOverride?,
    ): Pair<TrackClassification, SourcedValue<String>?> {
        if (prediction == null || prediction.confidence < MIN_CONFIDENCE) {
            val reasons = base.reviewReasons + ReviewReason.LOW_AI_CONFIDENCE
            return base.copy(reviewReasons = reasons) to null
        }

        val genres = base.genres.associateByTo(LinkedHashMap()) { it.value }
        val subgenres = base.subgenres.associateByTo(LinkedHashMap()) { it.value }
        val reasons = LinkedHashSet(base.reviewReasons)

        val validAiGenres = prediction.genres.filter { Taxonomy.genre(it) != null }.distinct()
        val validAiSubs = prediction.subgenres.filter { Taxonomy.parentOf(it) != null }.distinct()

        // Géneros: solo si no hay override manual.
        if (manualTrack?.hasGenreOverride != true) {
            if (genres.isEmpty()) {
                validAiGenres.forEach { g -> genres[g] = SourcedValue(g, DataSource.AI, prediction.confidence) }
                validAiSubs.forEach { s ->
                    subgenres[s] = SourcedValue(s, DataSource.AI, prediction.confidence)
                    Taxonomy.parentOf(s)?.let { parent ->
                        genres.putIfAbsent(parent, SourcedValue(parent, DataSource.AI, prediction.confidence))
                    }
                }
                if (genres.isNotEmpty()) {
                    reasons.remove(ReviewReason.NO_GENRE)
                    reasons.remove(ReviewReason.TOO_GENERAL_GENRE)
                    reasons.remove(ReviewReason.MULTIPLE_ARTIST_GENRES)
                    reasons.remove(ReviewReason.CONFLICTING_GENRE)
                }
            } else {
                // Ya hay géneros confirmados: la IA solo puede precisar con subgénero compatible.
                validAiSubs.forEach { s ->
                    val parent = Taxonomy.parentOf(s)
                    if (parent in genres && s !in subgenres) {
                        subgenres[s] = SourcedValue(s, DataSource.AI, prediction.confidence)
                    }
                }
            }
        }

        // País (por artista): solo si falta y no hay override manual.
        var newArtistCountry: SourcedValue<String>? = null
        var country = base.country
        if (country == null && Countries.normalize(manualArtist?.country) == null) {
            val aiCountry = Countries.normalize(prediction.country)
            if (aiCountry != null) {
                val sourced = SourcedValue(aiCountry, DataSource.AI, prediction.confidence)
                country = sourced
                newArtistCountry = sourced
                reasons.remove(ReviewReason.NO_COUNTRY)
                reasons.remove(ReviewReason.CONFLICTING_COUNTRY)
            }
        }

        // Idioma: solo si falta y no hay override manual.
        var language = base.language
        if (language == null && Languages.normalize(manualTrack?.language) == null) {
            val aiLang = Languages.normalize(prediction.language)
            if (aiLang != null) {
                language = SourcedValue(aiLang, DataSource.AI, prediction.confidence)
            }
        }

        val mergedMoods = if (manualTrack?.moods?.isNotEmpty() == true) {
            base.moods
        } else {
            val fromNew = MoodClassifier.classify(
                manualMoods = emptyList(),
                genres = genres.keys,
                subgenres = subgenres.keys,
                fileTagGenres = emptyList(),
                language = language?.value,
            )
            if (base.moods.isNotEmpty()) base.moods else fromNew
        }

        // Si después de IA sigue faltando algo que era difícil, se mantiene en Por revisar.
        val updated = base.copy(
            genres = genres.values.toList(),
            subgenres = subgenres.values.toList(),
            country = country,
            language = language,
            reviewReasons = reasons,
            moods = mergedMoods,
        )
        return updated to newArtistCountry
    }
}

data class ClassificationConfig(
    val aiEnabled: Boolean,
    val hasApiKey: Boolean,
    val isOnline: Boolean,
    val batchSize: Int = 20,
) {
    /** Regla 5: solo se llama a Gemini si se cumplen las tres condiciones. */
    val canCallAi: Boolean get() = aiEnabled && hasApiKey && isOnline
}

data class ClassificationSummary(
    val totalTracks: Int,
    val ruleClassified: Int,
    val difficultCount: Int,
    val aiBatchesSent: Int,
    val aiUpdatedTracks: Int,
    val rateLimited: Boolean,
    val retryAfterSeconds: Long?,
    val reviewCount: Int,
    val errorMessage: String? = null,
)

/**
 * Orquestador puro del pipeline de clasificación (Fase 2).
 * 1. Aplica reglas (manual > etiquetas > MusicBrainz) y guarda inmediatamente.
 * 2. Filtra SOLO las difíciles; si la IA está activa + clave + internet, las manda en lotes
 *    guardando cada lote apenas llega.
 * 3. Ante 429 o fallo, conserva todo lo confirmado y ya guardado, y marca lo pendiente en Por revisar.
 */
class ClassificationOrchestrator(
    private val aiClient: AiClassifierClient?,
) {
    suspend fun run(
        tracks: List<TrackInput>,
        manualTracks: Map<Long, ManualTrackOverride>,
        manualArtists: Map<Long, ManualArtistOverride>,
        mbTracks: Map<Long, MbTrackInfo>,
        mbArtists: Map<Long, MbArtistInfo>,
        config: ClassificationConfig,
        onSaveArtist: suspend (ArtistClassification) -> Unit,
        onSaveTracks: suspend (List<TrackClassification>) -> Unit,
        onProgress: suspend (phase: String, done: Int, total: Int) -> Unit = { _, _, _ -> },
        externalTracks: Map<Long, ExternalTrackInfo> = emptyMap(),
    ): ClassificationSummary {
        // 1. Clasificar artistas por reglas (país).
        val artistIds = tracks.mapNotNull { it.mainArtistId }.distinct()
        val artistClasses = LinkedHashMap<Long, ArtistClassification>()
        for (aid in artistIds) {
            val ac = RuleClassifier.classifyArtist(aid, manualArtists[aid], mbArtists[aid])
            artistClasses[aid] = ac
            onSaveArtist(ac)
        }

        // 2. Clasificar canciones por reglas y guardar.
        val results = LinkedHashMap<Long, TrackClassification>()
        val trackById = tracks.associateBy { it.trackId }
        for ((idx, t) in tracks.withIndex()) {
            val res = RuleClassifier.classifyTrack(
                input = t,
                manualTrack = manualTracks[t.trackId],
                artistClass = t.mainArtistId?.let { artistClasses[it] },
                mbTrack = mbTracks[t.trackId],
                externalTrack = externalTracks[t.trackId],
            )
            results[t.trackId] = res
            if (idx % 50 == 0 || idx == tracks.lastIndex) onProgress("Reglas", idx + 1, tracks.size)
        }
        onSaveTracks(results.values.toList())

        val difficult = results.values.filter { it.isDifficult }
        if (!config.canCallAi || aiClient == null || difficult.isEmpty()) {
            return ClassificationSummary(
                totalTracks = tracks.size,
                ruleClassified = tracks.size,
                difficultCount = difficult.size,
                aiBatchesSent = 0,
                aiUpdatedTracks = 0,
                rateLimited = false,
                retryAfterSeconds = null,
                reviewCount = results.values.count { it.needsReview },
            )
        }

        // 3. Enviar SOLO las difíciles a Gemini, en lotes, guardando cada lote al llegar.
        var batchesSent = 0
        var aiUpdated = 0
        val batches = difficult.chunked(config.batchSize.coerceAtLeast(1))
        var rateLimited = false
        var retryAfter: Long? = null
        var errorMessage: String? = null

        for ((bIdx, batch) in batches.withIndex()) {
            onProgress("IA (lote ${bIdx + 1}/${batches.size})", bIdx, batches.size)
            val prompts = batch.mapNotNull { cls ->
                val t = trackById[cls.trackId] ?: return@mapNotNull null
                AiTrackPrompt(
                    trackId = t.trackId,
                    title = t.title,
                    artist = t.mainArtistName ?: t.allArtists.firstOrNull() ?: "",
                    album = t.album,
                    year = t.year,
                    tagGenres = t.tagGenres,
                    candidateGenres = cls.genreHints,
                    confirmedGenres = cls.genres.map { it.value },
                    confirmedCountry = cls.country?.value,
                    missingGenre = cls.genres.isEmpty(),
                    missingCountry = cls.country == null,
                )
            }
            batchesSent++
            when (val resp = aiClient.classifyBatch(prompts)) {
                is AiBatchResult.Success -> {
                    val byId = resp.predictions.associateBy { it.trackId }
                    val updatedBatch = ArrayList<TrackClassification>(batch.size)
                    val updatedArtists = LinkedHashMap<Long, SourcedValue<String>>()
                    for (cls in batch) {
                        val (merged, newArtistCountry) = AiResultMerger.merge(
                            base = cls,
                            prediction = byId[cls.trackId],
                            manualTrack = manualTracks[cls.trackId],
                            manualArtist = cls.mainArtistId?.let { manualArtists[it] },
                        )
                        results[cls.trackId] = merged
                        updatedBatch += merged
                        if (merged != cls) aiUpdated++
                        if (newArtistCountry != null && cls.mainArtistId != null) {
                            updatedArtists.putIfAbsent(cls.mainArtistId, newArtistCountry)
                        }
                    }
                    // Guardar país de artista descubierto por IA y propagarlo a sus canciones sin país.
                    for ((aid, countryVal) in updatedArtists) {
                        val prev = artistClasses[aid]
                        if (prev != null && prev.country == null) {
                            val next = prev.copy(country = countryVal, ambiguous = false)
                            artistClasses[aid] = next
                            onSaveArtist(next)
                        }
                    }
                    onSaveTracks(updatedBatch)
                }
                is AiBatchResult.RateLimited -> {
                    rateLimited = true
                    retryAfter = resp.retryAfterSeconds
                    errorMessage = resp.message
                    // Conserva lo confirmado y los lotes previos; marca este lote y los pendientes con 429.
                    val pending = batches.drop(bIdx).flatten().map { cls ->
                        val flagged = cls.copy(reviewReasons = cls.reviewReasons + ReviewReason.AI_RATE_LIMITED)
                        results[cls.trackId] = flagged
                        flagged
                    }
                    onSaveTracks(pending)
                    break
                }
                is AiBatchResult.Error -> {
                    errorMessage = resp.message
                    break
                }
            }
        }
        onProgress("Completado", batches.size, batches.size)

        return ClassificationSummary(
            totalTracks = tracks.size,
            ruleClassified = tracks.size,
            difficultCount = difficult.size,
            aiBatchesSent = batchesSent,
            aiUpdatedTracks = aiUpdated,
            rateLimited = rateLimited,
            retryAfterSeconds = retryAfter,
            reviewCount = results.values.count { it.needsReview },
            errorMessage = errorMessage,
        )
    }
}
