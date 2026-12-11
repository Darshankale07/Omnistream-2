package com.example.data.repository

import com.example.data.local.dao.TelemetryEventDao
import com.example.data.local.entity.TelemetryEventEntity
import com.example.domain.model.MediaItem
import com.example.domain.recommendation.HybridRecommendationEngine
import com.example.domain.recommendation.RecommendationSignals
import com.example.domain.recommendation.TelemetryEventType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Persists implicit user interaction telemetry locally in Room and runs the
 * 3-Stage Hybrid Recommendation Engine completely invisibly under the hood.
 */
class RecommendationRepository(
    private val telemetryDao: TelemetryEventDao,
    private val libraryRepository: LibraryRepository,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun recordCardDwell(item: MediaItem, dwellMs: Long) {
        if (dwellMs < 1_500L) return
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
        recordEvent(
            mediaKey = item.mediaKey,
            type = TelemetryEventType.WATCHLIST_ADD,
            weight = TelemetryEventType.WATCHLIST_ADD.baseWeight,
            genresCsv = "${item.subtitle} ${item.genreIds.joinToString(" ")}",
        )
    }

    suspend fun recordClipLike(clipId: String, tags: String) {
        recordEvent(
            mediaKey = "CLIP:$clipId",
            type = TelemetryEventType.CLIP_LIKE,
            weight = TelemetryEventType.CLIP_LIKE.baseWeight,
            genresCsv = tags,
        )
    }

    suspend fun recordSearchRefinement(query: String) {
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
            val now = clock()
            val since = now - FOURTEEN_DAYS_MS
            val events = runCatching { telemetryDao.getRecentEvents(since, limit = 300) }.getOrDefault(emptyList())
            val history = runCatching { libraryRepository.history.first() }.getOrDefault(emptyList())
            val watchlist = runCatching { libraryRepository.watchlist.first() }.getOrDefault(emptyList())
            val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)

            HybridRecommendationEngine.rankCandidates(
                candidates = candidates,
                signals = RecommendationSignals(
                    telemetryEvents = events,
                    playbackHistory = history,
                    watchlist = watchlist,
                    nowMs = now,
                    currentHourOfDay = hour,
                ),
                limit = limit,
            )
        }

    fun rankSearchResults(query: String, candidates: List<MediaItem>): List<MediaItem> =
        HybridRecommendationEngine.rankSearchResults(query = query, candidates = candidates)

    suspend fun clearTelemetry() = withContext(Dispatchers.IO) {
        telemetryDao.clearAll()
    }

    private suspend fun recordEvent(
        mediaKey: String,
        type: TelemetryEventType,
        weight: Double,
        genresCsv: String = "",
        queryText: String? = null,
        durationMs: Long = 0L,
    ) = withContext(Dispatchers.IO) {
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
