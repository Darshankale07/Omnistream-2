package com.example.anime.data.repository

import com.example.anime.data.local.dao.AnimeCollectionDao
import com.example.anime.data.local.dao.AnimeMetadataCacheDao
import com.example.anime.data.local.entity.AnimeCollectionEntity
import com.example.anime.data.local.entity.AnimeDetailCacheEntity
import com.example.anime.data.local.entity.AnimeFeedCacheEntity
import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.domain.model.AnimeAudioTrack
import com.example.anime.domain.model.AnimeAudioVariant
import com.example.anime.domain.model.AnimeCollectionEntry
import com.example.anime.domain.model.AnimeCollectionStatus
import com.example.anime.domain.model.AnimeEpisode
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeResolvedStream
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeSeasonLink
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStreamQualitySource
import com.example.anime.domain.model.AnimeSubtitleTrack
import com.example.anime.domain.model.AnimeVerifiedBackupStream
import java.util.concurrent.ConcurrentHashMap
import com.example.data.local.dao.EpisodeProgressDao
import com.example.data.local.dao.PlaybackHistoryDao
import com.example.data.local.entity.EpisodeProgressEntity
import com.example.data.local.entity.PlaybackHistoryEntity
import com.example.data.remote.provider.StreamOrchestrator
import com.example.data.repository.AnimeThemePreview
import com.example.data.repository.DeepMetadataHydrator
import com.example.data.repository.HydratedAnimeSeasons
import com.example.domain.model.AudioLanguagePreference
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.PlaybackErrorReason
import com.example.domain.model.PlaybackProgressCtaHelper
import com.example.domain.model.PlaybackResolutionResult
import com.example.domain.model.TvEpisodeProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Single entry point for Anime discovery, detail metadata, episode/HLS resolution, and User Collection.
 * - Long TTL (6h) for AniList metadata to respect rate limits and keep load times instant.
 * - Fresh stream URLs resolved on demand by unified [StreamOrchestrator] (never persisted to disk).
 */
class AnimeRepository(
    private val aniListService: AniListService,
    private val streamOrchestrator: StreamOrchestrator,
    private val metadataCacheDao: AnimeMetadataCacheDao,
    private val collectionDao: AnimeCollectionDao,
    private val deepMetadataHydrator: DeepMetadataHydrator? = null,
    private val playbackHistoryDao: PlaybackHistoryDao? = null,
    private val episodeProgressDao: EpisodeProgressDao? = null,
    private val metadataTtlMs: Long = DEFAULT_METADATA_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private data class CachedDetailExtras(
        val airedEpisodeCount: Int?,
        val relatedSeasons: List<AnimeSeasonLink>,
        val recommendations: List<AnimeItem> = emptyList(),
        val ageRating: String? = null,
        val durationMinutes: Int? = null,
    )

    private val detailExtrasCache = ConcurrentHashMap<Int, CachedDetailExtras>()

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
        val cachedExtras = detailExtrasCache[anilistId]

        if (!forceRefresh && cached != null && cached.expiresAt > now && cachedExtras != null) {
            val restored = cached.toDomain().copy(
                airedEpisodeCount = cachedExtras.airedEpisodeCount ?: cached.episodeCount,
                relatedSeasons = cachedExtras.relatedSeasons,
                recommendations = cachedExtras.recommendations,
                ageRating = cachedExtras.ageRating,
                durationMinutes = cachedExtras.durationMinutes,
            )
            return@withContext AnimeServiceResult.Success(restored, fromCache = true)
        }

        when (val remote = aniListService.fetchAnimeDetails(anilistId)) {
            is AnimeServiceResult.Success -> {
                detailExtrasCache[anilistId] = CachedDetailExtras(
                    airedEpisodeCount = remote.data.airedEpisodeCount,
                    relatedSeasons = remote.data.relatedSeasons,
                    recommendations = remote.data.recommendations,
                    ageRating = remote.data.ageRating,
                    durationMinutes = remote.data.durationMinutes,
                )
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
                    val restored = cached.toDomain().copy(
                        airedEpisodeCount = cachedExtras?.airedEpisodeCount ?: cached.episodeCount,
                        relatedSeasons = cachedExtras?.relatedSeasons.orEmpty(),
                        recommendations = cachedExtras?.recommendations.orEmpty(),
                        ageRating = cachedExtras?.ageRating,
                        durationMinutes = cachedExtras?.durationMinutes,
                    )
                    AnimeServiceResult.Success(
                        data = restored,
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

    suspend fun getAnimeSeasons(item: AnimeItem): HydratedAnimeSeasons? =
        deepMetadataHydrator?.hydrateAnimeSeasons(
            anilistId = item.anilistId,
            malId = item.malId,
            title = item.title,
        )

    suspend fun getAnimeSeasonEpisodes(
        tmdbId: Long?,
        imdbId: String?,
        anilistId: Int,
        seasonNumber: Int,
    ): List<AnimeEpisode> =
        deepMetadataHydrator?.hydrateAnimeSeasonEpisodes(
            tmdbId = tmdbId,
            imdbId = imdbId,
            anilistId = anilistId,
            seasonNumber = seasonNumber,
        ).orEmpty()

    suspend fun getEpisodes(
        anilistId: Int,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
        malId: Int? = null,
        title: String? = null,
    ): AnimeServiceResult<List<AnimeEpisode>> = withContext(Dispatchers.IO) {
        if (anilistId <= 0) {
            return@withContext AnimeServiceResult.Failure(AnimeErrorReason.NOT_FOUND)
        }
        val cachedDetail = runCatching { metadataCacheDao.getDetail(anilistId) }.getOrNull()
        val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
            ?: malId?.let { AnimeIdMappingRepository.findByMalId(it) }
        val resolvedMalId = malId?.takeIf { it > 0 } ?: mapping?.malId?.takeIf { it > 0 }
        val resolvedTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: cachedDetail?.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: mapping?.canonicalTitle
        val resolvedKnownCount = cachedDetail?.episodeCount?.takeIf { it > 0 }
            ?: detailExtrasCache[anilistId]?.airedEpisodeCount?.takeIf { it > 0 }
            ?: mapping?.knownEpisodeCount?.takeIf { it > 0 }

        val hydrator = deepMetadataHydrator
        if (hydrator != null) {
            val hydrated = hydrator.hydrateAnimeEpisodes(
                anilistId = anilistId,
                malId = resolvedMalId,
                title = resolvedTitle,
                knownEpisodeCount = resolvedKnownCount,
            )
            if (hydrated.isNotEmpty()) {
                return@withContext AnimeServiceResult.Success(hydrated, fromCache = false)
            }
        } else if (resolvedKnownCount != null && resolvedKnownCount > 0) {
            val fallbackEpisodes = (1..resolvedKnownCount).map { ep ->
                AnimeEpisode(
                    episodeId = "$anilistId:1:$ep",
                    number = ep,
                    title = "Episode $ep",
                )
            }
            return@withContext AnimeServiceResult.Success(fallbackEpisodes, fromCache = false)
        }

        val reason = if (!streamOrchestrator.hasConfiguredProvider()) {
            AnimeErrorReason.PROVIDER_NOT_CONFIGURED
        } else {
            AnimeErrorReason.NOT_FOUND
        }
        AnimeServiceResult.Failure(reason)
    }

    suspend fun getAnimeThemePreviews(anilistId: Int): List<AnimeThemePreview> =
        deepMetadataHydrator?.fetchAnimeThemePreviews(anilistId).orEmpty()

    suspend fun getServerStatuses(
        activeProviderId: String? = null,
    ): List<com.example.data.remote.provider.ServerStatusItem> =
        streamOrchestrator.getServerStatuses(activeProviderId = activeProviderId)

    fun resetServerCircuit(providerId: String) {
        streamOrchestrator.resetCircuit(providerId)
    }

    suspend fun getEpisodeStream(
        anilistId: Int,
        episodeNumber: Int,
        episodeId: String,
        audioTrack: AnimeAudioTrack = AnimeAudioTrack.SUB,
        forceRefresh: Boolean = false,
        preferredProviderId: String? = null,
        excludeProviderIds: Set<String> = emptySet(),
    ): AnimeServiceResult<AnimeResolvedStream> = withContext(Dispatchers.IO) {
        if (anilistId <= 0 || episodeNumber <= 0) {
            return@withContext AnimeServiceResult.Failure(AnimeErrorReason.NOT_FOUND)
        }
        val cachedDetail = runCatching { metadataCacheDao.getDetail(anilistId) }.getOrNull()
        val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
        val resolvedTitle = cachedDetail?.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: mapping?.canonicalTitle
        val preferredAudio = when (audioTrack) {
            AnimeAudioTrack.HINDI -> AudioLanguagePreference.HINDI
            AnimeAudioTrack.DUB -> AudioLanguagePreference.ENGLISH
            AnimeAudioTrack.SUB -> AudioLanguagePreference.JAPANESE
        }

        when (
            val res = streamOrchestrator.resolveStream(
                source = MediaSource.ANIME,
                exactId = anilistId.toString(),
                seasonNumber = null,
                episodeNumber = episodeNumber,
                preferredAudioLanguage = preferredAudio,
                preferredProviderId = preferredProviderId,
                excludeProviderIds = excludeProviderIds,
                forceRefresh = forceRefresh,
                title = resolvedTitle,
                episodeId = episodeId,
                imdbId = mapping?.imdbId,
                tmdbId = mapping?.tmdbId?.toString(),
                anilistId = anilistId,
                malId = mapping?.malId?.takeIf { it > 0 },
                kitsuId = mapping?.kitsuId,
            )
        ) {
            is PlaybackResolutionResult.Success -> {
                val pb = res.playback
                val sources = pb.availableQualities.map { q ->
                    AnimeStreamQualitySource(
                        url = q.streamUrl,
                        quality = q.label,
                        isM3u8 = q.mimeType.contains("mpegurl", ignoreCase = true) ||
                            q.streamUrl.contains(".m3u8", ignoreCase = true),
                    )
                }.ifEmpty {
                    listOf(
                        AnimeStreamQualitySource(
                            url = pb.streamUrl,
                            quality = "Auto",
                            isM3u8 = pb.mimeType.contains("mpegurl", ignoreCase = true) ||
                                pb.streamUrl.contains(".m3u8", ignoreCase = true),
                        ),
                    )
                }
                val subtitles = pb.externalSubtitles.map { sub ->
                    AnimeSubtitleTrack(
                        url = sub.url,
                        lang = sub.language ?: "en",
                        label = sub.label,
                        mimeType = sub.mimeType,
                    )
                }
                val resolved = AnimeResolvedStream(
                    anilistId = anilistId,
                    episodeNumber = episodeNumber,
                    episodeId = episodeId.ifBlank { "${pb.providerId ?: "stream"}:$anilistId:$episodeNumber" },
                    audioTrack = audioTrack,
                    providerId = pb.providerId ?: "stream_orchestrator",
                    primaryUrl = pb.streamUrl,
                    sources = sources,
                    headers = pb.headers,
                    subtitles = subtitles,
                    requestHeaders = pb.effectiveHeadersMap(),
                    availableServers = pb.availableServers,
                    availableAudioVariants = pb.availableAudioVariants.map { v ->
                        val mappedTrack = when (AudioLanguagePreference.fromCodeOrDefault(v.languageCode)) {
                            AudioLanguagePreference.HINDI -> AnimeAudioTrack.HINDI
                            AudioLanguagePreference.ENGLISH -> AnimeAudioTrack.DUB
                            AudioLanguagePreference.JAPANESE -> AnimeAudioTrack.SUB
                            else -> if (
                                v.label.contains("Hindi", ignoreCase = true) ||
                                v.languageCode.equals("hin", ignoreCase = true)
                            ) {
                                AnimeAudioTrack.HINDI
                            } else if (v.label.contains("dub", ignoreCase = true)) {
                                AnimeAudioTrack.DUB
                            } else {
                                AnimeAudioTrack.SUB
                            }
                        }
                        AnimeAudioVariant(
                            id = v.id,
                            label = v.label,
                            languageCode = v.languageCode,
                            audioTrack = mappedTrack,
                            streamUrl = v.streamUrl,
                            headers = v.headers,
                            requestHeaders = v.effectiveHeadersMap(),
                        )
                    },
                    standaloneAudioUrl = pb.standaloneAudioUrl,
                    audioLanguages = pb.audioLanguages,
                    verifiedBackups = pb.verifiedBackups.map { b ->
                        AnimeVerifiedBackupStream(
                            streamUrl = b.streamUrl,
                            providerId = b.providerId ?: pb.providerId ?: "stream_orchestrator",
                            quality = b.label,
                            isM3u8 = b.mimeType.contains("mpegurl", ignoreCase = true) ||
                                b.streamUrl.contains(".m3u8", ignoreCase = true),
                            headers = b.headers,
                            subtitles = b.subtitles.map { sub ->
                                AnimeSubtitleTrack(
                                    url = sub.url,
                                    lang = sub.language ?: "en",
                                    label = sub.label,
                                    mimeType = sub.mimeType,
                                )
                            },
                            latencyMs = b.latencyMs,
                            standaloneAudioUrl = b.standaloneAudioUrl,
                            standaloneAudioLanguage = b.standaloneAudioLanguage,
                            audioLanguages = b.audioLanguages,
                        )
                    },
                )
                AnimeServiceResult.Success(resolved, fromCache = false)
            }

            is PlaybackResolutionResult.Failure -> {
                val mappedReason = when (res.reason) {
                    PlaybackErrorReason.ANTI_BOT_OR_BLOCKED -> AnimeErrorReason.RATE_LIMITED
                    PlaybackErrorReason.NETWORK_ERROR -> AnimeErrorReason.NETWORK_ERROR
                    PlaybackErrorReason.PROVIDER_UNCONFIGURED -> AnimeErrorReason.PROVIDER_NOT_CONFIGURED
                    PlaybackErrorReason.ID_MISMATCH -> AnimeErrorReason.NOT_FOUND
                    else -> AnimeErrorReason.NO_PLAYABLE_STREAM
                }
                AnimeServiceResult.Failure(mappedReason)
            }
        }
    }

    fun recordPlaybackFailure(providerId: String?, httpStatus: Int? = null) {
        streamOrchestrator.recordPlaybackFailure(providerId = providerId, httpStatus = httpStatus)
    }

    // --- User Anime Collection ---

    fun observeCollection(): Flow<List<AnimeCollectionEntry>> =
        collectionDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    fun observeCollectionByStatus(status: AnimeCollectionStatus): Flow<List<AnimeCollectionEntry>> =
        collectionDao.observeByStatus(status.name).map { rows -> rows.map { it.toDomain() } }

    fun observeCollectionEntry(anilistId: Int): Flow<AnimeCollectionEntry?> =
        collectionDao.observeEntry(anilistId).map { it?.toDomain() }

    fun observeIsInWatchlist(anilistId: Int): Flow<Boolean> =
        collectionDao.observeEntry(anilistId).map { it != null }

    fun observeEpisodeProgress(anilistId: Int): Flow<Map<Int, TvEpisodeProgress>> {
        val mediaKey = MediaItem.buildMediaKey(MediaSource.ANIME, anilistId.toString())
        return episodeProgressDao?.observeForShow(mediaKey)?.map { list ->
            list.associate { it.episodeNumber to it.toDomain() }
        } ?: flowOf(emptyMap())
    }

    suspend fun getEpisodeResumePositionMs(
        anilistId: Int,
        episodeNumber: Int,
    ): Long = withContext(Dispatchers.IO) {
        val mediaKey = MediaItem.buildMediaKey(MediaSource.ANIME, anilistId.toString())
        val epKey = TvEpisodeProgress.buildEpisodeKey(mediaKey, 1, episodeNumber.coerceAtLeast(1))
        val ep = episodeProgressDao?.getEpisode(epKey)
        if (ep == null || ep.watched) 0L else ep.positionMs
    }

    /**
     * Emits recently watched anime episodes for surfacing in the main Home "Continue Watching" row.
     * Strictly driven by playback_history (never anime_collection / My List).
     */
    fun observeRecentlyWatchedAnime(): Flow<List<AnimeCollectionEntry>> {
        val dao = playbackHistoryDao ?: return flowOf(emptyList())
        return dao.observeContinueWatchingBySource(MediaSource.ANIME.name).map { rows ->
            rows.mapNotNull { row ->
                val anilistId = row.exactId.toIntOrNull() ?: return@mapNotNull null
                val epNum = (row.episodeNumber ?: 1).coerceAtLeast(1)
                AnimeCollectionEntry(
                    anilistId = anilistId,
                    title = row.title,
                    coverImageUrl = row.posterUrl,
                    bannerImageUrl = row.backdropUrl,
                    totalEpisodes = row.totalEpisodes,
                    status = AnimeCollectionStatus.WATCHING,
                    lastWatchedEpisodeNumber = epNum,
                    lastWatchedEpisodeId = row.episodeId,
                    lastPositionMs = row.positionMs,
                    updatedAt = row.lastWatchedAt,
                )
            }
        }
    }

    /**
     * Explicitly adds or removes an anime from the user's My List (`anime_collection`).
     * Playback never calls this method.
     */
    suspend fun toggleWatchlist(item: AnimeItem): Boolean = withContext(Dispatchers.IO) {
        val existing = collectionDao.getEntry(item.anilistId)
        if (existing != null) {
            collectionDao.delete(item.anilistId)
            false
        } else {
            saveToCollection(item, AnimeCollectionStatus.PLAN_TO_WATCH)
            true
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
     * Automatically records anime episode playback progress into `episode_progress` and `playback_history` ONLY.
     * - NEVER writes to `anime_collection` (My List / Watchlist).
     * - Automatically marks an episode watched once playback reaches >= 85% (or `markCompleted = true`).
     * - Auto-advances Continue Watching to Episode N+1 unless the final episode was completed.
     */
    suspend fun recordEpisodeProgress(
        item: AnimeItem,
        episodeNumber: Int,
        episodeId: String,
        positionMs: Long,
        durationMs: Long = 0L,
        episodeTitle: String = "",
        markCompleted: Boolean = false,
        nextEpisodeId: String? = null,
    ) = withContext(Dispatchers.IO) {
        val now = clock()
        val safeEp = episodeNumber.coerceAtLeast(1)
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)
        val totalEpisodes = item.episodeCount?.takeIf { it > 0 }
        val isFinalEpisode = totalEpisodes != null && safeEp >= totalEpisodes
        val reachedCompletion = markCompleted || PlaybackProgressCtaHelper.isCompleted(safePos, safeDur)
        val completedWholeShow = reachedCompletion && isFinalEpisode
        val mediaKey = MediaItem.buildMediaKey(MediaSource.ANIME, item.anilistId.toString())

        episodeProgressDao?.let { epDao ->
            val epKey = TvEpisodeProgress.buildEpisodeKey(mediaKey, 1, safeEp)
            val existingEp = epDao.getEpisode(epKey)
            val watched = reachedCompletion || (existingEp?.watched == true && safePos == 0L)
            epDao.upsert(
                EpisodeProgressEntity(
                    episodeKey = epKey,
                    mediaKey = mediaKey,
                    seasonNumber = 1,
                    episodeNumber = safeEp,
                    episodeTitle = episodeTitle.ifBlank { "Episode $safeEp" },
                    positionMs = if (reachedCompletion) 0L else safePos,
                    durationMs = safeDur,
                    watched = watched,
                    updatedAt = now,
                ),
            )
        }

        val nextEpNum = if (reachedCompletion && !isFinalEpisode) safeEp + 1 else safeEp
        val historyEpId = if (reachedCompletion && !isFinalEpisode) {
            nextEpisodeId ?: episodeId.takeIf { it.isNotBlank() }
        } else {
            episodeId.takeIf { it.isNotBlank() }
        }

        playbackHistoryDao?.upsert(
            PlaybackHistoryEntity(
                mediaKey = mediaKey,
                exactId = item.anilistId.toString(),
                source = MediaSource.ANIME.name,
                title = item.title,
                subtitle = "Ep $nextEpNum",
                posterUrl = item.coverImageUrl,
                backdropUrl = item.bannerImageUrl ?: item.coverImageUrl,
                positionMs = if (reachedCompletion) 0L else safePos,
                durationMs = if (reachedCompletion && !isFinalEpisode) 0L else safeDur,
                isLive = false,
                completed = completedWholeShow,
                lastWatchedAt = now,
                seasonNumber = 1,
                episodeNumber = nextEpNum,
                episodeId = historyEpId,
                totalEpisodes = totalEpisodes,
            ),
        )
    }

    suspend fun removeFromContinueWatching(anilistId: Int) = withContext(Dispatchers.IO) {
        val mediaKey = MediaItem.buildMediaKey(MediaSource.ANIME, anilistId.toString())
        playbackHistoryDao?.delete(mediaKey)
    }

    suspend fun removeFromCollection(anilistId: Int) = withContext(Dispatchers.IO) {
        collectionDao.delete(anilistId)
    }

    suspend fun clearCaches() = withContext(Dispatchers.IO) {
        metadataCacheDao.clearAllFeeds()
        metadataCacheDao.clearAllDetails()
        streamOrchestrator.clearInMemoryHealthState()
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
        const val COMPLETION_THRESHOLD_RATIO: Double = PlaybackProgressCtaHelper.COMPLETION_THRESHOLD_RATIO
    }
}
