package com.example.anime.data.repository

import com.example.anime.data.local.dao.AnimeCollectionDao
import com.example.anime.data.local.dao.AnimeMetadataCacheDao
import com.example.anime.data.local.entity.AnimeCollectionEntity
import com.example.anime.data.local.entity.AnimeDetailCacheEntity
import com.example.anime.data.local.entity.AnimeFeedCacheEntity
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.provider.FallbackAnimeStreamCoordinator
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.ProviderHealthResult
import com.example.data.repository.AnimeThemePreview
import com.example.data.repository.DeepMetadataHydrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Single entry point for Anime discovery, detail metadata, episode/HLS resolution, and User Collection.
 * - Long TTL (6h) for AniList metadata to respect rate limits and keep load times instant.
 * - Short TTL (15m) for resolved stream links managed by FallbackAnimeStreamCoordinator.
 */
class AnimeRepository(
    private val aniListService: AniListService,
    private val streamCoordinator: FallbackAnimeStreamCoordinator,
    private val metadataCacheDao: AnimeMetadataCacheDao,
    private val collectionDao: AnimeCollectionDao,
    private val deepMetadataHydrator: DeepMetadataHydrator? = null,
    private val metadataTtlMs: Long = DEFAULT_METADATA_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    fun observeFeed(section: AnimeFeedSection): Flow<List<AnimeItem>> =
        metadataCacheDao.observeFeedSection(section.name).map { rows ->
            rows.map { it.toDomain() }
        }

    suspend fun loadFeed(
        section: AnimeFeedSection,
        forceRefresh: Boolean = false,
    ): AnimeServiceResult<List<AnimeItem>> = withContext(Dispatchers.IO) {
        val now = clock()
        val cached = metadataCacheDao.getFeedSection(section.name)
        val hasFreshCache = cached.isNotEmpty() && cached.all { it.expiresAt > now }

        if (!forceRefresh && hasFreshCache) {
            return@withContext AnimeServiceResult.Success(
                data = cached.map { it.toDomain() },
                fromCache = true,
            )
        }

        when (val remote = aniListService.fetchFeed(section)) {
            is AnimeServiceResult.Success -> {
                val expiresAt = now + metadataTtlMs
                val entities = remote.data.mapIndexed { idx, item ->
                    item.toFeedCacheEntity(
                        section = section.name,
                        sortOrder = idx,
                        cachedAt = now,
                        expiresAt = expiresAt,
                    )
                }
                metadataCacheDao.replaceFeedSection(section.name, entities)
                AnimeServiceResult.Success(remote.data, fromCache = false)
            }

            is AnimeServiceResult.Failure -> {
                // Return stale cached metadata gracefully if offline / rate-limited
                if (cached.isNotEmpty()) {
                    val retryAfter = if (remote.reason == AnimeErrorReason.RATE_LIMITED) {
                        remote.retryAfterSeconds ?: 60
                    } else {
                        null
                    }
                    AnimeServiceResult.Success(
                        data = cached.map { it.toDomain() },
                        fromCache = true,
                        rateLimitedRetryAfterSeconds = retryAfter,
                    )
                } else {
                    remote
                }
            }
        }
    }

    suspend fun searchAnime(filter: AnimeSearchFilter): AnimeServiceResult<List<AnimeItem>> =
        aniListService.searchAnime(filter)

    suspend fun getAnimeDetails(
        anilistId: Int,
        forceRefresh: Boolean = false,
    ): AnimeServiceResult<AnimeItem> = withContext(Dispatchers.IO) {
        val now = clock()
        val cached = metadataCacheDao.getDetail(anilistId)

        if (!forceRefresh && cached != null && cached.expiresAt > now) {
            return@withContext AnimeServiceResult.Success(cached.toDomain(), fromCache = true)
        }

        when (val remote = aniListService.fetchAnimeDetails(anilistId)) {
            is AnimeServiceResult.Success -> {
                metadataCacheDao.upsertDetail(
                    remote.data.toDetailCacheEntity(
                        cachedAt = now,
                        expiresAt = now + metadataTtlMs,
                    ),
                )
                AnimeServiceResult.Success(remote.data, fromCache = false)
            }

            is AnimeServiceResult.Failure -> {
                if (cached != null) {
                    val retryAfter = if (remote.reason == AnimeErrorReason.RATE_LIMITED) {
                        remote.retryAfterSeconds ?: 60
                    } else {
                        null
                    }
                    AnimeServiceResult.Success(
                        data = cached.toDomain(),
                        fromCache = true,
                        rateLimitedRetryAfterSeconds = retryAfter,
                    )
                } else {
                    remote
                }
            }
        }
    }

    suspend fun getOfficialTrailerYoutubeId(anilistId: Int): String? = withContext(Dispatchers.IO) {
        if (anilistId <= 0) return@withContext null
        when (val remote = aniListService.fetchAnimeDetails(anilistId)) {
            is AnimeServiceResult.Success -> remote.data.trailerYoutubeId
            is AnimeServiceResult.Failure -> null
        }
    }

    suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
        malId: Int? = null,
        title: String? = null,
    ): AnimeServiceResult<List<AnimeEpisode>> {
        val primary = streamCoordinator.getEpisodes(anilistId = anilistId, audioTrack = audioTrack)
        if (primary is AnimeServiceResult.Success && primary.data.isNotEmpty()) {
            return primary
        }
        val hydrator = deepMetadataHydrator ?: return primary
        val hydrated = hydrator.hydrateAnimeEpisodes(
            anilistId = anilistId,
            malId = malId,
            title = title,
        )
        return if (hydrated.isNotEmpty()) {
            AnimeServiceResult.Success(hydrated, fromCache = false)
        } else {
            primary
        }
    }

    suspend fun getAnimeThemePreviews(anilistId: Int): List<AnimeThemePreview> =
        deepMetadataHydrator?.fetchAnimeThemePreviews(anilistId).orEmpty()

    suspend fun getServerStatuses(
        activeProviderId: String? = null,
    ): List<com.example.data.remote.provider.ServerStatusItem> =
        streamCoordinator.getServerStatuses(activeProviderId = activeProviderId)

    fun resetServerCircuit(providerId: String) {
        streamCoordinator.resetServerCircuit(providerId)
    }

    suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
        forceRefresh: Boolean = false,
        preferredProviderId: String? = null,
        excludeProviderIds: Set<String> = emptySet(),
    ): AnimeServiceResult<AnimeResolvedStream> =
        streamCoordinator.getEpisodeStream(
            anilistId = anilistId,
            episodeNumber = episodeNumber,
            episodeId = episodeId,
            audioTrack = audioTrack,
            forceRefresh = forceRefresh,
            preferredProviderId = preferredProviderId,
            excludeProviderIds = excludeProviderIds,
        )

    suspend fun recoverStreamAfterHttpError(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack,
        failedProviderId: String,
        wasFromCache: Boolean,
        alreadyRetriedSameProvider: Boolean,
    ): AnimeServiceResult<AnimeResolvedStream> =
        streamCoordinator.recoverAfterPlaybackHttpError(
            anilistId = anilistId,
            episodeNumber = episodeNumber,
            episodeId = episodeId,
            audioTrack = audioTrack,
            failedProviderId = failedProviderId,
            wasFromCache = wasFromCache,
            alreadyRetriedSameProvider = alreadyRetriedSameProvider,
        )

    suspend fun testProviderConnection(
        providerId: String,
        overrideBaseUrl: String? = null,
    ): ProviderHealthResult =
        streamCoordinator.testProviderConnection(
            providerId = providerId,
            overrideBaseUrl = overrideBaseUrl,
        )

    // --- User Anime Collection ---

    fun observeCollection(): Flow<List<AnimeCollectionEntry>> =
        collectionDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    fun observeCollectionByStatus(status: AnimeCollectionStatus): Flow<List<AnimeCollectionEntry>> =
        collectionDao.observeByStatus(status.name).map { rows -> rows.map { it.toDomain() } }

    fun observeCollectionEntry(anilistId: Int): Flow<AnimeCollectionEntry?> =
        collectionDao.observeEntry(anilistId).map { it?.toDomain() }

    /**
     * Emits recently watched anime episodes for surfacing in the main Home "Continue Watching" row.
     */
    fun observeRecentlyWatchedAnime(): Flow<List<AnimeCollectionEntry>> =
        collectionDao.observeAll().map { rows ->
            rows.map { it.toDomain() }
                .filter { entry ->
                    entry.lastWatchedEpisodeNumber > 0 &&
                        !entry.lastWatchedEpisodeId.isNullOrBlank() &&
                        entry.status != AnimeCollectionStatus.DROPPED
                }
        }

    suspend fun saveToCollection(
        item: AnimeItem,
        status: AnimeCollectionStatus,
    ) = withContext(Dispatchers.IO) {
        val existing = collectionDao.getEntry(item.anilistId)
        val now = clock()
        collectionDao.upsert(
            AnimeCollectionEntity(
                anilistId = item.anilistId,
                title = item.title,
                coverImageUrl = item.coverImageUrl,
                bannerImageUrl = item.bannerImageUrl,
                totalEpisodes = item.episodeCount,
                status = status.name,
                lastWatchedEpisodeNumber = existing?.lastWatchedEpisodeNumber ?: 0,
                lastWatchedEpisodeId = existing?.lastWatchedEpisodeId,
                lastPositionMs = existing?.lastPositionMs ?: 0L,
                updatedAt = now,
            ),
        )
    }

    /**
     * Increments the user's watched episode counter by +1 and saves it in Room.
     * Automatically sets Watching, and promotes to Completed once the final episode is reached.
     */
    suspend fun incrementEpisodeWatched(
        item: AnimeItem,
    ): AnimeCollectionEntry = withContext(Dispatchers.IO) {
        val existing = collectionDao.getEntry(item.anilistId)
        val now = clock()
        val totalEpisodes = item.episodeCount ?: existing?.totalEpisodes
        val rawNext = (existing?.lastWatchedEpisodeNumber ?: 0) + 1
        val nextEpisode = if (totalEpisodes != null && totalEpisodes > 0) {
            rawNext.coerceAtMost(totalEpisodes)
        } else {
            rawNext
        }
        val nextStatus = if (totalEpisodes != null && totalEpisodes > 0 && nextEpisode >= totalEpisodes) {
            AnimeCollectionStatus.COMPLETED
        } else {
            AnimeCollectionStatus.WATCHING
        }
        val entity = AnimeCollectionEntity(
            anilistId = item.anilistId,
            title = item.title,
            coverImageUrl = item.coverImageUrl ?: existing?.coverImageUrl,
            bannerImageUrl = item.bannerImageUrl ?: existing?.bannerImageUrl,
            totalEpisodes = totalEpisodes,
            status = nextStatus.name,
            lastWatchedEpisodeNumber = nextEpisode,
            lastWatchedEpisodeId = existing?.lastWatchedEpisodeId,
            lastPositionMs = existing?.lastPositionMs ?: 0L,
            updatedAt = now,
        )
        collectionDao.upsert(entity)
        entity.toDomain()
    }

    /**
     * Records episode resume progress.
     * - Automatically sets collection status to WATCHING when playback starts.
     * - Automatically promotes status to COMPLETED once >= 90% of the final episode is watched.
     */
    suspend fun recordEpisodeProgress(
        item: AnimeItem,
        episodeNumber: Int,
        episodeId: String,
        positionMs: Long,
        durationMs: Long = 0L,
    ) = withContext(Dispatchers.IO) {
        val existing = collectionDao.getEntry(item.anilistId)
        val now = clock()
        val totalEpisodes = item.episodeCount ?: existing?.totalEpisodes
        val isFinalEpisode = totalEpisodes != null && totalEpisodes > 0 && episodeNumber >= totalEpisodes
        val reachedCompletion = isFinalEpisode &&
            durationMs > 0L &&
            positionMs >= (durationMs * COMPLETION_THRESHOLD_RATIO).toLong()

        val autoStatus = when {
            reachedCompletion -> AnimeCollectionStatus.COMPLETED.name
            existing?.status == AnimeCollectionStatus.COMPLETED.name && isFinalEpisode -> {
                AnimeCollectionStatus.COMPLETED.name
            }
            else -> AnimeCollectionStatus.WATCHING.name
        }

        collectionDao.upsert(
            AnimeCollectionEntity(
                anilistId = item.anilistId,
                title = item.title,
                coverImageUrl = item.coverImageUrl ?: existing?.coverImageUrl,
                bannerImageUrl = item.bannerImageUrl ?: existing?.bannerImageUrl,
                totalEpisodes = totalEpisodes,
                status = autoStatus,
                lastWatchedEpisodeNumber = episodeNumber.coerceAtLeast(1),
                lastWatchedEpisodeId = episodeId,
                lastPositionMs = positionMs.coerceAtLeast(0L),
                updatedAt = now,
            ),
        )
    }

    suspend fun removeFromCollection(anilistId: Int) = withContext(Dispatchers.IO) {
        collectionDao.delete(anilistId)
    }

    suspend fun clearCaches() = withContext(Dispatchers.IO) {
        metadataCacheDao.clearAllFeeds()
        metadataCacheDao.clearAllDetails()
        streamCoordinator.clearStreamCache()
    }

    private fun AnimeItem.toFeedCacheEntity(
        section: String,
        sortOrder: Int,
        cachedAt: Long,
        expiresAt: Long,
    ): AnimeFeedCacheEntity = AnimeFeedCacheEntity(
        section = section,
        anilistId = anilistId,
        title = title,
        nativeTitle = nativeTitle,
        coverImageUrl = coverImageUrl,
        bannerImageUrl = bannerImageUrl,
        synopsis = synopsis,
        genresCsv = genres.joinToString("|"),
        tagsCsv = tags.joinToString("|"),
        averageScore = averageScore,
        episodeCount = episodeCount,
        status = status?.apiValue,
        seasonYear = seasonYear,
        format = format,
        sortOrder = sortOrder,
        cachedAt = cachedAt,
        expiresAt = expiresAt,
    )

    private fun AnimeItem.toDetailCacheEntity(
        cachedAt: Long,
        expiresAt: Long,
    ): AnimeDetailCacheEntity = AnimeDetailCacheEntity(
        anilistId = anilistId,
        title = title,
        nativeTitle = nativeTitle,
        coverImageUrl = coverImageUrl,
        bannerImageUrl = bannerImageUrl,
        synopsis = synopsis,
        genresCsv = genres.joinToString("|"),
        tagsCsv = tags.joinToString("|"),
        averageScore = averageScore,
        episodeCount = episodeCount,
        status = status?.apiValue,
        seasonYear = seasonYear,
        format = format,
        cachedAt = cachedAt,
        expiresAt = expiresAt,
        studio = studio,
        trailerYoutubeId = trailerYoutubeId,
        trailerSite = trailerSite,
        streamingLinksJson = AnimeDetailCacheEntity.encodeStreamingLinks(streamingLinks),
    )

    companion object {
        // Long 6-hour TTL for AniList metadata to avoid rate limits and enable instant loads
        const val DEFAULT_METADATA_TTL_MS: Long = 6L * 60L * 60L * 1000L
        const val COMPLETION_THRESHOLD_RATIO: Double = 0.90
    }
}
