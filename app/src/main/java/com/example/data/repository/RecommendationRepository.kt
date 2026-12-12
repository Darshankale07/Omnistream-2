package com.example.data.repository

import com.example.data.local.dao.ContentReactionDao
import com.example.data.local.dao.TelemetryEventDao
import com.example.data.local.entity.ContentReactionEntity
import com.example.data.local.entity.ContentReactionType
import com.example.data.local.entity.TelemetryEventEntity
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaItem
import com.example.domain.recommendation.BecauseYouLovedRow
import com.example.domain.recommendation.HybridRecommendationEngine
import com.example.domain.recommendation.RecommendationSignals
import com.example.domain.recommendation.TelemetryEventType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Persists explicit 3-tier reactions and implicit user interaction telemetry locally in Room,
 * runs the 3-Stage Hybrid Recommendation Engine invisibly under the hood, and enforces
 * strict non-behavioral Family Mode + clean Recommendation Reset semantics.
 */
class RecommendationRepository(
    private val telemetryDao: TelemetryEventDao,
    private val libraryRepository: LibraryRepository,
    private val contentReactionDao: ContentReactionDao? = null,
    private val isFamilyModeProvider: suspend () -> Boolean = { false },
    private val preferredLanguageProvider: suspend () -> AudioLanguagePreference = { AudioLanguagePreference.AUTO },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    private val _resetVersion = MutableStateFlow(0L)
    val resetVersion: StateFlow<Long> = _resetVersion.asStateFlow()

    fun observeReaction(mediaId: String): Flow<ContentReactionType?> =
        contentReactionDao?.observeByMediaId(mediaId)?.map { it?.reactionType } ?: flowOf(null)

    fun observeAllReactions(): Flow<List<ContentReactionEntity>> =
        contentReactionDao?.observeAll() ?: flowOf(emptyList())

    fun observeLovedReactions(): Flow<List<ContentReactionEntity>> =
        contentReactionDao?.observeLoved() ?: flowOf(emptyList())

    fun observeNotForMeIds(): Flow<Set<String>> =
        contentReactionDao?.observeNotForMeIds()?.map { it.toSet() } ?: flowOf(emptySet())

    /**
     * Toggles a 3-tier reaction for [mediaId]. Tapping the already-selected reaction removes it
     * and returns null; selecting a new reaction saves/updates it and returns the saved value.
     */
    suspend fun toggleReaction(
        mediaId: String,
        mediaType: String,
        title: String,
        reaction: ContentReactionType,
        genres: List<String> = emptyList(),
        language: String = "",
        studioOrCast: String = "",
    ): ContentReactionType? = withContext(Dispatchers.IO) {
        val dao = contentReactionDao ?: return@withContext null
        val cleanId = mediaId.trim()
        if (cleanId.isEmpty()) return@withContext null

        val existing = dao.getByMediaId(cleanId)
        if (existing?.reactionType == reaction) {
            dao.deleteByMediaId(cleanId)
            return@withContext null
        }

        dao.upsert(
            ContentReactionEntity(
                mediaId = cleanId,
                mediaType = mediaType.ifBlank { "MOVIE" },
                title = title.trim().ifBlank { cleanId },
                reaction = reaction.name,
                genresJson = HybridRecommendationEngine.encodeGenresJson(genres),
                language = language.trim(),
                studioOrCast = studioOrCast.trim().take(180),
                updatedAt = clock(),
            ),
        )
        reaction
    }

    suspend fun recordCardDwell(item: MediaItem, dwellMs: Long) {
        if (dwellMs < 1_500L) return
        if (isFamilyModeActive()) return
        recordEvent(
            mediaKey = item.mediaKey,
            type = TelemetryEventType.CARD_DWELL,
            weight = (TelemetryEventType.CARD_DWELL.baseWeight * (dwellMs.coerceAtMost(15_000L) / 5_000.0)),
            genresCsv = "${item.subtitle} ${item.genreIds.joinToString(" ")}",
            durationMs = dwellMs,
        )
    }

    suspend fun recordPlaybackOutcome(
        mediaKey: String,
        genresHint: String,
        positionMs: Long,
        durationMs: Long,
    ) {
        if (isFamilyModeActive()) return
        val ratio = if (durationMs > 0L) positionMs.toDouble() / durationMs.toDouble() else 0.0
        when {
            ratio >= 0.80 -> recordEvent(
                mediaKey = mediaKey,
                type = TelemetryEventType.PLAYBACK_COMPLETION,
                weight = TelemetryEventType.PLAYBACK_COMPLETION.baseWeight,
                genresCsv = genresHint,
                durationMs = positionMs,
            )
            positionMs in 1L..14_999L -> recordEvent(
                mediaKey = mediaKey,
                type = TelemetryEventType.FAST_SKIP,
                weight = TelemetryEventType.FAST_SKIP.baseWeight,
                genresCsv = genresHint,
                durationMs = positionMs,
            )
        }
    }

    suspend fun recordWatchlistBoost(item: MediaItem) {
        if (isFamilyModeActive()) return
        recordEvent(
            mediaKey = item.mediaKey,
            type = TelemetryEventType.WATCHLIST_ADD,
            weight = TelemetryEventType.WATCHLIST_ADD.baseWeight,
            genresCsv = "${item.subtitle} ${item.genreIds.joinToString(" ")}",
        )
    }

    suspend fun recordClipLike(clipId: String, tags: String) {
        if (isFamilyModeActive()) return
        recordEvent(
            mediaKey = "CLIP:$clipId",
            type = TelemetryEventType.CLIP_LIKE,
            weight = TelemetryEventType.CLIP_LIKE.baseWeight,
            genresCsv = tags,
        )
    }

    suspend fun recordSearchRefinement(query: String) {
        if (isFamilyModeActive()) return
        val clean = query.trim().take(80)
        if (clean.length < 2) return
        recordEvent(
            mediaKey = "SEARCH:${clean.lowercase()}",
            type = TelemetryEventType.SEARCH_REFINEMENT,
            weight = TelemetryEventType.SEARCH_REFINEMENT.baseWeight,
            queryText = clean,
        )
    }

    suspend fun rankForHome(candidates: List<MediaItem>, limit: Int = 20): List<MediaItem> =
        withContext(Dispatchers.Default) {
            if (candidates.size <= 1) return@withContext candidates
            // Family / Safe mode: strictly contextual and popularity-based — zero behavioral reads
            if (isFamilyModeActive()) {
                return@withContext HybridRecommendationEngine.rankContextualBaseline(
                    candidates = candidates,
                    limit = limit,
                )
            }

            val now = clock()
            val since = now - FOURTEEN_DAYS_MS
            val events = runCatching { telemetryDao.getRecentEvents(since, limit = 300) }.getOrDefault(emptyList())
            val history = runCatching { libraryRepository.history.first() }.getOrDefault(emptyList())
            val watchlist = runCatching { libraryRepository.watchlist.first() }.getOrDefault(emptyList())
            val reactions = runCatching { contentReactionDao?.getAllSnapshot().orEmpty() }.getOrDefault(emptyList())
            val preferredLang = runCatching { preferredLanguageProvider() }.getOrDefault(AudioLanguagePreference.AUTO)
            val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)

            HybridRecommendationEngine.rankCandidates(
                candidates = candidates,
                signals = RecommendationSignals(
                    telemetryEvents = events,
                    playbackHistory = history,
                    watchlist = watchlist,
                    reactions = reactions,
                    preferredLanguage = preferredLang,
                    nowMs = now,
                    currentHourOfDay = hour,
                ),
                limit = limit,
            )
        }

    /**
     * Generates the `"Because You Loved [Title]"` Home row when at least one `LOVE` reaction exists
     * and Family Mode is OFF. Automatically returns null when Family Mode is ON or no Loved titles exist.
     */
    suspend fun buildBecauseYouLoved(
        candidates: List<MediaItem>,
        rotationSeed: Int = 0,
        limit: Int = 12,
    ): BecauseYouLovedRow? = withContext(Dispatchers.Default) {
        if (candidates.isEmpty() || isFamilyModeActive()) return@withContext null
        val reactions = runCatching { contentReactionDao?.getAllSnapshot().orEmpty() }.getOrDefault(emptyList())
        val loved = reactions.filter { it.reactionType == ContentReactionType.LOVE }
        if (loved.isEmpty()) return@withContext null

        val notForMeIds = reactions
            .filter { it.reactionType == ContentReactionType.NOT_FOR_ME }
            .map { it.mediaId }
            .toSet()
        val watchedKeys = runCatching {
            libraryRepository.history.first().map { it.item.mediaKey }.toSet()
        }.getOrDefault(emptySet())

        HybridRecommendationEngine.buildBecauseYouLovedRow(
            lovedReactions = loved,
            candidates = candidates,
            watchedKeys = watchedKeys,
            notForMeIds = notForMeIds,
            rotationSeed = rotationSeed,
            limit = limit,
        )
    }

    fun rankSearchResults(query: String, candidates: List<MediaItem>): List<MediaItem> =
        HybridRecommendationEngine.rankSearchResults(query = query, candidates = candidates)

    /**
     * Clears explicit reactions and behavioral telemetry while strictly preserving
     * My List, Watch History, Downloads, and playback preferences.
     */
    suspend fun resetRecommendations() = withContext(Dispatchers.IO) {
        contentReactionDao?.clearAll()
        telemetryDao.clearAll()
        _resetVersion.update { it + 1L }
    }

    suspend fun clearTelemetry() = withContext(Dispatchers.IO) {
        telemetryDao.clearAll()
    }

    private suspend fun isFamilyModeActive(): Boolean =
        runCatching { isFamilyModeProvider() }.getOrDefault(false)

    private suspend fun recordEvent(
        mediaKey: String,
        type: TelemetryEventType,
        weight: Double,
        genresCsv: String = "",
        queryText: String? = null,
        durationMs: Long = 0L,
    ) = withContext(Dispatchers.IO) {
        if (isFamilyModeActive()) return@withContext
        val now = clock()
        val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        runCatching {
            telemetryDao.insert(
                TelemetryEventEntity(
                    mediaKey = mediaKey.take(128),
                    eventType = type.name,
                    weight = weight,
                    genresCsv = genresCsv.take(240),
                    queryText = queryText?.take(80),
                    durationMs = durationMs.coerceAtLeast(0L),
                    hourOfDay = hour,
                    createdAt = now,
                ),
            )
            if (telemetryDao.countAll() > 1100) {
                telemetryDao.pruneOlderThan(1000)
            }
        }
    }

    companion object {
        private const val FOURTEEN_DAYS_MS = 14L * 24L * 3_600_000L
    }
}
