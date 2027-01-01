package com.midj.core.lyrics

import com.midj.core.TextNorm
import kotlin.math.abs

/**
 * Evaluador estricto de candidatos de LRCLIB (`/api/search`) en `:core` (Pulsar v1.5):
 *  1. Prioriza fuertemente candidatos con `syncedLyrics` no vacío.
 *  2. Evalúa coincidencia exacta de duración (`|candDuration - trackDuration|`):
 *       - `<= 2 s`  -> puntaje máximo (`+500`)
 *       - `3..5 s`  -> puntaje medio (`+250`)
 *       - `> 6 s`   -> penalización fuerte (descarta versiones En Vivo, Radio Edit o Extended).
 *  3. Evalúa coincidencia limpia de título y artista (ignorando sufijos como `(Remastered)`,
 *     `(Official Audio)`, `[Live]`, `(En Vivo)`, etc.).
 */
object LrclibCandidateScorer {

    private val NON_ALNUM = Regex("""[^a-z0-9\s]""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val ALT_VERSION_HINTS = listOf(
        "en vivo", "live", "directo", "concierto", "concert",
        "radio edit", "acoustic", "acustico", "unplugged", "karaoke", "remix", "club mix",
    )

    data class ScoredCandidate(
        val candidate: LyricsCandidate,
        val score: Int,
        val durationDiffSec: Int?,
    )

    /** Calcula el puntaje determinístico de un candidato contra los metadatos del archivo local. */
    fun score(
        candidate: LyricsCandidate,
        targetTitle: String,
        targetArtist: String,
        targetDurationSec: Int?,
    ): Int {
        var total = 0

        // 1. Prioridad máxima a letras sincronizadas (.lrc) válidas
        total += when {
            candidate.hasSynced -> 1_000
            !candidate.plainLyrics.isNullOrBlank() -> 100
            else -> 0
        }

        // 2. Puntaje estricto por diferencia de duración
        val candDur = candidate.durationSec
        if (targetDurationSec != null && targetDurationSec > 0 && candDur != null && candDur > 0) {
            val diff = abs(candDur - targetDurationSec)
            total += when {
                diff <= 2 -> 500
                diff in 3..5 -> 250
                diff == 6 -> 50
                else -> -400 - minOf(diff - 6, 60) * 15
            }
        }

        // 3. Coincidencia limpia de título (ignorando sufijos de ruido)
        val cleanTargetTitle = normalizeClean(LyricsQueryCleaner.cleanTitle(targetTitle))
        val cleanCandTitle = normalizeClean(LyricsQueryCleaner.cleanTitle(candidate.trackName))
        if (cleanTargetTitle.isNotEmpty() && cleanCandTitle.isNotEmpty()) {
            total += matchTextScore(cleanTargetTitle, cleanCandTitle, exactPts = 300, containsPts = 180, mismatchPenalty = -150)
        }

        // 4. Coincidencia limpia de artista
        val cleanTargetArtist = normalizeClean(LyricsQueryCleaner.cleanArtist(targetArtist))
        val cleanCandArtist = normalizeClean(LyricsQueryCleaner.cleanArtist(candidate.artistName))
        if (cleanTargetArtist.isNotEmpty() && cleanCandArtist.isNotEmpty()) {
            total += matchTextScore(cleanTargetArtist, cleanCandArtist, exactPts = 250, containsPts = 140, mismatchPenalty = -180)
        }

        // 5. Penalización extra si el candidato marca versión alternativa (Live / Radio Edit / Remix)
        //    que NO estaba presente en el título original del archivo del usuario
        val rawTargetNorm = TextNorm.normalize(targetTitle)
        val rawCandNorm = TextNorm.normalize(candidate.trackName)
        val targetHasAltHint = ALT_VERSION_HINTS.any { rawTargetNorm.contains(it) }
        val candHasAltHint = ALT_VERSION_HINTS.any { rawCandNorm.contains(it) }
        if (!targetHasAltHint && candHasAltHint) {
            total -= 120
        }

        return total
    }

    /** Ordena y deduplica candidatos de LRCLIB de mayor a menor puntaje. */
    fun rank(
        candidates: List<LyricsCandidate>,
        targetTitle: String,
        targetArtist: String,
        targetDurationSec: Int?,
        limit: Int = 15,
    ): List<LyricsCandidate> = rankWithScores(candidates, targetTitle, targetArtist, targetDurationSec, limit)
        .map { it.candidate }

    /** Variante que conserva el puntaje y la diferencia de duración (útil para diagnóstico y pruebas). */
    fun rankWithScores(
        candidates: List<LyricsCandidate>,
        targetTitle: String,
        targetArtist: String,
        targetDurationSec: Int?,
        limit: Int = 15,
    ): List<ScoredCandidate> {
        return candidates
            .distinctBy { it.id }
            .filter { it.hasAnyLyrics }
            .map { cand ->
                val durDiff = if (targetDurationSec != null && targetDurationSec > 0 && cand.durationSec != null && cand.durationSec > 0) {
                    abs(cand.durationSec - targetDurationSec)
                } else null
                ScoredCandidate(
                    candidate = cand,
                    score = score(cand, targetTitle, targetArtist, targetDurationSec),
                    durationDiffSec = durDiff,
                )
            }
            .sortedWith(
                compareByDescending<ScoredCandidate> { it.score }
                    .thenBy { it.durationDiffSec ?: Int.MAX_VALUE }
            )
            .take(limit)
    }

    private fun normalizeClean(s: String): String =
        TextNorm.normalize(s)
            .replace(NON_ALNUM, " ")
            .replace(MULTI_SPACE, " ")
            .trim()

    private fun matchTextScore(
        target: String,
        candidate: String,
        exactPts: Int,
        containsPts: Int,
        mismatchPenalty: Int,
    ): Int {
        if (target == candidate) return exactPts
        if (candidate.contains(target) || target.contains(candidate)) return containsPts

        val tTokens = target.split(' ').filter { it.isNotEmpty() }.toSet()
        val cTokens = candidate.split(' ').filter { it.isNotEmpty() }.toSet()
        if (tTokens.isEmpty() || cTokens.isEmpty()) return 0

        val inter = tTokens.intersect(cTokens).size
        if (inter == 0) return mismatchPenalty

        val union = tTokens.union(cTokens).size
        val jaccard = inter.toFloat() / union.toFloat()
        return if (jaccard >= 0.65f) {
            containsPts
        } else {
            (jaccard * (containsPts * 0.75f)).toInt()
        }
    }
}
