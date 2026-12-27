package com.midj.core.classify

import com.midj.core.Taxonomy

/**
 * Clasificación por reglas (reglas 1, 2, 3, 4, 7 y 10).
 * 100 % determinista y sin IA:
 *  - Corrección manual siempre gana.
 *  - País por artista (Manual > MusicBrainz).
 *  - Género y subgénero por canción (Manual > Etiquetas + MB grabación > MB artista solo si tiene 1 único género).
 *  - Si el artista tiene varios géneros y la canción no tiene género propio → NO se asignan todos; queda "difícil".
 *  - Década por canción según DATE (Manual > DATE confirmado; reedición/recopilación → Por revisar).
 */
object RuleClassifier {

    fun classifyArtist(
        artistId: Long,
        manual: ManualArtistOverride?,
        mb: MbArtistInfo?,
    ): ArtistClassification {
        val manualCountry = Countries.normalize(manual?.country)
        val mbCountry = if (mb?.ambiguous == true) null else Countries.normalize(mb?.country)
        val country = when {
            manualCountry != null -> SourcedValue(manualCountry, DataSource.MANUAL)
            mbCountry != null -> SourcedValue(mbCountry, DataSource.MUSICBRAINZ)
            else -> null
        }
        return ArtistClassification(
            artistId = artistId,
            mbid = mb?.mbid,
            country = country,
            mbGenres = mb?.genres.orEmpty(),
            ambiguous = mb?.ambiguous == true && manualCountry == null,
        )
    }

    fun classifyTrack(
        input: TrackInput,
        manualTrack: ManualTrackOverride?,
        artistClass: ArtistClassification?,
        mbTrack: MbTrackInfo?,
    ): TrackClassification {
        val reasons = LinkedHashSet<ReviewReason>()
        val hints = LinkedHashSet<String>()

        // ---------- 1. País (por artista) ----------
        val country = artistClass?.country
        if (country == null) {
            if (artistClass?.ambiguous == true) reasons += ReviewReason.CONFLICTING_COUNTRY
            else reasons += ReviewReason.NO_COUNTRY
        }

        // ---------- 2. Década (por canción según DATE) ----------
        val decade: SourcedValue<Int>? = when {
            manualTrack?.decade != null -> SourcedValue(manualTrack.decade, DataSource.MANUAL)
            input.decadeConfirmed && input.decadeFromDate != null ->
                SourcedValue(input.decadeFromDate, DataSource.TAG)
            else -> {
                reasons += ReviewReason.DECADE_REVIEW
                null
            }
        }

        // ---------- 3. Idioma ----------
        val language: SourcedValue<String>? = Languages.normalize(manualTrack?.language)
            ?.let { SourcedValue(it, DataSource.MANUAL) }

        // ---------- 4. Género y subgénero (por canción) ----------
        val genres = LinkedHashMap<String, SourcedValue<String>>()
        val subgenres = LinkedHashMap<String, SourcedValue<String>>()

        fun addGenre(id: String, src: DataSource) {
            if (Taxonomy.genre(id) == null) return
            val prev = genres[id]
            if (prev == null || src == DataSource.MANUAL) genres[id] = SourcedValue(id, src)
        }

        fun addSubgenre(id: String, src: DataSource) {
            val parent = Taxonomy.parentOf(id) ?: return
            val prev = subgenres[id]
            if (prev == null || src == DataSource.MANUAL) subgenres[id] = SourcedValue(id, src)
            addGenre(parent, src)
        }

        if (manualTrack != null && manualTrack.hasGenreOverride) {
            manualTrack.genres.forEach { addGenre(it, DataSource.MANUAL) }
            manualTrack.subgenres.forEach { addSubgenre(it, DataSource.MANUAL) }
        } else {
            val tagParsed = parseGenreStrings(input.tagGenres)
            val mbRecParsed = parseGenreStrings(mbTrack?.recordingGenres.orEmpty())

            when {
                tagParsed.genres.isNotEmpty() && mbRecParsed.genres.isNotEmpty() -> {
                    val overlap = tagParsed.genres intersect mbRecParsed.genres
                    if (overlap.isEmpty()) {
                        // Etiqueta y MusicBrainz grabación se contradicen: no inventar, marcar difícil.
                        reasons += ReviewReason.CONFLICTING_GENRE
                        hints += tagParsed.genres
                        hints += mbRecParsed.genres
                    } else {
                        tagParsed.genres.forEach { addGenre(it, DataSource.TAG) }
                        tagParsed.subgenres.forEach { addSubgenre(it, DataSource.TAG) }
                        // MB grabación puede aportar subgénero compatible con los géneros de la etiqueta.
                        mbRecParsed.subgenres.forEach { sub ->
                            val parent = Taxonomy.parentOf(sub)
                            if (parent in tagParsed.genres) addSubgenre(sub, DataSource.MUSICBRAINZ)
                        }
                    }
                }
                tagParsed.genres.isNotEmpty() -> {
                    tagParsed.genres.forEach { addGenre(it, DataSource.TAG) }
                    tagParsed.subgenres.forEach { addSubgenre(it, DataSource.TAG) }
                }
                mbRecParsed.genres.isNotEmpty() -> {
                    mbRecParsed.genres.forEach { addGenre(it, DataSource.MUSICBRAINZ) }
                    mbRecParsed.subgenres.forEach { addSubgenre(it, DataSource.MUSICBRAINZ) }
                }
                else -> {
                    // Sin género propio de la canción → mirar géneros del artista (regla 2).
                    val artistParsed = parseGenreStrings(artistClass?.mbGenres.orEmpty())
                    when (artistParsed.genres.size) {
                        1 -> {
                            artistParsed.genres.forEach { addGenre(it, DataSource.MUSICBRAINZ) }
                            if (artistParsed.subgenres.size == 1) {
                                artistParsed.subgenres.forEach { addSubgenre(it, DataSource.MUSICBRAINZ) }
                            }
                        }
                        0 -> {
                            reasons += if (tagParsed.tooGeneral) ReviewReason.TOO_GENERAL_GENRE
                            else ReviewReason.NO_GENRE
                        }
                        else -> {
                            // Regla 2: varios géneros del artista → NO asignar todos; canción difícil.
                            reasons += ReviewReason.MULTIPLE_ARTIST_GENRES
                            hints += artistParsed.genres
                        }
                    }
                }
            }
        }

        return TrackClassification(
            trackId = input.trackId,
            mainArtistId = input.mainArtistId,
            genres = genres.values.toList(),
            subgenres = subgenres.values.toList(),
            country = country,
            language = language,
            decade = decade,
            reviewReasons = reasons,
            genreHints = hints.toList(),
        )
    }

    private data class ParsedGenres(
        val genres: Set<String>,
        val subgenres: Set<String>,
        val tooGeneral: Boolean,
    )

    private fun parseGenreStrings(rawList: List<String>): ParsedGenres {
        val g = LinkedHashSet<String>()
        val s = LinkedHashSet<String>()
        var tooGeneral = false
        for (raw in rawList) {
            // Algunas etiquetas combinan varios valores separados por ';' o '/'.
            val parts = raw.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }
            for (p in parts) {
                val m = Taxonomy.matchTag(p)
                if (m.tooGeneral) tooGeneral = true
                if (m.genreId != null) g += m.genreId
                if (m.subgenreId != null) {
                    s += m.subgenreId
                    Taxonomy.parentOf(m.subgenreId)?.let { g += it }
                }
            }
        }
        return ParsedGenres(g, s, tooGeneral && g.isEmpty())
    }
}
