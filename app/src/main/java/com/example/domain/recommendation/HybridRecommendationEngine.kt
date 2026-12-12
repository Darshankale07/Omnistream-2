package com.example.domain.recommendation

import com.example.data.local.entity.ContentReactionEntity
import com.example.data.local.entity.ContentReactionType
import com.example.data.local.entity.TelemetryEventEntity
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.ContinueWatchingEntry
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

enum class TelemetryEventType(val baseWeight: Double) {
    CARD_DWELL(0.45),
    PLAYBACK_COMPLETION(2.6),   // >= 80% watched
    FAST_SKIP(-1.8),            // < 15s abandon penalty
    WATCHLIST_ADD(1.9),
    CLIP_LIKE(1.35),
    SEARCH_REFINEMENT(0.8),
}

data class RecommendationSignals(
    val telemetryEvents: List<TelemetryEventEntity> = emptyList(),
    val playbackHistory: List<ContinueWatchingEntry> = emptyList(),
    val watchlist: List<MediaItem> = emptyList(),
    val reactions: List<ContentReactionEntity> = emptyList(),
    val preferredLanguage: AudioLanguagePreference = AudioLanguagePreference.AUTO,
    val nowMs: Long = System.currentTimeMillis(),
    val currentHourOfDay: Int = 20,
)

data class BecauseYouLovedRow(
    val sourceMediaId: String,
    val sourceTitle: String,
    val items: List<MediaItem>,
)

/**
 * 3-Stage Hybrid Recommendation & Search Ranking Engine (runs invisibly on-device):
 *
 * Stage 1 — Taste Profile Construction:
 * - Explicit 3-tier reactions: LOVE (+3.6 strong genre/language/studio boost),
 *   LIKE (+1.4 mild boost), NOT_FOR_ME (immediate item exclusion + gentle genre down-rank).
 * - Temporal half-life decay: 6h telemetry, 48h history, 96h watchlist, 336h explicit LOVE.
 * - IDF-weighted 8-dimensional taste vector across canonical cinema dimensions.
 * - Time-of-day mood weighting (morning / daytime / evening / late night).
 *
 * Stage 2 — Candidate Scoring:
 * - Cosine similarity against user's 8D taste vector + Bayesian quality shrinkage.
 * - Language & studio/cast affinity bonuses from Loved titles and preferred audio language.
 * - UCB1 exploration bonus for underrepresented dimensions.
 *
 * Stage 3 — Diversification & Blend:
 * - Maximal Marginal Relevance (MMR) reranking to avoid monotonous rows.
 * - Strict 75% exploitation / 25% exploration interleave split.
 *
 * Search Ranking:
 * - Okapi BM25 (`k1=1.5, b=0.75`) blended with character 3-gram Jaccard fuzzy similarity
 *   so typos and partial titles still surface exact matches first.
 */
object HybridRecommendationEngine {

    const val VECTOR_DIM: Int = 8
    const val TELEMETRY_HALF_LIFE_HOURS: Double = 6.0
    const val HISTORY_HALF_LIFE_HOURS: Double = 48.0
    const val WATCHLIST_HALF_LIFE_HOURS: Double = 96.0
    const val REACTION_LOVE_HALF_LIFE_HOURS: Double = 336.0   // 14 days
    const val REACTION_LIKE_HALF_LIFE_HOURS: Double = 240.0   // 10 days
    const val REACTION_DISLIKE_HALF_LIFE_HOURS: Double = 168.0 // 7 days

    private const val LOVE_BOOST_WEIGHT = 3.6
    private const val LIKE_BOOST_WEIGHT = 1.4
    private const val NOT_FOR_ME_SOFT_PENALTY = -0.45

    private const val BAYESIAN_PRIOR_MEAN = 6.8
    private const val BAYESIAN_MIN_VOTES = 250.0
    private const val BM25_K1 = 1.5
    private const val BM25_B = 0.75
    private const val LN2 = 0.6931471805599453

    // 8D canonical cinema dimensions:
    // 0: Action/Adventure, 1: Sci-Fi/Fantasy, 2: Drama/Romance, 3: Thriller/Crime,
    // 4: Comedy/Family, 5: Horror/Mystery, 6: Anime/Animation, 7: Documentary/Classic
    private val DIMENSION_KEYWORDS: Array<Set<String>> = arrayOf(
        setOf("action", "adventure", "war", "western", "martial", "superhero", "28", "12", "10759"),
        setOf("sci-fi", "scifi", "science", "fantasy", "space", "cyber", "878", "14", "10765"),
        setOf("drama", "romance", "biography", "history", "melodrama", "k-drama", "kdrama", "18", "10749"),
        setOf("thriller", "crime", "noir", "spy", "heist", "suspense", "53", "80"),
        setOf("comedy", "family", "kids", "sitcom", "slice", "music", "35", "10751"),
        setOf("horror", "mystery", "slasher", "supernatural", "occult", "27", "9648"),
        setOf("anime", "animation", "shonen", "seinen", "isekai", "manga", "16"),
        setOf("documentary", "classic", "archive", "vintage", "public domain", "99", "36"),
    )

    fun temporalDecay(ageMs: Long, halfLifeHours: Double): Double {
        if (ageMs <= 0L) return 1.0
        val ageHours = ageMs.toDouble() / 3_600_000.0
        return exp(-LN2 * ageHours / halfLifeHours)
    }

    fun bayesianQualityScore(rating: Double?, estimatedVotes: Double = 500.0): Double {
        val raw = rating?.takeIf { it > 0.0 }?.coerceIn(1.0, 10.0) ?: BAYESIAN_PRIOR_MEAN
        val v = estimatedVotes.coerceAtLeast(0.0)
        return ((v / (v + BAYESIAN_MIN_VOTES)) * raw) +
            ((BAYESIAN_MIN_VOTES / (v + BAYESIAN_MIN_VOTES)) * BAYESIAN_PRIOR_MEAN)
    }

    fun timeOfDayDimensionWeights(hourOfDay: Int): DoubleArray {
        val h = ((hourOfDay % 24) + 24) % 24
        return when (h) {
            in 6..11 -> doubleArrayOf(0.95, 0.95, 1.0, 0.85, 1.25, 0.70, 1.10, 1.20)  // Morning: light/family/doc
            in 12..17 -> doubleArrayOf(1.15, 1.15, 1.0, 1.05, 1.10, 0.85, 1.15, 1.0)  // Daytime: action/anime/sci-fi
            in 18..22 -> doubleArrayOf(1.20, 1.20, 1.15, 1.15, 1.05, 1.05, 1.10, 0.95) // Prime evening: cinema blockbusters
            else -> doubleArrayOf(0.90, 1.15, 1.05, 1.25, 0.85, 1.30, 1.20, 1.05)      // Late night: thriller/horror/anime
        }
    }

    fun matchesMediaId(item: MediaItem, blockedIds: Set<String>): Boolean {
        if (blockedIds.isEmpty()) return false
        if (item.mediaKey in blockedIds || item.exactId in blockedIds) return true
        val normalizedKey = item.mediaKey.lowercase(Locale.US)
        val normalizedExact = item.exactId.lowercase(Locale.US)
        return blockedIds.any { raw ->
            val lower = raw.lowercase(Locale.US)
            lower == normalizedKey ||
                lower == normalizedExact ||
                lower.endsWith(":$normalizedExact")
        }
    }

    fun filterNotForMe(
        candidates: List<MediaItem>,
        notForMeIds: Set<String>,
    ): List<MediaItem> {
        if (notForMeIds.isEmpty() || candidates.isEmpty()) return candidates
        return candidates.filterNot { matchesMediaId(it, notForMeIds) }
    }

    fun extractItemVector(
        item: MediaItem,
        idfWeights: DoubleArray = DoubleArray(VECTOR_DIM) { 1.0 },
    ): DoubleArray {
        val raw = DoubleArray(VECTOR_DIM)
        val tokens = buildString {
            append(item.title.lowercase(Locale.US)).append(' ')
            append(item.subtitle.lowercase(Locale.US)).append(' ')
            append(item.overview.lowercase(Locale.US)).append(' ')
            item.genreIds.forEach { append(it).append(' ') }
        }
        for (d in 0 until VECTOR_DIM) {
            var hits = 0.0
            for (kw in DIMENSION_KEYWORDS[d]) {
                if (tokens.contains(kw)) hits += 1.0
            }
            raw[d] = hits
        }
        if (item.source == MediaSource.ANIME) raw[6] += 2.5
        if (item.source == MediaSource.ARCHIVE_MOVIE) raw[7] += 2.0
        if (raw.all { it == 0.0 }) {
            // Neutral cinema fallback distributed lightly across Drama/Action
            raw[0] = 0.35
            raw[2] = 0.55
        }
        for (d in 0 until VECTOR_DIM) {
            raw[d] *= idfWeights[d]
        }
        return l2Normalize(raw)
    }

    fun computeIdfWeights(candidates: List<MediaItem>): DoubleArray {
        if (candidates.isEmpty()) return DoubleArray(VECTOR_DIM) { 1.0 }
        val df = IntArray(VECTOR_DIM)
        val unit = DoubleArray(VECTOR_DIM) { 1.0 }
        candidates.forEach { item ->
            val v = extractItemVector(item, unit)
            for (d in 0 until VECTOR_DIM) {
                if (v[d] > 0.05) df[d]++
            }
        }
        val n = candidates.size.toDouble()
        return DoubleArray(VECTOR_DIM) { d ->
            ln((n + 1.0) / (df[d].toDouble() + 1.0)) + 1.0
        }
    }

    fun buildUserTasteProfile(
        signals: RecommendationSignals,
        idfWeights: DoubleArray = DoubleArray(VECTOR_DIM) { 1.0 },
    ): Pair<DoubleArray, IntArray> {
        val profile = DoubleArray(VECTOR_DIM)
        val dimensionExposures = IntArray(VECTOR_DIM)
        val now = signals.nowMs

        // 0. Explicit 3-tier reactions (strongest intentional signal)
        signals.reactions.forEach { reaction ->
            val genreTokens = parseGenresJson(reaction.genresJson).joinToString(" ")
            val combinedText = "$genreTokens ${reaction.title} ${reaction.mediaType} ${reaction.studioOrCast}"
            val vec = vectorFromKeywords(combinedText, idfWeights)
            val (baseWeight, halfLife) = when (reaction.reactionType) {
                ContentReactionType.LOVE -> LOVE_BOOST_WEIGHT to REACTION_LOVE_HALF_LIFE_HOURS
                ContentReactionType.LIKE -> LIKE_BOOST_WEIGHT to REACTION_LIKE_HALF_LIFE_HOURS
                ContentReactionType.NOT_FOR_ME -> NOT_FOR_ME_SOFT_PENALTY to REACTION_DISLIKE_HALF_LIFE_HOURS
            }
            val decay = temporalDecay(now - reaction.updatedAt, halfLife)
            val weight = baseWeight * decay
            for (d in 0 until VECTOR_DIM) {
                profile[d] += vec[d] * weight
                if (vec[d] > 0.1 && reaction.reactionType != ContentReactionType.NOT_FOR_ME) {
                    dimensionExposures[d]++
                }
            }
        }

        // 1. Implicit telemetry events (6h half-life)
        signals.telemetryEvents.forEach { event ->
            val decay = temporalDecay(now - event.createdAt, TELEMETRY_HALF_LIFE_HOURS)
            val w = event.weight * decay
            val vec = vectorFromKeywords(event.genresCsv + " " + event.queryText.orEmpty(), idfWeights)
            for (d in 0 until VECTOR_DIM) {
                profile[d] += vec[d] * w
                if (vec[d] > 0.1) dimensionExposures[d]++
            }
        }

        // 2. Playback history (48h half-life, completion boost >=80%, fast-skip penalty <15s)
        signals.playbackHistory.forEach { entry ->
            val decay = temporalDecay(now - entry.lastWatchedAt, HISTORY_HALF_LIFE_HOURS)
            val completionBoost = when {
                entry.durationMs > 0L && entry.positionMs.toDouble() / entry.durationMs.toDouble() >= 0.80 -> 2.4
                entry.positionMs in 1L..14_999L -> -1.4
                else -> 1.0
            }
            val vec = extractItemVector(entry.item, idfWeights)
            for (d in 0 until VECTOR_DIM) {
                profile[d] += vec[d] * completionBoost * decay
                if (vec[d] > 0.1) dimensionExposures[d]++
            }
        }

        // 3. Watchlist signals (96h half-life)
        signals.watchlist.forEachIndexed { idx, item ->
            val syntheticAgeMs = idx.toLong() * 6L * 3_600_000L
            val decay = temporalDecay(syntheticAgeMs, WATCHLIST_HALF_LIFE_HOURS)
            val vec = extractItemVector(item, idfWeights)
            for (d in 0 until VECTOR_DIM) {
                profile[d] += vec[d] * 1.6 * decay
                if (vec[d] > 0.1) dimensionExposures[d]++
            }
        }

        // Apply time-of-day mood weights and floor at 0 so NOT_FOR_ME never locks out a whole genre
        val tod = timeOfDayDimensionWeights(signals.currentHourOfDay)
        for (d in 0 until VECTOR_DIM) {
            profile[d] = max(0.0, profile[d]) * tod[d]
        }

        return l2Normalize(profile) to dimensionExposures
    }

    /**
     * Pure contextual & popularity baseline used when Safe / Family Mode is active
     * (zero behavioral profiling, zero telemetry or reaction influence).
     */
    fun rankContextualBaseline(
        candidates: List<MediaItem>,
        limit: Int = candidates.size,
    ): List<MediaItem> {
        if (candidates.size <= 1 || limit <= 0) return candidates.take(limit.coerceAtLeast(0))
        return candidates
            .mapIndexed { index, item ->
                val popularityRankScore = 1.0 - (index.toDouble() / (candidates.size + 4).toDouble())
                val qualityNorm = bayesianQualityScore(item.rating) / 10.0
                item to ((0.30 * popularityRankScore) + (0.70 * qualityNorm))
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }

    /**
     * Full 3-Stage Hybrid Ranker:
     * - Immediately hides `NOT_FOR_ME` items.
     * - Exploitation pool (75%): taste cosine similarity + LOVE language/studio boost + Bayesian quality + MMR diversity.
     * - Exploration pool (25%): UCB1 underrepresented dimensions + high Bayesian quality.
     */
    fun rankCandidates(
        candidates: List<MediaItem>,
        signals: RecommendationSignals,
        limit: Int = candidates.size,
        mmrLambda: Double = 0.72,
    ): List<MediaItem> {
        if (candidates.isEmpty() || limit <= 0) return emptyList()

        val notForMeIds = signals.reactions
            .filter { it.reactionType == ContentReactionType.NOT_FOR_ME }
            .map { it.mediaId }
            .toSet()

        val filtered = filterNotForMe(candidates, notForMeIds)
        if (filtered.size <= 1) return filtered.take(limit)

        val idf = computeIdfWeights(filtered)
        val (userVec, dimCounts) = buildUserTasteProfile(signals, idf)
        val hasPersonalization = userVec.any { it > 0.01 }
        val totalExposures = dimCounts.sum().coerceAtLeast(1).toDouble()

        val lovedLanguages = signals.reactions
            .filter { it.reactionType == ContentReactionType.LOVE && it.language.isNotBlank() }
            .map { it.language.trim().lowercase(Locale.US) }
            .toSet()
        val lovedStudios = signals.reactions
            .filter { it.reactionType == ContentReactionType.LOVE && it.studioOrCast.isNotBlank() }
            .flatMap { tokenize(it.studioOrCast) }
            .filter { it.length >= 3 }
            .toSet()
        val dislikedStudios = signals.reactions
            .filter { it.reactionType == ContentReactionType.NOT_FOR_ME && it.studioOrCast.isNotBlank() }
            .flatMap { tokenize(it.studioOrCast) }
            .filter { it.length >= 3 }
            .toSet()

        val vectors = filtered.associateWith { extractItemVector(it, idf) }

        val exploitScores = filtered.associateWith { item ->
            val vec = vectors.getValue(item)
            val qualityNorm = bayesianQualityScore(item.rating) / 10.0
            val sim = if (hasPersonalization) cosineSimilarity(userVec, vec) else 0.5
            val langBonus = computeLanguageAffinityBonus(item, lovedLanguages, signals.preferredLanguage)
            val studioDelta = computeStudioAffinityDelta(item, lovedStudios, dislikedStudios)
            (0.58 * sim) + (0.34 * qualityNorm) + langBonus + studioDelta
        }

        val exploreScores = filtered.associateWith { item ->
            val vec = vectors.getValue(item)
            val dominantDim = vec.indices.maxByOrNull { vec[it] } ?: 0
            val nArm = dimCounts[dominantDim].toDouble() + 1.0
            val ucbBonus = sqrt((2.0 * ln(totalExposures + 2.0)) / nArm)
            val qualityNorm = bayesianQualityScore(item.rating) / 10.0
            (0.55 * ucbBonus) + (0.45 * qualityNorm)
        }

        val targetCount = minOf(limit, filtered.size)
        val exploitQuota = max(1, (targetCount * 0.75).toInt())
        val exploreQuota = (targetCount - exploitQuota).coerceAtLeast(0)

        // Stage 3a: MMR diversity selection for 75% exploitation slice
        val remainingExploit = filtered.toMutableList()
        val selectedExploit = mutableListOf<MediaItem>()
        while (selectedExploit.size < exploitQuota && remainingExploit.isNotEmpty()) {
            val best = remainingExploit.maxBy { candidate ->
                val rel = exploitScores.getValue(candidate)
                val maxSim = if (selectedExploit.isEmpty()) {
                    0.0
                } else {
                    val cv = vectors.getValue(candidate)
                    selectedExploit.maxOf { picked -> cosineSimilarity(cv, vectors.getValue(picked)) }
                }
                mmrLambda * rel - (1.0 - mmrLambda) * maxSim
            }
            selectedExploit += best
            remainingExploit.remove(best)
        }

        // Stage 3b: UCB1 exploration slice (25%) from unseen candidates
        val selectedExplore = remainingExploit
            .sortedByDescending { exploreScores.getValue(it) }
            .take(exploreQuota)

        // Interleave 3 exploit : 1 explore cleanly (75/25 split)
        val merged = ArrayList<MediaItem>(targetCount)
        var ei = 0
        var xi = 0
        while (merged.size < targetCount && (ei < selectedExploit.size || xi < selectedExplore.size)) {
            repeat(3) {
                if (ei < selectedExploit.size && merged.size < targetCount) {
                    merged += selectedExploit[ei++]
                }
            }
            if (xi < selectedExplore.size && merged.size < targetCount) {
                merged += selectedExplore[xi++]
            }
        }
        return merged
    }

    /**
     * Builds the dynamic `"Because You Loved [Title]"` Home row by rotating cleanly among the user's
     * most recently Loved titles and matching genre, language, and studio/type while excluding
     * already-watched items, `NOT_FOR_ME` items, and the seed title itself.
     */
    fun buildBecauseYouLovedRow(
        lovedReactions: List<ContentReactionEntity>,
        candidates: List<MediaItem>,
        watchedKeys: Set<String> = emptySet(),
        notForMeIds: Set<String> = emptySet(),
        rotationSeed: Int = 0,
        limit: Int = 12,
    ): BecauseYouLovedRow? {
        if (lovedReactions.isEmpty() || candidates.isEmpty() || limit <= 0) return null

        val recentLoved = lovedReactions
            .filter { it.reactionType == ContentReactionType.LOVE && it.title.isNotBlank() }
            .sortedByDescending { it.updatedAt }
            .take(5)
        if (recentLoved.isEmpty()) return null

        val eligibleCandidates = candidates
            .distinctBy { it.mediaKey }
            .filterNot { item ->
                matchesMediaId(item, notForMeIds) || matchesMediaId(item, watchedKeys)
            }
        if (eligibleCandidates.isEmpty()) return null

        val idf = computeIdfWeights(eligibleCandidates)
        val startIdx = ((rotationSeed % recentLoved.size) + recentLoved.size) % recentLoved.size

        for (offset in recentLoved.indices) {
            val seed = recentLoved[(startIdx + offset) % recentLoved.size]
            val seedGenres = parseGenresJson(seed.genresJson)
            val seedGenreSet = seedGenres.map { it.lowercase(Locale.US) }.toSet()
            val seedLang = seed.language.trim().lowercase(Locale.US)
            val seedStudioTokens = tokenize(seed.studioOrCast).filter { it.length >= 3 }.toSet()
            val seedVec = vectorFromKeywords(
                "${seedGenres.joinToString(" ")} ${seed.title} ${seed.mediaType} ${seed.studioOrCast}",
                idf,
            )

            val scored = eligibleCandidates
                .filterNot { item ->
                    matchesMediaId(item, setOf(seed.mediaId)) ||
                        item.title.equals(seed.title, ignoreCase = true)
                }
                .mapNotNull { item ->
                    val itemVec = extractItemVector(item, idf)
                    val cosine = cosineSimilarity(seedVec, itemVec)

                    val itemText = "${item.title} ${item.subtitle} ${item.overview} ${item.genreIds.joinToString(" ")}"
                        .lowercase(Locale.US)
                    val genreHits = seedGenreSet.count { g -> g.length >= 2 && itemText.contains(g) }
                    val genreScore = (genreHits.coerceAtMost(3) / 3.0) * 0.45

                    val itemLang = item.originalLanguage?.trim()?.lowercase(Locale.US).orEmpty()
                    val langScore = if (seedLang.isNotBlank() && itemLang.isNotBlank() &&
                        (itemLang == seedLang || itemLang.startsWith(seedLang) || seedLang.startsWith(itemLang))
                    ) {
                        0.28
                    } else {
                        0.0
                    }

                    val studioHits = seedStudioTokens.count { tok -> itemText.contains(tok) }
                    val studioScore = if (studioHits > 0) 0.25 else 0.0

                    val typeScore = if (matchesMediaType(seed.mediaType, item.source)) 0.14 else 0.0

                    val similarity = (cosine * 0.48) + genreScore + langScore + studioScore + typeScore
                    val qualityNorm = bayesianQualityScore(item.rating) / 10.0

                    // Require a real genre/language/studio/vector link so rows stay genuinely relevant
                    val hasConcreteMatch = genreHits > 0 || langScore > 0.0 || studioHits > 0 || cosine >= 0.42
                    if (!hasConcreteMatch) {
                        null
                    } else {
                        item to (similarity + (0.18 * qualityNorm))
                    }
                }
                .sortedByDescending { it.second }
                .take(limit)
                .map { it.first }

            if (scored.isNotEmpty()) {
                return BecauseYouLovedRow(
                    sourceMediaId = seed.mediaId,
                    sourceTitle = seed.title,
                    items = scored,
                )
            }
        }
        return null
    }

    /**
     * Okapi BM25 + Character 3-Gram Fuzzy Similarity search ranker.
     */
    fun rankSearchResults(
        query: String,
        candidates: List<MediaItem>,
    ): List<MediaItem> {
        val cleanQuery = query.trim().lowercase(Locale.US)
        if (cleanQuery.isEmpty() || candidates.size <= 1) return candidates

        val queryTokens = tokenize(cleanQuery)
        val queryTrigrams = trigrams(cleanQuery)

        val docs = candidates.map { item ->
            val titleTokens = tokenize(item.title)
            val bodyTokens = tokenize("${item.subtitle} ${item.overview}")
            // Weight title tokens 3x higher than synopsis tokens
            titleTokens + titleTokens + titleTokens + bodyTokens
        }
        val avgDocLen = docs.map { it.size }.average().coerceAtLeast(1.0)
        val nDocs = docs.size.toDouble()

        val docFreq = HashMap<String, Int>()
        queryTokens.toSet().forEach { term ->
            docFreq[term] = docs.count { doc -> term in doc }
        }

        return candidates.indices.sortedByDescending { idx ->
            val item = candidates[idx]
            val doc = docs[idx]
            val docLen = doc.size.toDouble().coerceAtLeast(1.0)

            // Okapi BM25
            var bm25 = 0.0
            for (term in queryTokens) {
                val tf = doc.count { it == term }.toDouble()
                if (tf > 0.0) {
                    val df = (docFreq[term] ?: 0).toDouble()
                    val idf = ln(((nDocs - df + 0.5) / (df + 0.5)) + 1.0)
                    val denom = tf + BM25_K1 * (1.0 - BM25_B + BM25_B * (docLen / avgDocLen))
                    bm25 += idf * ((tf * (BM25_K1 + 1.0)) / denom)
                }
            }

            // Character 3-gram Jaccard fuzzy similarity on title
            val titleLower = item.title.lowercase(Locale.US)
            val titleTrigrams = trigrams(titleLower)
            val fuzzy = jaccard(queryTrigrams, titleTrigrams)

            val exactTitleBonus = when {
                titleLower == cleanQuery -> 5.0
                titleLower.startsWith(cleanQuery) -> 2.5
                titleLower.contains(cleanQuery) -> 1.2
                else -> 0.0
            }

            val qualityTieBreak = bayesianQualityScore(item.rating) * 0.08
            exactTitleBonus + (bm25 * 1.4) + (fuzzy * 3.0) + qualityTieBreak
        }.map { candidates[it] }
    }

    internal fun parseGenresJson(rawJson: String): List<String> {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return emptyList()
        return trimmed
            .removePrefix("[")
            .removeSuffix("]")
            .split(",")
            .map { it.trim().trim('"', '\'') }
            .filter { it.isNotBlank() }
    }

    internal fun encodeGenresJson(genres: List<String>): String {
        val clean = genres.map { it.trim().replace("\"", "") }.filter { it.isNotBlank() }.distinct()
        if (clean.isEmpty()) return "[]"
        return clean.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }
    }

    private fun computeLanguageAffinityBonus(
        item: MediaItem,
        lovedLanguages: Set<String>,
        preferredLanguage: AudioLanguagePreference,
    ): Double {
        var bonus = 0.0
        val lang = item.originalLanguage?.trim()?.lowercase(Locale.US).orEmpty()
        if (lang.isNotBlank() && lovedLanguages.any { it == lang || it.startsWith(lang) || lang.startsWith(it) }) {
            bonus += 0.14
        }
        if (preferredLanguage != AudioLanguagePreference.AUTO &&
            (preferredLanguage.matchesLanguage(item.originalLanguage) || preferredLanguage.matchesLanguage(item.subtitle))
        ) {
            bonus += 0.09
        }
        return bonus
    }

    private fun computeStudioAffinityDelta(
        item: MediaItem,
        lovedStudios: Set<String>,
        dislikedStudios: Set<String>,
    ): Double {
        if (lovedStudios.isEmpty() && dislikedStudios.isEmpty()) return 0.0
        val text = "${item.title} ${item.subtitle} ${item.overview}".lowercase(Locale.US)
        var delta = 0.0
        if (lovedStudios.any { text.contains(it) }) delta += 0.12
        if (dislikedStudios.any { text.contains(it) }) delta -= 0.07
        return delta
    }

    private fun matchesMediaType(reactionMediaType: String, source: MediaSource): Boolean {
        val norm = reactionMediaType.trim().uppercase(Locale.US)
        return when {
            norm == source.name -> true
            norm.contains("ANIME") -> source.isAnime
            norm.contains("SERIES") || norm.contains("TV") -> source.isSeries
            norm.contains("MOVIE") -> source.isMovie
            else -> false
        }
    }

    internal fun trigrams(text: String): Set<String> {
        val normalized = text.lowercase(Locale.US).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return emptySet()
        val padded = "  $normalized  "
        val result = HashSet<String>(padded.length)
        for (i in 0..padded.length - 3) {
            result += padded.substring(i, i + 3)
        }
        return result
    }

    private fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val intersection = a.count { it in b }.toDouble()
        val union = (a.size + b.size - intersection).coerceAtLeast(1.0)
        return intersection / union
    }

    private fun tokenize(text: String): List<String> =
        text.lowercase(Locale.US)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 }

    private fun vectorFromKeywords(rawText: String, idfWeights: DoubleArray): DoubleArray {
        val lower = rawText.lowercase(Locale.US)
        val raw = DoubleArray(VECTOR_DIM)
        for (d in 0 until VECTOR_DIM) {
            for (kw in DIMENSION_KEYWORDS[d]) {
                if (lower.contains(kw)) raw[d] += 1.0
            }
            raw[d] *= idfWeights[d]
        }
        return l2Normalize(raw)
    }

    private fun l2Normalize(vec: DoubleArray): DoubleArray {
        var sumSq = 0.0
        for (v in vec) sumSq += v * v
        val norm = sqrt(sumSq)
        if (norm <= 1e-9) return vec
        return DoubleArray(vec.size) { i -> vec[i] / norm }
    }

    fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var magA = 0.0
        var magB = 0.0
        for (i in 0 until minOf(a.size, b.size)) {
            dot += a[i] * b[i]
            magA += a[i] * a[i]
            magB += b[i] * b[i]
        }
        val denom = sqrt(magA) * sqrt(magB)
        return if (denom <= 1e-9) 0.0 else (dot / denom).coerceIn(0.0, 1.0)
    }
}
