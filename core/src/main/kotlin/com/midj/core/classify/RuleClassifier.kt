package com.midj.core.classify

import com.midj.core.Taxonomy

/**
 * Clasificación por reglas y cascada gratuita (Fases 2 y 4):
 *  - Corrección manual siempre gana (con normalización automática de IDs heredados, ej. Metal separado de Rock).
 *  - País por artista: Manual > MusicBrainz > Wikidata.
 *  - Género y subgénero por canción:
 *      Manual > Etiquetas + MB grabación > Deezer > iTunes > MB/Wikidata artista (solo si tiene 1 único género).
 *  - Si el artista tiene varios géneros y la canción no tiene género propio → NO se asignan todos; queda "difícil".
 *  - Década por canción: Manual > DATE confirmado > Deezer/iTunes (si faltaba DATE o ofrece año anterior a reedición).
 */
object RuleClassifier {

    fun classifyArtist(
        artistId: Long,
        manual: ManualArtistOverride?,
        mb: MbArtistInfo?,
    ): ArtistClassification {
        val manualCountry = Countries.normalize(manual?.country)
        val mbCountry = if (mb?.ambiguous == true) null else Countries.normalize(mb?.country)
        val wdCountry = Countries.normalize(mb?.wikidataCountry)
        val country = when {
            manualCountry != null -> SourcedValue(manualCountry, DataSource.MANUAL)
            mbCountry != null -> SourcedValue(mbCountry, DataSource.MUSICBRAINZ)
            wdCountry != null -> SourcedValue(wdCountry, DataSource.WIKIDATA)
            else -> null
        }
        return ArtistClassification(
            artistId = artistId,
            mbid = mb?.mbid,
            country = country,
            mbGenres = mb?.genres.orEmpty(),
            ambiguous = mb?.ambiguous == true && country == null,
            wdCountry = wdCountry,
            wdGenres = mb?.wikidataGenres.orEmpty(),
            wdEntityId = mb?.wikidataEntityId,
        )
    }

    fun classifyTrack(
        input: TrackInput,
        manualTrack: ManualTrackOverride?,
        artistClass: ArtistClassification?,
        mbTrack: MbTrackInfo?,
        externalTrack: ExternalTrackInfo? = null,
    ): TrackClassification {
        val reasons = LinkedHashSet<ReviewReason>()
        val hints = LinkedHashSet<String>()

        // ---------- 1. País (por artista: Manual > MusicBrainz > Wikidata) ----------
        val country = artistClass?.country
        if (country == null) {
            if (artistClass?.ambiguous == true) reasons += ReviewReason.CONFLICTING_COUNTRY
            else reasons += ReviewReason.NO_COUNTRY
        }

        // ---------- 2. Década (por canción: Manual > DATE confirmado > Deezer > iTunes) ----------
        val decade: SourcedValue<Int>? = resolveDecade(input, manualTrack, externalTrack)
        if (decade == null) {
            reasons += ReviewReason.DECADE_REVIEW
        }

        // ---------- 3. Género y subgénero (por canción, con cascada gratuita) ----------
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
            val (migG, migS) = Taxonomy.migrateLegacy(manualTrack.genres, manualTrack.subgenres)
            migG.forEach { addGenre(it, DataSource.MANUAL) }
            migS.forEach { addSubgenre(it, DataSource.MANUAL) }
        } else {
            val tagParsed = parseGenreStrings(input.tagGenres)
            val mbRecParsed = parseGenreStrings(mbTrack?.recordingGenres.orEmpty())
            val deezerParsed = parseGenreStrings(externalTrack?.deezerGenres.orEmpty())
            val itunesParsed = parseGenreStrings(externalTrack?.itunesGenres.orEmpty())

            when {
                tagParsed.genres.isNotEmpty() && mbRecParsed.genres.isNotEmpty() -> {
                    val overlap = tagParsed.genres intersect mbRecParsed.genres
                    if (overlap.isEmpty()) {
                        reasons += ReviewReason.CONFLICTING_GENRE
                        hints += tagParsed.genres
                        hints += mbRecParsed.genres
                    } else {
                        tagParsed.genres.forEach { addGenre(it, DataSource.TAG) }
                        tagParsed.subgenres.forEach { addSubgenre(it, DataSource.TAG) }
                        mbRecParsed.subgenres.forEach { sub ->
                            if (Taxonomy.parentOf(sub) in tagParsed.genres) addSubgenre(sub, DataSource.MUSICBRAINZ)
                        }
                    }
                }
                tagParsed.genres.isNotEmpty() -> {
                    tagParsed.genres.forEach { addGenre(it, DataSource.TAG) }
                    tagParsed.subgenres.forEach { addSubgenre(it, DataSource.TAG) }
                    // Deezer / iTunes pueden precisar con un subgénero compatible sin pisar la etiqueta.
                    deezerParsed.subgenres.forEach { sub ->
                        if (Taxonomy.parentOf(sub) in genres && sub !in subgenres) addSubgenre(sub, DataSource.DEEZER)
                    }
                    itunesParsed.subgenres.forEach { sub ->
                        if (Taxonomy.parentOf(sub) in genres && sub !in subgenres) addSubgenre(sub, DataSource.ITUNES)
                    }
                }
                mbRecParsed.genres.isNotEmpty() -> {
                    mbRecParsed.genres.forEach { addGenre(it, DataSource.MUSICBRAINZ) }
                    mbRecParsed.subgenres.forEach { addSubgenre(it, DataSource.MUSICBRAINZ) }
                }
                deezerParsed.genres.isNotEmpty() -> {
                    deezerParsed.genres.forEach { addGenre(it, DataSource.DEEZER) }
                    deezerParsed.subgenres.forEach { addSubgenre(it, DataSource.DEEZER) }
                }
                itunesParsed.genres.isNotEmpty() -> {
                    itunesParsed.genres.forEach { addGenre(it, DataSource.ITUNES) }
                    itunesParsed.subgenres.forEach { addSubgenre(it, DataSource.ITUNES) }
                }
                else -> {
                    // Sin género propio de la canción → géneros del artista (MusicBrainz > Wikidata; regla 2).
                    val mbArtistParsed = parseGenreStrings(artistClass?.mbGenres.orEmpty())
                    val wdArtistParsed = parseGenreStrings(artistClass?.wdGenres.orEmpty())
                    val (artistParsed, artistSource) = if (mbArtistParsed.genres.isNotEmpty()) {
                        mbArtistParsed to DataSource.MUSICBRAINZ
                    } else {
                        wdArtistParsed to DataSource.WIKIDATA
                    }
                    when (artistParsed.genres.size) {
                        1 -> {
                            artistParsed.genres.forEach { addGenre(it, artistSource) }
                            if (artistParsed.subgenres.size == 1) {
                                artistParsed.subgenres.forEach { addSubgenre(it, artistSource) }
                            }
                        }
                        0 -> {
                            val general = tagParsed.tooGeneral || deezerParsed.tooGeneral || itunesParsed.tooGeneral
                            reasons += if (general) ReviewReason.TOO_GENERAL_GENRE else ReviewReason.NO_GENRE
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

        // ---------- 4. Idioma (Manual siempre manda; si falta, LanguageDetector offline conservador) ----------
        val language: SourcedValue<String>? = Languages.normalize(manualTrack?.language)
            ?.let { SourcedValue(it, DataSource.MANUAL) }
            ?: LanguageDetector.detect(
                title = input.title,
                artistCountry = country?.value,
                genres = genres.keys,
                subgenres = subgenres.keys,
                tagGenres = input.tagGenres,
                album = input.album,
            )?.let { SourcedValue(it, DataSource.RULES) }

        val externalTags = buildList {
            addAll(mbTrack?.recordingGenres.orEmpty())
            addAll(externalTrack?.deezerGenres.orEmpty())
            addAll(externalTrack?.itunesGenres.orEmpty())
            addAll(artistClass?.mbGenres.orEmpty())
            addAll(artistClass?.wdGenres.orEmpty())
        }
        val moods = MoodClassifier.classify(
            manualMoods = manualTrack?.moods.orEmpty(),
            genres = genres.keys,
            subgenres = subgenres.keys,
            fileTagGenres = input.tagGenres,
            externalGenreTags = externalTags,
            language = language?.value,
        )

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
            moods = moods,
        )
    }

    private fun resolveDecade(
        input: TrackInput,
        manualTrack: ManualTrackOverride?,
        external: ExternalTrackInfo?,
    ): SourcedValue<Int>? {
        if (manualTrack?.decade != null) return SourcedValue(manualTrack.decade, DataSource.MANUAL)
        if (input.decadeConfirmed && input.decadeFromDate != null) {
            return SourcedValue(input.decadeFromDate, DataSource.TAG)
        }
        // Si faltaba DATE, o si Deezer/iTunes aporta un año válido anterior al de la reedición, lo usamos.
        val dzYear = external?.deezerYear?.takeIf { it in 1900..2100 }
        if (dzYear != null && (input.year == null || dzYear < input.year)) {
            return SourcedValue(dzYear / 10 * 10, DataSource.DEEZER)
        }
        val itYear = external?.itunesYear?.takeIf { it in 1900..2100 }
        if (itYear != null && (input.year == null || itYear < input.year)) {
            return SourcedValue(itYear / 10 * 10, DataSource.ITUNES)
        }
        return null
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
