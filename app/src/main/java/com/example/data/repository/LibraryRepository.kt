package com.example.data.repository

import com.example.data.local.dao.EpisodeProgressDao
import com.example.data.local.dao.MediaCollectionDao
import com.example.data.local.dao.PlaybackHistoryDao
import com.example.data.local.dao.WatchlistDao
import com.example.data.local.entity.EpisodeProgressEntity
import com.example.data.local.entity.MediaCollectionEntity
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.local.entity.WatchlistEntity
import com.example.domain.model.ContinueWatchingEntry
import com.example.domain.model.MediaCollectionCategory
import com.example.domain.model.MediaCollectionEntry
import com.example.domain.model.MediaCollectionStatus
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.TvEpisodeProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class LibraryRepository(
    private val watchlistDao: WatchlistDao,
    private val playbackHistoryDao: PlaybackHistoryDao,
    private val mediaCollectionDao: MediaCollectionDao? = null,
    private val episodeProgressDao: EpisodeProgressDao? = null,
) {
    val watchlist: Flow<List<MediaItem>> = watchlistDao.observeAll().map { rows ->
        rows.mapNotNull { it.toDomainOrNull() }
    }

    val continueWatching: Flow<List<ContinueWatchingEntry>> =
        playbackHistoryDao.observeContinueWatching().map { rows ->
            rows.mapNotNull { it.toContinueWatchingOrNull() }
        }

    val history: Flow<List<ContinueWatchingEntry>> =
        playbackHistoryDao.observeHistory().map { rows ->
            rows.mapNotNull { it.toContinueWatchingOrNull() }
        }

    val mediaCollection: Flow<List<MediaCollectionEntry>> =
        mediaCollectionDao?.observeAll()?.map { rows -> rows.mapNotNull { it.toDomainOrNull() } }
            ?: flowOf(emptyList())

    val continueWatchingCollection: Flow<List<MediaCollectionEntry>> =
        mediaCollectionDao?.observeContinueWatching()?.map { rows ->
            rows.mapNotNull { it.toDomainOrNull() }
        } ?: flowOf(emptyList())

    fun observeCollectionByCategory(category: MediaCollectionCategory): Flow<List<MediaCollectionEntry>> =
        mediaCollectionDao?.observeByCategory(category.name)?.map { rows ->
            rows.mapNotNull { it.toDomainOrNull() }
        } ?: flowOf(emptyList())

    fun observeCollectionEntry(source: MediaSource, exactId: String): Flow<MediaCollectionEntry?> {
        val key = MediaItem.buildMediaKey(source, exactId)
        return mediaCollectionDao?.observeEntry(key)?.map { it?.toDomainOrNull() } ?: flowOf(null)
    }

    fun observeEpisodeProgress(source: MediaSource, exactId: String): Flow<Map<Pair<Int, Int>, TvEpisodeProgress>> {
        val key = MediaItem.buildMediaKey(source, exactId)
        return episodeProgressDao?.observeForShow(key)?.map { list ->
            list.associate { (it.seasonNumber to it.episodeNumber) to it.toDomain() }
        } ?: flowOf(emptyMap())
    }

    fun observeIsInWatchlist(source: MediaSource, exactId: String): Flow<Boolean> =
        watchlistDao.observeIsSaved(MediaItem.buildMediaKey(source, exactId))

    fun observePlaybackHistoryEntry(source: MediaSource, exactId: String): Flow<PlaybackHistoryEntity?> =
        playbackHistoryDao.observeEntry(MediaItem.buildMediaKey(source, exactId))

    fun observeResumePositionMs(source: MediaSource, exactId: String): Flow<Long> =
        playbackHistoryDao.observeResumePosition(MediaItem.buildMediaKey(source, exactId))
            .map { it ?: 0L }

    fun observeWatchlistCount(): Flow<Int> = watchlistDao.observeCount()

    fun observeHistoryCount(): Flow<Int> = playbackHistoryDao.observeCount()

    suspend fun setCollectionStatus(
        item: MediaItem,
        status: MediaCollectionStatus,
        totalEpisodes: Int? = null,
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = mediaCollectionDao?.getEntry(item.mediaKey)
        mediaCollectionDao?.upsert(
            MediaCollectionEntity(
                mediaKey = item.mediaKey,
                exactId = item.exactId,
                source = item.source.name,
                mediaType = MediaCollectionCategory.fromSource(item.source).name,
                title = item.title,
                subtitle = item.subtitle,
                posterUrl = item.posterUrl,
                backdropUrl = item.backdropUrl,
                year = item.year,
                rating = item.rating,
                status = status.name,
                lastWatchedSeason = existing?.lastWatchedSeason ?: 1,
                lastWatchedEpisode = existing?.lastWatchedEpisode ?: 1,
                lastPositionMs = existing?.lastPositionMs ?: 0L,
                lastDurationMs = existing?.lastDurationMs ?: (item.durationSeconds?.times(1000L) ?: 0L),
                totalEpisodes = totalEpisodes ?: existing?.totalEpisodes,
                updatedAt = now,
            ),
        )
        // Explicit user save writes to watchlist table
        watchlistDao.upsert(
            WatchlistEntity(
                mediaKey = item.mediaKey,
                exactId = item.exactId,
                source = item.source.name,
                title = item.title,
                subtitle = item.subtitle,
                overview = item.overview,
                posterUrl = item.posterUrl,
                backdropUrl = item.backdropUrl,
                year = item.year,
                rating = item.rating,
                durationSeconds = item.durationSeconds,
                addedAt = now,
            ),
        )
    }

    suspend fun removeFromCollection(mediaKey: String) = withContext(Dispatchers.IO) {
        mediaCollectionDao?.delete(mediaKey)
        watchlistDao.delete(mediaKey)
    }

    suspend fun toggleWatchlist(item: MediaItem): Boolean = withContext(Dispatchers.IO) {
        val existing = watchlistDao.getByMediaKey(item.mediaKey)
        if (existing != null) {
            watchlistDao.delete(item.mediaKey)
            mediaCollectionDao?.delete(item.mediaKey)
            false
        } else {
            setCollectionStatus(item, MediaCollectionStatus.PLAN_TO_WATCH)
            true
        }
    }

    suspend fun getSavedPositionMs(
        source: MediaSource,
        exactId: String,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
    ): Long = withContext(Dispatchers.IO) {
        val mediaKey = MediaItem.buildMediaKey(source, exactId)
        if (seasonNumber != null && episodeNumber != null) {
            val epKey = TvEpisodeProgress.buildEpisodeKey(mediaKey, seasonNumber, episodeNumber)
            val ep = episodeProgressDao?.getEpisode(epKey)
            return@withContext if (ep == null || ep.watched) 0L else ep.positionMs
        }
        val entry = playbackHistoryDao.getByMediaKey(mediaKey)
        if (entry == null || entry.completed || entry.isLive) 0L else entry.positionMs
    }

    /**
     * Automatically persists playback position and episode completion (>= 85%) into
     * playback_history and episode_progress ONLY. Never writes to watchlist or media_collection.
     */
    suspend fun savePlaybackProgress(
        item: MediaItem,
        positionMs: Long,
        durationMs: Long,
        seasonNumber: Int? = null,
        episodeNumber: Int? = null,
        episodeTitle: String? = null,
        totalEpisodes: Int? = null,
        isFinalEpisode: Boolean = false,
        markCompleted: Boolean = false,
        nextSeasonNumber: Int? = null,
        nextEpisodeNumber: Int? = null,
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val isLive = item.source.isLive
        val safePos = if (isLive) 0L else positionMs.coerceAtLeast(0L)
        val safeDur = if (isLive) 0L else durationMs.coerceAtLeast(0L)
        val isSeriesEpisode = item.source.isSeries && seasonNumber != null && episodeNumber != null
        val reachedCompletion = !isLive && (
            markCompleted || com.example.domain.model.PlaybackProgressCtaHelper.isCompleted(safePos, safeDur)
            )
        val completedWholeItem = if (isSeriesEpisode) {
            reachedCompletion && isFinalEpisode
        } else {
            reachedCompletion
        }

        val historySeason = when {
            !isSeriesEpisode -> null
            reachedCompletion && !isFinalEpisode -> nextSeasonNumber ?: seasonNumber
            else -> seasonNumber
        }
        val historyEpisode = when {
            !isSeriesEpisode -> null
            reachedCompletion && !isFinalEpisode -> nextEpisodeNumber ?: (episodeNumber + 1)
            else -> episodeNumber
        }
        val historyPos = when {
            completedWholeItem -> 0L
            isSeriesEpisode && reachedCompletion && !isFinalEpisode -> 0L
            else -> safePos
        }
        val historyDur = if (isSeriesEpisode && reachedCompletion && !isFinalEpisode) 0L else safeDur
        val historySubtitle = if (isSeriesEpisode && historySeason != null && historyEpisode != null) {
            val base = "S$historySeason • E$historyEpisode"
            if (!reachedCompletion && !episodeTitle.isNullOrBlank()) "$base • $episodeTitle" else base
        } else {
            item.subtitle
        }

        playbackHistoryDao.upsert(
            PlaybackHistoryEntity(
                mediaKey = item.mediaKey,
                exactId = item.exactId,
                source = item.source.name,
                title = item.title,
                subtitle = historySubtitle,
                posterUrl = item.posterUrl,
                backdropUrl = item.backdropUrl,
                positionMs = historyPos,
                durationMs = historyDur,
                isLive = isLive,
                completed = completedWholeItem,
                lastWatchedAt = now,
                seasonNumber = historySeason,
                episodeNumber = historyEpisode,
                totalEpisodes = totalEpisodes,
            ),
        )

        if (isSeriesEpisode && episodeProgressDao != null) {
            val epKey = TvEpisodeProgress.buildEpisodeKey(item.mediaKey, seasonNumber, episodeNumber)
            val existingEp = episodeProgressDao.getEpisode(epKey)
            val watched = reachedCompletion || (existingEp?.watched == true && safePos == 0L)
            episodeProgressDao.upsert(
                EpisodeProgressEntity(
                    episodeKey = epKey,
                    mediaKey = item.mediaKey,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    episodeTitle = episodeTitle.orEmpty(),
                    positionMs = if (reachedCompletion) 0L else safePos,
                    durationMs = safeDur,
                    watched = watched,
                    updatedAt = now,
                ),
            )
        }
    }

    suspend fun toggleEpisodeWatched(
        item: MediaItem,
        seasonNumber: Int,
        episodeNumber: Int,
        episodeTitle: String,
        watched: Boolean,
    ) = withContext(Dispatchers.IO) {
        val dao = episodeProgressDao ?: return@withContext
        val now = System.currentTimeMillis()
        val epKey = TvEpisodeProgress.buildEpisodeKey(item.mediaKey, seasonNumber, episodeNumber)
        val existing = dao.getEpisode(epKey)
        dao.upsert(
            EpisodeProgressEntity(
                episodeKey = epKey,
                mediaKey = item.mediaKey,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                episodeTitle = episodeTitle,
                positionMs = if (watched) 0L else (existing?.positionMs ?: 0L),
                durationMs = existing?.durationMs ?: 0L,
                watched = watched,
                updatedAt = now,
            ),
        )
    }

    suspend fun removeHistoryItem(mediaKey: String) = withContext(Dispatchers.IO) {
        playbackHistoryDao.delete(mediaKey)
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        playbackHistoryDao.clearAll()
        episodeProgressDao?.clearAll()
    }
}
