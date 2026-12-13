package com.example.data.repository

import com.example.core.AppLogger
import com.example.core.DurationUtils
import com.example.core.FriendlyError
import com.example.core.SecureSettingsStore
import com.example.core.UrlSecurity
import com.example.data.local.dao.CatalogCacheDao
import com.example.data.local.dao.NetworkResponseCacheDao
import com.example.data.local.entity.CachedCatalogEntity
import com.squareup.moshi.Moshi
import com.example.data.remote.MissingTmdbKeyException
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.IptvApi
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.api.TvMazeApi
import com.example.data.remote.dto.TmdbContentRatingsResponseDto
import com.example.data.remote.dto.TmdbEpisodeDto
import com.example.data.remote.dto.TmdbImageAssetDto
import com.example.data.remote.dto.TmdbMediaDto
import com.example.data.remote.dto.TmdbRegionProvidersDto
import com.example.data.remote.dto.TmdbReleaseDatesResponseDto
import com.example.data.remote.dto.TvMazeEpisodeDto
import com.example.data.remote.dto.TvMazeShowDto
import com.example.domain.model.CastMember
import com.example.domain.model.FranchiseCollection
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.HomeSection
import com.example.domain.model.IptvLanguageFilter
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaDetails
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.MultiSourceRatings
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvSeasonSummary
import com.example.domain.model.WatchProvider
import com.example.domain.model.WatchProviderCategory
import com.example.domain.model.WatchProvidersInfo
import com.example.domain.resolver.PlaybackResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.net.URLEncoder
import java.util.Locale

sealed interface RepoResult<out T> {
    data class Success<T>(val data: T) : RepoResult<T>
    data object MissingTmdbKey : RepoResult<Nothing>
    data class Error(val error: FriendlyError) : RepoResult<Nothing>
}

enum class SearchCategory {
    MOVIES,
    TV,
    FREE,
}

class CatalogRepository(
    private val tmdbApi: TmdbApi,
    private val archiveApi: ArchiveApi,
    private val iptvApi: IptvApi,
    private val catalogCacheDao: CatalogCacheDao,
    private val playbackResolver: PlaybackResolver,
    private val tvMazeApi: TvMazeApi? = null,
    private val watchRegionProvider: suspend () -> String = { SecureSettingsStore.DEFAULT_WATCH_REGION },
    private val mediaRatingsRepository: MediaRatingsRepository? = null,
    private val airingScheduleRepository: AiringScheduleRepository? = null,
    private val cinemetaRepository: CinemetaRepository? = null,
    private val imdbSuggestionRepository: ImdbSuggestionRepository? = null,
    private val deepMetadataHydrator: DeepMetadataHydrator? = null,
    private val networkResponseCacheDao: NetworkResponseCacheDao? = null,
    private val moshi: Moshi? = null,
    private val isTmdbConfigured: suspend () -> Boolean = { true },
) {
    fun observeHomeSection(section: HomeSection): Flow<List<MediaItem>> =
        observeCachedSectionKey(section.name)

    fun observeCachedSectionKey(sectionKey: String): Flow<List<MediaItem>> =
        catalogCacheDao.observeSection(sectionKey).map { entities ->
            entities.mapNotNull { it.toDomainOrNull() }
        }

    suspend fun cacheSectionByKey(sectionKey: String, items: List<MediaItem>) =
        withContext(Dispatchers.IO) {
            if (items.isEmpty()) return@withContext
            val now = System.currentTimeMillis()
            val entities = items.mapIndexed { index, item ->
                CachedCatalogEntity(
                    section = sectionKey,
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
                    sortOrder = index,
                    cachedAt = now,
                )
            }
            catalogCacheDao.replaceSection(sectionKey, entities)
        }

    fun observeCachedItemCount(): Flow<Int> = catalogCacheDao.observeCount()

    suspend fun getCachedItem(source: MediaSource, exactId: String): MediaItem? =
        withContext(Dispatchers.IO) {
            val key = MediaItem.buildMediaKey(source, exactId)
            catalogCacheDao.findByMediaKey(key)?.toDomainOrNull()
        }

    suspend fun refreshHomeSection(section: HomeSection): RepoResult<List<MediaItem>> =
        withContext(Dispatchers.IO) {
            try {
                val items = when (section) {
                    HomeSection.TRENDING -> fetchTrendingWithTvMazeFallback()
                    HomeSection.POPULAR -> fetchPopularMovies()
                    HomeSection.IMDB_TOP_CHARTS -> fetchImdbTopChartsWithTmdbFallback()
                    HomeSection.FREE_TO_WATCH -> fetchArchiveFreeMovies()
                    HomeSection.LIVE_TV -> fetchIptvLiveChannels()
                }
                cacheSection(section, items)
                RepoResult.Success(items)
            } catch (_: MissingTmdbKeyException) {
                RepoResult.MissingTmdbKey
            } catch (e: HttpException) {
                AppLogger.w("CatalogRepository", "HTTP ${e.code()} refreshing $section")
                val friendly = if (e.code() == 401 || e.code() == 403) {
                    FriendlyError.TMDB_KEY_INVALID
                } else {
                    FriendlyError.NETWORK
                }
                RepoResult.Error(friendly)
            } catch (e: Exception) {
                AppLogger.w("CatalogRepository", "Error refreshing $section", e)
                RepoResult.Error(FriendlyError.NETWORK)
            }
        }

    suspend fun refreshLiveTvChannels(
        languageFilter: IptvLanguageFilter = IptvLanguageFilter.ALL,
    ): RepoResult<List<MediaItem>> = withContext(Dispatchers.IO) {
        val cacheKey = "live_tv:${languageFilter.name}"
        try {
            val items = fetchIptvLiveChannels(languageFilter)
            if (languageFilter == IptvLanguageFilter.ALL) {
                cacheSection(HomeSection.LIVE_TV, items)
            }
            CatalogRoomCacheCodec.saveMediaList(networkResponseCacheDao, cacheKey, "LIVE_TV", items)
            RepoResult.Success(items)
        } catch (e: Exception) {
            AppLogger.w("CatalogRepository", "Error refreshing Live TV ($languageFilter)", e)
            val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
            if (!cached.isNullOrEmpty()) {
                RepoResult.Success(cached)
            } else {
                RepoResult.Error(FriendlyError.NETWORK)
            }
        }
    }

    suspend fun discoverByFilters(
        category: SearchCategory,
        language: LanguageFilterOption = LanguageFilterOption.ALL,
        genre: GenreFilterOption = GenreFilterOption.ALL,
    ): RepoResult<List<MediaItem>> = withContext(Dispatchers.IO) {
        val cacheKey = "discover:${category.name}:${language.name}:${genre.name}"
        try {
            val tmdbReady = isTmdbConfigured()
            val items = when (category) {
                SearchCategory.MOVIES -> discoverMoviesKeylessFirst(language, genre, tmdbReady)
                SearchCategory.TV -> discoverTvKeylessFirst(language, genre, tmdbReady)
                SearchCategory.FREE -> fetchArchiveFreeMovies()
            }
            if (items.isNotEmpty()) {
                CatalogRoomCacheCodec.saveMediaList(networkResponseCacheDao, cacheKey, "DISCOVER", items)
                RepoResult.Success(items)
            } else {
                val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
                RepoResult.Success(cached ?: emptyList())
            }
        } catch (_: MissingTmdbKeyException) {
            val fallback = when (category) {
                SearchCategory.MOVIES -> cinemetaRepository?.getTopMovies(24).orEmpty()
                SearchCategory.TV -> cinemetaRepository?.getTopSeries(24).orEmpty().ifEmpty {
                    runCatching { fetchTvMazeFilteredShows(language, genre) }.getOrDefault(emptyList())
                }
                SearchCategory.FREE -> emptyList()
            }
            if (fallback.isNotEmpty()) {
                CatalogRoomCacheCodec.saveMediaList(networkResponseCacheDao, cacheKey, "DISCOVER", fallback)
                RepoResult.Success(fallback)
            } else {
                val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
                if (!cached.isNullOrEmpty()) RepoResult.Success(cached) else RepoResult.MissingTmdbKey
            }
        } catch (e: Exception) {
            AppLogger.w("CatalogRepository", "Error discovering $category ($language, $genre)", e)
            val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
            if (!cached.isNullOrEmpty()) {
                RepoResult.Success(cached)
            } else {
                RepoResult.Error(FriendlyError.NETWORK)
            }
        }
    }

    suspend fun search(
        category: SearchCategory,
        rawQuery: String,
        language: LanguageFilterOption = LanguageFilterOption.ALL,
        genre: GenreFilterOption = GenreFilterOption.ALL,
    ): RepoResult<List<MediaItem>> = withContext(Dispatchers.IO) {
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            return@withContext if (language != LanguageFilterOption.ALL || genre != GenreFilterOption.ALL) {
                discoverByFilters(category, language, genre)
            } else {
                RepoResult.Success(emptyList())
            }
        }

        val cacheKey = "search:${category.name}:${language.name}:${genre.name}:${query.lowercase(Locale.US)}"
        try {
            val items = when (category) {
                SearchCategory.MOVIES -> searchMoviesKeylessFirst(query, language, genre)
                SearchCategory.TV -> searchTvKeylessFirst(query, language, genre)
                SearchCategory.FREE -> searchArchiveMovies(query)
            }
            if (items.isNotEmpty()) {
                CatalogRoomCacheCodec.saveMediaList(networkResponseCacheDao, cacheKey, "SEARCH", items)
                RepoResult.Success(items)
            } else {
                val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
                RepoResult.Success(cached ?: emptyList())
            }
        } catch (_: MissingTmdbKeyException) {
            val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
            if (!cached.isNullOrEmpty()) RepoResult.Success(cached) else RepoResult.MissingTmdbKey
        } catch (e: HttpException) {
            AppLogger.w("CatalogRepository", "HTTP ${e.code()} searching $category")
            val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
            if (!cached.isNullOrEmpty()) {
                RepoResult.Success(cached)
            } else {
                val friendly = if (e.code() == 401 || e.code() == 403) {
                    FriendlyError.TMDB_KEY_INVALID
                } else {
                    FriendlyError.NETWORK
                }
                RepoResult.Error(friendly)
            }
        } catch (e: Exception) {
            AppLogger.w("CatalogRepository", "Error searching $category", e)
            val cached = CatalogRoomCacheCodec.readMediaList(networkResponseCacheDao, cacheKey)
            if (!cached.isNullOrEmpty()) {
                RepoResult.Success(cached)
            } else {
                RepoResult.Error(FriendlyError.NETWORK)
            }
        }
    }

    suspend fun getSeasonEpisodes(
        source: MediaSource,
        exactId: String,
        seasonNumber: Int,
    ): RepoResult<List<TvEpisode>> = withContext(Dispatchers.IO) {
        val safeSeason = seasonNumber.coerceAtLeast(1)
        val cacheKey = "season:${source.name}:$exactId:$safeSeason"
        try {
            val result = when (source) {
                MediaSource.CINEMETA_SERIES -> {
                    val repo = cinemetaRepository
                    val fromCinemeta = repo?.getSeasonEpisodes(exactId, safeSeason).orEmpty()
                    val resolvedEpisodes = if (fromCinemeta.isNotEmpty()) {
                        fromCinemeta
                    } else {
                        deepMetadataHydrator
                            ?.hydrateSeriesSeasons(imdbId = exactId, title = null)
                            ?.episodesBySeason
                            ?.get(safeSeason)
                            .orEmpty()
                    }
                    val ratings = mediaRatingsRepository?.getRatings(MediaSource.CINEMETA_SERIES, tmdbId = null, imdbId = exactId)
                    val enriched = resolvedEpisodes.map { ep ->
                        ep.copy(imdbRating = ep.imdbRating ?: ratings?.ratingForEpisode(ep.seasonNumber, ep.episodeNumber))
                    }
                    RepoResult.Success(enriched)
                }

                MediaSource.TMDB_TV -> {
                    val tvId = exactId.toLongOrNull()
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    val dto = tmdbApi.getTvSeasonDetails(
                        tvId = tvId,
                        seasonNumber = safeSeason,
                        includeAdult = false,
                    )
                    val ratings = mediaRatingsRepository?.getRatings(MediaSource.TMDB_TV, tvId)
                    val episodes = dto.episodes.map { epDto ->
                        val domain = epDto.toDomain()
                        domain.copy(
                            imdbRating = ratings?.ratingForEpisode(
                                domain.seasonNumber,
                                domain.episodeNumber,
                            ),
                        )
                    }
                    RepoResult.Success(episodes)
                }

                MediaSource.TVMAZE_TV -> {
                    val api = tvMazeApi
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    val showId = exactId.toLongOrNull()
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    val episodes = api.getEpisodes(showId)
                        .filter { it.season == safeSeason }
                        .mapNotNull { it.toDomainOrNull() }
                    RepoResult.Success(episodes)
                }

                else -> RepoResult.Success(emptyList())
            }
            if (result is RepoResult.Success && result.data.isNotEmpty()) {
                CatalogRoomCacheCodec.saveEpisodes(networkResponseCacheDao, cacheKey, result.data)
            }
            result
        } catch (e: Exception) {
            AppLogger.w("CatalogRepository", "Failed loading season $safeSeason for $source:$exactId", e)
            val cached = CatalogRoomCacheCodec.readEpisodes(networkResponseCacheDao, cacheKey)
            if (!cached.isNullOrEmpty()) {
                RepoResult.Success(cached)
            } else {
                RepoResult.Error(FriendlyError.NETWORK)
            }
        }
    }

    suspend fun getDetails(
        source: MediaSource,
        exactId: String,
    ): RepoResult<MediaDetails> = withContext(Dispatchers.IO) {
        val preferredRegion = watchRegionProvider()
        val detailCacheKey = "details:${source.name}:$exactId"
        try {
            val result: RepoResult<MediaDetails> = when (source) {
                MediaSource.CINEMETA_MOVIE,
                MediaSource.CINEMETA_SERIES,
                -> {
                    val isSeries = source == MediaSource.CINEMETA_SERIES
                    val base = cinemetaRepository?.getDetails(exactId, isSeries = isSeries)
                        ?: getCachedItem(source, exactId)?.let { MediaDetails(item = it, imdbId = exactId) }
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)

                    val enrichedRatings = runCatching {
                        mediaRatingsRepository?.getRatings(
                            source = source,
                            tmdbId = null,
                            imdbId = exactId,
                        )
                    }.getOrNull()
                    val mergedRatings = mergeMultiSourceRatings(base.ratings, enrichedRatings, exactId)
                    val upcoming = if (isSeries) {
                        airingScheduleRepository?.findUpcomingEpisodeForShow(base.item.title)
                    } else {
                        null
                    }
                    val enrichedEpisodes = base.initialSeasonEpisodes.map { ep ->
                        ep.copy(
                            imdbRating = ep.imdbRating ?: mergedRatings?.ratingForEpisode(
                                ep.seasonNumber,
                                ep.episodeNumber,
                            ),
                        )
                    }
                    // If Cinemeta returned a series without seasons/episodes, hydrate real data from TVmaze IMDb lookup / IMDb GraphQL
                    val deepHydrated = if (isSeries && (base.seasons.isEmpty() || base.initialSeasonEpisodes.isEmpty())) {
                        val hydrated = deepMetadataHydrator?.hydrateSeriesSeasons(
                            imdbId = exactId,
                            title = base.item.title,
                        )
                        if (hydrated != null && hydrated.seasons.isNotEmpty()) {
                            val firstSeasonNum = hydrated.seasons.first().seasonNumber
                            base.copy(
                                seasons = hydrated.seasons,
                                initialSeasonEpisodes = hydrated.episodesBySeason[firstSeasonNum].orEmpty(),
                                numberOfSeasons = base.numberOfSeasons ?: hydrated.seasons.size,
                                numberOfEpisodes = base.numberOfEpisodes
                                    ?: hydrated.episodesBySeason.values.sumOf { it.size },
                            )
                        } else {
                            enrichSeriesFromTvMaze(base)
                        }
                    } else if (isSeries && base.cast.isEmpty()) {
                        enrichSeriesFromTvMaze(base)
                    } else {
                        base
                    }
                    RepoResult.Success(
                        deepHydrated.copy(
                            ratings = mergedRatings,
                            initialSeasonEpisodes = if (enrichedEpisodes.isNotEmpty()) {
                                enrichedEpisodes
                            } else {
                                deepHydrated.initialSeasonEpisodes
                            },
                            upcomingEpisode = upcoming,
                        ),
                    )
                }

                MediaSource.TMDB_MOVIE -> {
                    val movieId = exactId.toLongOrNull()
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    val dto = tmdbApi.getMovieDetails(movieId = movieId, includeAdult = false)
                    val item = MediaItem(
                        exactId = dto.id.toString(),
                        source = MediaSource.TMDB_MOVIE,
                        title = dto.title.orEmpty().ifBlank { "Untitled" },
                        subtitle = dto.genres.take(2).joinToString(" • ") { it.name },
                        overview = dto.overview.orEmpty(),
                        posterUrl = tmdbImageUrl(dto.posterPath, "w500"),
                        backdropUrl = tmdbImageUrl(dto.backdropPath, "w780"),
                        year = dto.releaseDate?.take(4),
                        rating = dto.voteAverage?.takeIf { it > 0.0 },
                        durationSeconds = dto.runtime?.takeIf { it > 0 }?.toLong()?.times(60L),
                    )
                    val cast = dto.credits?.cast.orEmpty().take(15).map {
                        CastMember(
                            id = it.id.toString(),
                            name = it.name,
                            character = it.character.orEmpty(),
                            profileUrl = tmdbImageUrl(it.profilePath, "w185"),
                        )
                    }
                    val similar = dto.similar?.results.orEmpty()
                        .filter { it.adult != true }
                        .take(12)
                        .map { it.toMediaItem(MediaSource.TMDB_MOVIE) }

                    val franchise = dto.belongsToCollection?.let { colRef ->
                        fetchFranchiseCollectionOrNull(colRef.id)
                    }
                    val imdbId = dto.externalIds?.imdbId?.takeIf { it.isNotBlank() }
                        ?: dto.imdbId?.takeIf { it.isNotBlank() }
                    val tmdbProviders = mapWatchProviders(dto.watchProviders?.results, preferredRegion)
                    val enrichedRatings = mediaRatingsRepository?.getRatings(
                        source = MediaSource.TMDB_MOVIE,
                        tmdbId = dto.id,
                        imdbId = imdbId,
                    )
                    val enrichedProviders = mediaRatingsRepository?.getWatchAvailability(
                        source = MediaSource.TMDB_MOVIE,
                        tmdbId = dto.id,
                        regionCode = preferredRegion,
                        tmdbFallback = tmdbProviders,
                    ) ?: tmdbProviders

                    RepoResult.Success(
                        MediaDetails(
                            item = item,
                            genres = dto.genres.map { it.name },
                            cast = cast,
                            similar = similar,
                            watchProviders = enrichedProviders,
                            franchiseCollection = franchise,
                            imdbId = imdbId,
                            ratings = enrichedRatings,
                            trailerYoutubeId = extractTmdbTrailerYoutubeId(dto.videos?.results),
                            logoUrl = extractTmdbLogoUrl(dto.images?.logos, imdbId),
                            ageRating = extractMovieAgeRating(dto.releaseDates, preferredRegion),
                        ),
                    )
                }

                MediaSource.TMDB_TV -> {
                    val tvId = exactId.toLongOrNull()
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    val dto = tmdbApi.getTvDetails(tvId = tvId, includeAdult = false)
                    val item = MediaItem(
                        exactId = dto.id.toString(),
                        source = MediaSource.TMDB_TV,
                        title = dto.name.orEmpty().ifBlank { "Untitled" },
                        subtitle = dto.genres.take(2).joinToString(" • ") { it.name },
                        overview = dto.overview.orEmpty(),
                        posterUrl = tmdbImageUrl(dto.posterPath, "w500"),
                        backdropUrl = tmdbImageUrl(dto.backdropPath, "w780"),
                        year = dto.firstAirDate?.take(4),
                        rating = dto.voteAverage?.takeIf { it > 0.0 },
                        durationSeconds = dto.episodeRunTime?.firstOrNull()?.takeIf { it > 0 }?.toLong()?.times(60L),
                    )
                    val cast = dto.credits?.cast.orEmpty().take(15).map {
                        CastMember(
                            id = it.id.toString(),
                            name = it.name,
                            character = it.character.orEmpty(),
                            profileUrl = tmdbImageUrl(it.profilePath, "w185"),
                        )
                    }
                    val similar = dto.similar?.results.orEmpty()
                        .filter { it.adult != true }
                        .take(12)
                        .map { it.toMediaItem(MediaSource.TMDB_TV) }

                    val seasons = dto.seasons
                        .filter { it.seasonNumber > 0 }
                        .sortedBy { it.seasonNumber }
                        .map { s ->
                            TvSeasonSummary(
                                seasonNumber = s.seasonNumber,
                                name = s.name?.takeIf { it.isNotBlank() } ?: "Season ${s.seasonNumber}",
                                episodeCount = s.episodeCount,
                                airDate = s.airDate,
                                posterUrl = tmdbImageUrl(s.posterPath, "w342"),
                                overview = s.overview.orEmpty(),
                            )
                        }
                        .ifEmpty {
                            val count = dto.numberOfSeasons ?: 0
                            (1..count).map { num ->
                                TvSeasonSummary(
                                    seasonNumber = num,
                                    name = "Season $num",
                                    episodeCount = 0,
                                )
                            }
                        }

                    val imdbId = dto.externalIds?.imdbId?.takeIf { it.isNotBlank() }
                        ?: dto.imdbId?.takeIf { it.isNotBlank() }
                    val tmdbProviders = mapWatchProviders(dto.watchProviders?.results, preferredRegion)
                    val enrichedRatings = mediaRatingsRepository?.getRatings(
                        source = MediaSource.TMDB_TV,
                        tmdbId = dto.id,
                        imdbId = imdbId,
                    )
                    val enrichedProviders = mediaRatingsRepository?.getWatchAvailability(
                        source = MediaSource.TMDB_TV,
                        tmdbId = dto.id,
                        regionCode = preferredRegion,
                        tmdbFallback = tmdbProviders,
                    ) ?: tmdbProviders

                    val firstSeasonNumber = seasons.firstOrNull()?.seasonNumber ?: 1
                    val initialEpisodes = if (seasons.isNotEmpty()) {
                        try {
                            tmdbApi.getTvSeasonDetails(
                                tvId = tvId,
                                seasonNumber = firstSeasonNumber,
                                includeAdult = false,
                            ).episodes.map { epDto ->
                                val domain = epDto.toDomain()
                                domain.copy(
                                    imdbRating = enrichedRatings?.ratingForEpisode(
                                        domain.seasonNumber,
                                        domain.episodeNumber,
                                    ),
                                )
                            }
                        } catch (_: Exception) {
                            emptyList()
                        }
                    } else {
                        emptyList()
                    }
                    val upcomingEpisode = airingScheduleRepository?.findUpcomingEpisodeForShow(item.title)

                    RepoResult.Success(
                        MediaDetails(
                            item = item,
                            genres = dto.genres.map { it.name },
                            cast = cast,
                            similar = similar,
                            watchProviders = enrichedProviders,
                            seasons = seasons,
                            initialSeasonEpisodes = initialEpisodes,
                            numberOfSeasons = dto.numberOfSeasons ?: seasons.size,
                            numberOfEpisodes = dto.numberOfEpisodes,
                            imdbId = imdbId,
                            ratings = enrichedRatings,
                            upcomingEpisode = upcomingEpisode,
                            trailerYoutubeId = extractTmdbTrailerYoutubeId(dto.videos?.results),
                            logoUrl = extractTmdbLogoUrl(dto.images?.logos, imdbId),
                            ageRating = extractTvAgeRating(dto.contentRatings, preferredRegion),
                        ),
                    )
                }

                MediaSource.TVMAZE_TV -> {
                    val api = tvMazeApi
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    val showId = exactId.toLongOrNull()
                        ?: return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    val show = api.getShowWithEpisodesAndCast(showId)
                    val item = show.toMediaItem()
                    val allEpisodes = show._embedded?.episodes.orEmpty()
                        .mapNotNull { it.toDomainOrNull() }
                    val groupedBySeason = allEpisodes.groupBy { it.seasonNumber }
                    val seasons = groupedBySeason.keys.sorted().map { seasonNum ->
                        val eps = groupedBySeason[seasonNum].orEmpty()
                        TvSeasonSummary(
                            seasonNumber = seasonNum,
                            name = "Season $seasonNum",
                            episodeCount = eps.size,
                            airDate = eps.firstOrNull()?.airDate,
                        )
                    }
                    val firstSeason = seasons.firstOrNull()?.seasonNumber ?: 1
                    val cast = show._embedded?.cast.orEmpty().take(15).mapNotNull { entry ->
                        val person = entry.person ?: return@mapNotNull null
                        val name = person.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        CastMember(
                            id = person.id.toString(),
                            name = name,
                            character = entry.character?.name.orEmpty(),
                            profileUrl = UrlSecurity.sanitizeHttpsUrlOrNull(person.image?.medium ?: person.image?.original),
                        )
                    }

                    val upcomingEpisode = airingScheduleRepository?.findUpcomingEpisodeForShow(item.title)

                    RepoResult.Success(
                        MediaDetails(
                            item = item,
                            genres = show.genres,
                            cast = cast,
                            seasons = seasons,
                            initialSeasonEpisodes = groupedBySeason[firstSeason].orEmpty(),
                            numberOfSeasons = seasons.size,
                            numberOfEpisodes = allEpisodes.size,
                            isTvMazeFallback = true,
                            upcomingEpisode = upcomingEpisode,
                        ),
                    )
                }

                MediaSource.ARCHIVE_MOVIE -> {
                    val response = archiveApi.getMetadata(exactId)
                    val meta = response.metadata
                    val longestVideoSeconds = response.files
                        .filter {
                            val name = it.name.orEmpty().lowercase()
                            name.endsWith(".mp4") || name.endsWith(".m3u8")
                        }
                        .mapNotNull { DurationUtils.parseDurationSeconds(it.length) }
                        .maxOrNull()
                    val runtimeSeconds = DurationUtils.parseDurationSeconds(meta?.runtime)
                        ?: longestVideoSeconds

                    val imgUrl = archiveThumbUrl(exactId)
                    val item = MediaItem(
                        exactId = exactId,
                        source = MediaSource.ARCHIVE_MOVIE,
                        title = meta?.title?.takeIf { it.isNotBlank() } ?: exactId,
                        subtitle = "Archive.org • Public Domain",
                        overview = stripHtml(meta?.description.orEmpty()),
                        posterUrl = imgUrl,
                        backdropUrl = imgUrl,
                        year = meta?.year?.take(4),
                        rating = null,
                        durationSeconds = runtimeSeconds,
                    )
                    RepoResult.Success(
                        MediaDetails(
                            item = item,
                            genres = listOf("Public Domain", "Free Cinema"),
                        ),
                    )
                }

                MediaSource.IPTV_CHANNEL -> {
                    val cached = getCachedItem(MediaSource.IPTV_CHANNEL, exactId)
                    val channel = iptvApi.getChannels().firstOrNull {
                        it.id == exactId && it.isNsfw != true
                    }
                    if (channel == null && cached == null) {
                        return@withContext RepoResult.Error(FriendlyError.NETWORK)
                    }
                    val item = if (channel != null) {
                        MediaItem(
                            exactId = channel.id,
                            source = MediaSource.IPTV_CHANNEL,
                            title = channel.name,
                            subtitle = listOfNotNull(
                                channel.country?.takeIf { it.isNotBlank() },
                                channel.categories.firstOrNull()?.replaceFirstChar { it.uppercase() },
                            ).joinToString(" • ").ifBlank { "Public Live TV" },
                            overview = "Free public live broadcast channel via IPTV-org. Verified by exact channel ID (${channel.id}) over HTTPS.",
                            posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(channel.logo),
                            backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(channel.logo),
                        )
                    } else {
                        cached!!
                    }
                    RepoResult.Success(
                        MediaDetails(
                            item = item,
                            genres = channel?.categories?.map { c ->
                                c.replaceFirstChar { it.uppercase() }
                            }.orEmpty().ifEmpty { listOf("Live TV") },
                            channelCountry = channel?.country,
                            channelCategory = channel?.categories?.firstOrNull(),
                        ),
                    )
                }

                MediaSource.ANIME -> RepoResult.Error(FriendlyError.NETWORK)
            }
            if (result is RepoResult.Success) {
                CatalogRoomCacheCodec.saveDetails(networkResponseCacheDao, detailCacheKey, result.data)
            }
            result
        } catch (_: MissingTmdbKeyException) {
            val cachedDetail = CatalogRoomCacheCodec.readDetails(networkResponseCacheDao, detailCacheKey)
            if (cachedDetail != null) RepoResult.Success(cachedDetail) else RepoResult.MissingTmdbKey
        } catch (e: HttpException) {
            AppLogger.w("CatalogRepository", "HTTP ${e.code()} loading details $source:$exactId")
            val cachedDetail = CatalogRoomCacheCodec.readDetails(networkResponseCacheDao, detailCacheKey)
            if (cachedDetail != null) {
                RepoResult.Success(cachedDetail)
            } else {
                val friendly = if (e.code() == 401 || e.code() == 403) {
                    FriendlyError.TMDB_KEY_INVALID
                } else {
                    FriendlyError.NETWORK
                }
                RepoResult.Error(friendly)
            }
        } catch (e: Exception) {
            AppLogger.w("CatalogRepository", "Error loading details $source:$exactId", e)
            val cachedDetail = CatalogRoomCacheCodec.readDetails(networkResponseCacheDao, detailCacheKey)
            if (cachedDetail != null) {
                RepoResult.Success(cachedDetail)
            } else {
                val cached = getCachedItem(source, exactId)
                if (cached != null) {
                    RepoResult.Success(MediaDetails(item = cached))
                } else {
                    RepoResult.Error(FriendlyError.NETWORK)
                }
            }
        }
    }

    suspend fun getOfficialTrailerYoutubeId(
        source: MediaSource,
        exactId: String,
        fallbackTitle: String? = null,
    ): String? = withContext(Dispatchers.IO) {
        val cleanId = exactId.trim()
        when (source) {
            MediaSource.CINEMETA_MOVIE,
            MediaSource.CINEMETA_SERIES,
            -> cinemetaRepository?.getOfficialTrailerYoutubeId(cleanId, isSeries = source.isSeries)

            MediaSource.TMDB_MOVIE,
            MediaSource.TMDB_TV,
            -> {
                val numericId = cleanId.toLongOrNull()
                if (numericId != null && isTmdbConfigured()) {
                    val dto = runCatching {
                        if (source == MediaSource.TMDB_TV) {
                            tmdbApi.getTvDetails(tvId = numericId, includeAdult = false)
                        } else {
                            tmdbApi.getMovieDetails(movieId = numericId, includeAdult = false)
                        }
                    }.getOrNull()
                    extractTmdbTrailerYoutubeId(dto?.videos?.results)?.let { return@withContext it }
                    val imdbId = dto?.externalIds?.imdbId ?: dto?.imdbId
                    if (!imdbId.isNullOrBlank()) {
                        cinemetaRepository?.getOfficialTrailerYoutubeId(imdbId, isSeries = source.isSeries)
                            ?.let { return@withContext it }
                    }
                }
                val title = fallbackTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
                val match = cinemetaRepository?.search(title, isSeries = source.isSeries, limit = 3)
                    ?.firstOrNull()
                match?.let {
                    cinemetaRepository.getOfficialTrailerYoutubeId(it.exactId, isSeries = source.isSeries)
                }
            }

            MediaSource.TVMAZE_TV -> {
                val title = fallbackTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return@withContext null
                val match = cinemetaRepository?.search(title, isSeries = true, limit = 3)
                    ?.firstOrNull()
                match?.let {
                    cinemetaRepository.getOfficialTrailerYoutubeId(it.exactId, isSeries = true)
                }
            }

            else -> null
        }
    }

    private fun extractTmdbTrailerYoutubeId(
        videos: List<com.example.data.remote.dto.TmdbVideoDto>?,
    ): String? {
        val ytVideos = videos.orEmpty().filter {
            it.site.equals("YouTube", ignoreCase = true) &&
                UrlSecurity.sanitizeYoutubeVideoIdOrNull(it.key) != null
        }
        val best = ytVideos.firstOrNull { it.official == true && it.type.equals("Trailer", ignoreCase = true) }
            ?: ytVideos.firstOrNull { it.type.equals("Trailer", ignoreCase = true) }
            ?: ytVideos.firstOrNull { it.type.equals("Teaser", ignoreCase = true) }
            ?: ytVideos.firstOrNull()
        return UrlSecurity.sanitizeYoutubeVideoIdOrNull(best?.key)
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        catalogCacheDao.clearAll()
        networkResponseCacheDao?.clearAll()
        playbackResolver.clearIptvMemoryCache()
    }

    private suspend fun fetchFranchiseCollectionOrNull(collectionId: Long): FranchiseCollection? {
        return try {
            val dto = tmdbApi.getCollectionDetails(collectionId = collectionId, includeAdult = false)
            val sortedParts = dto.parts
                .filter { it.adult != true }
                .sortedBy { it.releaseDate ?: "9999-99-99" }
                .map { it.toMediaItem(MediaSource.TMDB_MOVIE) }
            if (sortedParts.isEmpty()) return null
            FranchiseCollection(
                id = dto.id,
                name = dto.name,
                overview = dto.overview.orEmpty(),
                posterUrl = tmdbImageUrl(dto.posterPath, "w342"),
                backdropUrl = tmdbImageUrl(dto.backdropPath, "w780"),
                parts = sortedParts,
            )
        } catch (e: Exception) {
            AppLogger.w("CatalogRepository", "Skipping franchise collection $collectionId", e)
            null
        }
    }

    private suspend fun fetchTrendingWithTvMazeFallback(): List<MediaItem> {
        // Keyless Cinemeta primary when available
        val cinemeta = cinemetaRepository
        if (cinemeta != null) {
            val topMovies = cinemeta.getTopMovies(limit = 12)
            val topSeries = cinemeta.getTopSeries(limit = 12)
            val interleaved = interleaveLists(topMovies, topSeries).take(24)
            if (interleaved.isNotEmpty()) return interleaved
        }

        if (isTmdbConfigured()) {
            try {
                val tmdbTrending = tmdbApi.getTrendingAll(includeAdult = false).results
                    .filter { it.adult != true }
                    .mapNotNull { dto ->
                        val source = when (dto.mediaType) {
                            "tv" -> MediaSource.TMDB_TV
                            "movie" -> MediaSource.TMDB_MOVIE
                            else -> null
                        } ?: return@mapNotNull null
                        dto.toMediaItem(source)
                    }
                    .take(20)
                if (tmdbTrending.isNotEmpty()) return tmdbTrending
            } catch (e: Exception) {
                AppLogger.w("CatalogRepository", "TMDB trending unavailable; falling back to TVmaze", e)
            }
        }

        val fallbackApi = tvMazeApi ?: throw MissingTmdbKeyException()
        return fetchTvMazeScheduleShows(fallbackApi)
    }

    private suspend fun searchMoviesKeylessFirst(
        query: String,
        language: LanguageFilterOption,
        genre: GenreFilterOption,
    ): List<MediaItem> {
        val cinemeta = cinemetaRepository
        if (cinemeta != null) {
            val fromCinemeta = cinemeta.search(query, isSeries = false)
                .applyClientFilters(language, genre, isTv = false)
            if (fromCinemeta.isNotEmpty()) return fromCinemeta

            val fromImdb = imdbSuggestionRepository?.search(query, moviesOnly = true).orEmpty()
                .applyClientFilters(language, genre, isTv = false)
            if (fromImdb.isNotEmpty()) return fromImdb
        }

        if (isTmdbConfigured()) {
            val tmdbResults = runCatching {
                tmdbApi.searchMovies(query = query, includeAdult = false)
                    .results
                    .filter { it.adult != true }
                    .map { it.toMediaItem(MediaSource.TMDB_MOVIE) }
                    .applyClientFilters(language, genre, isTv = false)
            }.getOrNull()
            if (tmdbResults != null) return tmdbResults
        }

        return imdbSuggestionRepository?.search(query, moviesOnly = true).orEmpty()
    }

    private suspend fun searchTvKeylessFirst(
        query: String,
        language: LanguageFilterOption,
        genre: GenreFilterOption,
    ): List<MediaItem> {
        val cinemeta = cinemetaRepository
        if (cinemeta != null) {
            val fromCinemeta = cinemeta.search(query, isSeries = true)
                .applyClientFilters(language, genre, isTv = true)
            if (fromCinemeta.isNotEmpty()) return fromCinemeta

            val fromImdb = imdbSuggestionRepository?.search(query, moviesOnly = false).orEmpty()
                .applyClientFilters(language, genre, isTv = true)
            if (fromImdb.isNotEmpty()) return fromImdb
        }

        if (isTmdbConfigured()) {
            val tmdbResults = runCatching {
                tmdbApi.searchTv(query = query, includeAdult = false)
                    .results
                    .filter { it.adult != true }
                    .map { it.toMediaItem(MediaSource.TMDB_TV) }
                    .applyClientFilters(language, genre, isTv = true)
            }.getOrNull()
            if (!tmdbResults.isNullOrEmpty()) return tmdbResults
        }

        val fallbackApi = tvMazeApi ?: return emptyList()
        return fallbackApi.searchShows(query)
            .mapNotNull { it.show }
            .filter { show -> matchesTvMazeFilters(show, language, genre) }
            .map { it.toMediaItem() }
            .take(25)
    }

    private suspend fun discoverMoviesKeylessFirst(
        language: LanguageFilterOption,
        genre: GenreFilterOption,
        tmdbReady: Boolean,
    ): List<MediaItem> {
        if (tmdbReady && (language != LanguageFilterOption.ALL || genre != GenreFilterOption.ALL)) {
            val fromTmdb = runCatching {
                tmdbApi.discoverMovies(
                    originalLanguage = language.tmdbLanguageParam,
                    genres = genre.tmdbMovieGenreId?.toString(),
                    includeAdult = false,
                ).results
                    .filter { it.adult != true }
                    .map { it.toMediaItem(MediaSource.TMDB_MOVIE) }
            }.getOrNull()
            if (!fromTmdb.isNullOrEmpty()) return fromTmdb
        }

        val cinemeta = cinemetaRepository
        if (cinemeta != null) {
            val top = cinemeta.getTopMovies(limit = 40)
            val filtered = top.applyClientFilters(language, genre, isTv = false)
            if (filtered.isNotEmpty()) return filtered
            if (language != LanguageFilterOption.ALL) {
                val byKeyword = cinemeta.search(language.label, isSeries = false)
                if (byKeyword.isNotEmpty()) return byKeyword
            }
            if (top.isNotEmpty()) return top
        }

        if (tmdbReady) {
            return tmdbApi.discoverMovies(
                originalLanguage = language.tmdbLanguageParam,
                genres = genre.tmdbMovieGenreId?.toString(),
                includeAdult = false,
            ).results
                .filter { it.adult != true }
                .map { it.toMediaItem(MediaSource.TMDB_MOVIE) }
        }
        return emptyList()
    }

    private suspend fun discoverTvKeylessFirst(
        language: LanguageFilterOption,
        genre: GenreFilterOption,
        tmdbReady: Boolean,
    ): List<MediaItem> {
        if (tmdbReady && (language != LanguageFilterOption.ALL || genre != GenreFilterOption.ALL)) {
            val fromTmdb = runCatching {
                tmdbApi.discoverTv(
                    originalLanguage = language.tmdbLanguageParam,
                    genres = genre.tmdbTvGenreId?.toString(),
                    includeAdult = false,
                ).results
                    .filter { it.adult != true }
                    .map { it.toMediaItem(MediaSource.TMDB_TV) }
            }.getOrNull()
            if (!fromTmdb.isNullOrEmpty()) return fromTmdb
        }

        val cinemeta = cinemetaRepository
        if (cinemeta != null) {
            val top = cinemeta.getTopSeries(limit = 40)
            val filtered = top.applyClientFilters(language, genre, isTv = true)
            if (filtered.isNotEmpty()) return filtered
            if (top.isNotEmpty()) return top
        }

        if (tvMazeApi != null) {
            return fetchTvMazeFilteredShows(language, genre)
        }
        return emptyList()
    }

    private suspend fun enrichSeriesFromTvMaze(base: MediaDetails): MediaDetails {
        val api = tvMazeApi ?: return base
        return runCatching {
            val match = api.searchShows(base.item.title)
                .mapNotNull { it.show }
                .firstOrNull { it.name.equals(base.item.title, ignoreCase = true) }
                ?: return base
            val full = api.getShowWithEpisodesAndCast(match.id)
            val allEpisodes = full._embedded?.episodes.orEmpty().mapNotNull { it.toDomainOrNull() }
            val grouped = allEpisodes.groupBy { it.seasonNumber }
            val seasons = if (base.seasons.isNotEmpty()) {
                base.seasons
            } else {
                grouped.keys.sorted().map { s ->
                    val eps = grouped[s].orEmpty()
                    TvSeasonSummary(
                        seasonNumber = s,
                        name = "Season $s",
                        episodeCount = eps.size,
                        airDate = eps.firstOrNull()?.airDate,
                    )
                }
            }
            val firstSeason = seasons.firstOrNull()?.seasonNumber ?: 1
            val cast = if (base.cast.isNotEmpty()) {
                base.cast
            } else {
                full._embedded?.cast.orEmpty().take(15).mapNotNull { entry ->
                    val person = entry.person ?: return@mapNotNull null
                    val name = person.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    CastMember(
                        id = person.id.toString(),
                        name = name,
                        character = entry.character?.name.orEmpty(),
                        profileUrl = UrlSecurity.sanitizeHttpsUrlOrNull(person.image?.medium ?: person.image?.original),
                    )
                }
            }
            base.copy(
                seasons = seasons,
                initialSeasonEpisodes = if (base.initialSeasonEpisodes.isNotEmpty()) {
                    base.initialSeasonEpisodes
                } else {
                    grouped[firstSeason].orEmpty()
                },
                cast = cast,
                numberOfSeasons = base.numberOfSeasons ?: seasons.size.takeIf { it > 0 },
                numberOfEpisodes = base.numberOfEpisodes ?: allEpisodes.size.takeIf { it > 0 },
            )
        }.getOrDefault(base)
    }

    private fun mergeMultiSourceRatings(
        base: MultiSourceRatings?,
        enriched: MultiSourceRatings?,
        imdbId: String,
    ): MultiSourceRatings? {
        if (base == null && enriched == null) return null
        return MultiSourceRatings(
            imdbId = enriched?.imdbId ?: base?.imdbId ?: imdbId,
            imdbRating = enriched?.imdbRating ?: base?.imdbRating,
            imdbVotes = enriched?.imdbVotes ?: base?.imdbVotes,
            rottenTomatoesTomatometer = enriched?.rottenTomatoesTomatometer ?: base?.rottenTomatoesTomatometer,
            rottenTomatoesAudience = enriched?.rottenTomatoesAudience ?: base?.rottenTomatoesAudience,
            metacriticScore = enriched?.metacriticScore ?: base?.metacriticScore,
            letterboxdRating = enriched?.letterboxdRating ?: base?.letterboxdRating,
            episodeImdbRatings = enriched?.episodeImdbRatings.orEmpty() + base?.episodeImdbRatings.orEmpty(),
        )
    }

    private fun <T> interleaveLists(first: List<T>, second: List<T>): List<T> {
        val result = ArrayList<T>(first.size + second.size)
        val max = maxOf(first.size, second.size)
        for (i in 0 until max) {
            if (i < first.size) result += first[i]
            if (i < second.size) result += second[i]
        }
        return result
    }

    private suspend fun fetchTvMazeScheduleShows(api: TvMazeApi): List<MediaItem> {
        val fromSchedule = try {
            api.getSchedule()
                .mapNotNull { it.show }
                .distinctBy { it.id }
                .take(20)
                .map { it.toMediaItem() }
        } catch (_: Exception) {
            emptyList()
        }
        if (fromSchedule.isNotEmpty()) return fromSchedule
        return api.getShows(page = 0)
            .sortedByDescending { it.rating?.average ?: 0.0 }
            .take(20)
            .map { it.toMediaItem() }
    }

    private suspend fun fetchTvMazeFilteredShows(
        language: LanguageFilterOption,
        genre: GenreFilterOption,
    ): List<MediaItem> {
        val api = tvMazeApi ?: return emptyList()
        return api.getShows(page = 0)
            .filter { show -> matchesTvMazeFilters(show, language, genre) }
            .sortedByDescending { it.rating?.average ?: 0.0 }
            .take(25)
            .map { it.toMediaItem() }
    }

    private fun matchesTvMazeFilters(
        show: TvMazeShowDto,
        language: LanguageFilterOption,
        genre: GenreFilterOption,
    ): Boolean {
        val langOk = if (language == LanguageFilterOption.ALL) {
            true
        } else {
            val showLang = show.language?.trim()?.lowercase().orEmpty()
            showLang in language.tvMazeLanguageNames
        }
        val genreOk = if (genre == GenreFilterOption.ALL) {
            true
        } else {
            val showGenres = show.genres.map { it.trim().lowercase() }
            showGenres.any { it in genre.tvMazeGenreNames }
        }
        return langOk && genreOk
    }

    private fun List<MediaItem>.applyClientFilters(
        language: LanguageFilterOption,
        genre: GenreFilterOption,
        isTv: Boolean,
    ): List<MediaItem> {
        val allowedLangs = language.tmdbLanguageParam?.split('|')?.toSet()
        val requiredGenreId = if (isTv) genre.tmdbTvGenreId else genre.tmdbMovieGenreId
        return filter { item ->
            val langMatches = allowedLangs == null ||
                item.originalLanguage == null ||
                item.originalLanguage.lowercase() in allowedLangs
            val genreMatches = requiredGenreId == null ||
                item.genreIds.isEmpty() ||
                requiredGenreId in item.genreIds
            langMatches && genreMatches
        }
    }

    private suspend fun cacheSection(section: HomeSection, items: List<MediaItem>) {
        val now = System.currentTimeMillis()
        val entities = items.mapIndexed { index, item ->
            CachedCatalogEntity(
                section = section.name,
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
                sortOrder = index,
                cachedAt = now,
            )
        }
        catalogCacheDao.replaceSection(section.name, entities)
    }

    private suspend fun fetchPopularMovies(): List<MediaItem> {
        val cinemeta = cinemetaRepository
        if (cinemeta != null) {
            val keyless = cinemeta.getTopMovies(limit = 24)
            if (keyless.isNotEmpty()) return keyless
        }
        return tmdbApi.getPopularMovies(includeAdult = false).results
            .filter { it.adult != true }
            .map { it.toMediaItem(MediaSource.TMDB_MOVIE) }
            .take(20)
    }

    private suspend fun fetchImdbTopChartsWithTmdbFallback(): List<MediaItem> {
        val repo = mediaRatingsRepository
        return if (repo != null) {
            repo.getImdbTopCharts(forceRefresh = false) {
                fetchKeylessOrTmdbTopRatedFallback()
            }
        } else {
            fetchKeylessOrTmdbTopRatedFallback()
        }
    }

    private suspend fun fetchKeylessOrTmdbTopRatedFallback(): List<MediaItem> {
        val cinemeta = cinemetaRepository
        if (cinemeta != null) {
            val topMovies = cinemeta.getTopMovies(limit = 30)
            val topSeries = cinemeta.getTopSeries(limit = 15)
            val sortedByImdb = (topMovies + topSeries)
                .distinctBy { it.mediaKey }
                .sortedByDescending { it.rating ?: 0.0 }
                .take(24)
            if (sortedByImdb.isNotEmpty()) return sortedByImdb
        }
        if (isTmdbConfigured()) {
            return tmdbApi.discoverMovies(
                sortBy = "vote_average.desc",
                includeAdult = false,
            ).results
                .filter { it.adult != true }
                .map { it.toMediaItem(MediaSource.TMDB_MOVIE) }
                .take(20)
        }
        return emptyList()
    }

    private suspend fun fetchArchiveFreeMovies(): List<MediaItem> {
        val query = ArchiveApi.buildCleanMovieSearchQuery(userQuery = null)
        val response = archiveApi.searchMovies(query = query, rows = 24)
        return response.response?.docs.orEmpty()
            .filter { it.mediatype.equals("movies", ignoreCase = true) || it.mediatype == null }
            .filterNot { doc ->
                PlaybackResolver.isBlockedArchiveMetadata(
                    collections = doc.collection,
                    subjects = doc.subject,
                    title = doc.title,
                )
            }
            .map { doc ->
                val thumb = archiveThumbUrl(doc.identifier)
                MediaItem(
                    exactId = doc.identifier,
                    source = MediaSource.ARCHIVE_MOVIE,
                    title = doc.title?.takeIf { it.isNotBlank() } ?: doc.identifier,
                    subtitle = doc.year?.take(4)?.let { "$it • Free" } ?: "Public Domain",
                    overview = stripHtml(doc.description.orEmpty()),
                    posterUrl = thumb,
                    backdropUrl = thumb,
                    year = doc.year?.take(4),
                    durationSeconds = DurationUtils.parseDurationSeconds(doc.runtime),
                )
            }
    }

    private suspend fun searchArchiveMovies(rawQuery: String): List<MediaItem> {
        val cleaned = rawQuery.trim()
        if (cleaned.isEmpty()) return emptyList()
        val lucene = ArchiveApi.buildCleanMovieSearchQuery(userQuery = cleaned)
        val response = archiveApi.searchMovies(query = lucene, rows = 25)
        return response.response?.docs.orEmpty()
            .filterNot { doc ->
                PlaybackResolver.isBlockedArchiveMetadata(
                    collections = doc.collection,
                    subjects = doc.subject,
                    title = doc.title,
                )
            }
            .map { doc ->
                val thumb = archiveThumbUrl(doc.identifier)
                MediaItem(
                    exactId = doc.identifier,
                    source = MediaSource.ARCHIVE_MOVIE,
                    title = doc.title?.takeIf { it.isNotBlank() } ?: doc.identifier,
                    subtitle = doc.year?.take(4)?.let { "$it • Archive.org" } ?: "Archive.org",
                    overview = stripHtml(doc.description.orEmpty()),
                    posterUrl = thumb,
                    backdropUrl = thumb,
                    year = doc.year?.take(4),
                    durationSeconds = DurationUtils.parseDurationSeconds(doc.runtime),
                )
            }
    }

    private suspend fun fetchIptvLiveChannels(
        languageFilter: IptvLanguageFilter = IptvLanguageFilter.ALL,
    ): List<MediaItem> {
        val channels = iptvApi.getChannels()
            .filter { it.isNsfw != true }
        val httpsStreamChannelIds = iptvApi.getStreams()
            .asSequence()
            .filter { !it.channel.isNullOrBlank() && UrlSecurity.isSafeHttpsUrl(it.url) }
            .map { it.channel!! }
            .toSet()

        val preferredCategories = setOf("movies", "news", "documentary", "science", "classic", "general", "entertainment")
        val filtered = channels
            .asSequence()
            .filter { it.id in httpsStreamChannelIds }
            .filter { ch -> matchesIptvLanguageFilter(ch, languageFilter) }
            .sortedByDescending { ch ->
                val catScore = if (ch.categories.any { it.lowercase() in preferredCategories }) 2 else 0
                val logoScore = if (UrlSecurity.isSafeHttpsUrl(ch.logo)) 1 else 0
                val indiaBoost = if (ch.country.equals("IN", ignoreCase = true)) 1 else 0
                catScore + logoScore + indiaBoost
            }
            .take(30)
            .map { ch ->
                MediaItem(
                    exactId = ch.id,
                    source = MediaSource.IPTV_CHANNEL,
                    title = ch.name,
                    subtitle = listOfNotNull(
                        ch.country?.takeIf { it.isNotBlank() },
                        ch.languages.firstOrNull()?.uppercase(),
                        ch.categories.firstOrNull()?.replaceFirstChar { it.uppercase() },
                    ).joinToString(" • ").ifBlank { "Live TV" },
                    overview = "Free public live TV broadcast via IPTV-org.",
                    posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(ch.logo),
                    backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(ch.logo),
                    originalLanguage = ch.languages.firstOrNull()?.lowercase(Locale.US),
                )
            }
            .toList()
        return filtered
    }

    private fun matchesIptvLanguageFilter(
        ch: com.example.data.remote.dto.IptvChannelDto,
        filter: IptvLanguageFilter,
    ): Boolean {
        if (filter == IptvLanguageFilter.ALL) return true
        val channelLangs = ch.languages.map { it.trim().lowercase(Locale.US) }.toSet()
        if (channelLangs.any { it in filter.languageCodes }) return true
        val lowerName = ch.name.lowercase(Locale.US)
        if (filter.keywords.any { lowerName.contains(it) }) return true
        val country = ch.country?.trim()?.uppercase(Locale.US).orEmpty()
        return channelLangs.isEmpty() && country in filter.countryCodes && filter == IptvLanguageFilter.ENGLISH
    }

    private fun TmdbMediaDto.toMediaItem(source: MediaSource): MediaItem {
        val displayTitle = (title ?: name).orEmpty().ifBlank { "Untitled" }
        val year = (releaseDate ?: firstAirDate)?.take(4)
        return MediaItem(
            exactId = id.toString(),
            source = source,
            title = displayTitle,
            subtitle = listOfNotNull(
                year,
                if (source == MediaSource.TMDB_TV) "Series" else "Movie",
            ).joinToString(" • "),
            overview = overview.orEmpty(),
            posterUrl = tmdbImageUrl(posterPath, "w342"),
            backdropUrl = tmdbImageUrl(backdropPath, "w780"),
            year = year,
            rating = voteAverage?.takeIf { it > 0.0 },
            originalLanguage = originalLanguage,
            genreIds = genreIds,
        )
    }

    private fun TmdbEpisodeDto.toDomain(): TvEpisode = TvEpisode(
        seasonNumber = seasonNumber.coerceAtLeast(1),
        episodeNumber = episodeNumber.coerceAtLeast(1),
        title = name?.takeIf { it.isNotBlank() } ?: "Episode $episodeNumber",
        overview = overview.orEmpty(),
        stillUrl = tmdbImageUrl(stillPath, "w300"),
        runtimeMinutes = runtime?.takeIf { it > 0 },
        airDate = airDate?.takeIf { it.isNotBlank() },
        rating = voteAverage?.takeIf { it > 0.0 },
    )

    private fun TvMazeShowDto.toMediaItem(): MediaItem {
        val year = premiered?.take(4)
        val poster = UrlSecurity.sanitizeHttpsUrlOrNull(image?.medium ?: image?.original)
        val backdrop = UrlSecurity.sanitizeHttpsUrlOrNull(image?.original ?: image?.medium)
        val runtimeMin = averageRuntime ?: runtime
        return MediaItem(
            exactId = id.toString(),
            source = MediaSource.TVMAZE_TV,
            title = name?.takeIf { it.isNotBlank() } ?: "TV Show #$id",
            subtitle = listOfNotNull(
                year,
                genres.firstOrNull(),
                "TVmaze",
            ).joinToString(" • "),
            overview = stripHtml(summary.orEmpty()),
            posterUrl = poster,
            backdropUrl = backdrop,
            year = year,
            rating = rating?.average?.takeIf { it > 0.0 },
            durationSeconds = runtimeMin?.takeIf { it > 0 }?.toLong()?.times(60L),
            originalLanguage = language,
        )
    }

    private fun TvMazeEpisodeDto.toDomainOrNull(): TvEpisode? {
        val epNum = number?.takeIf { it > 0 } ?: return null
        return TvEpisode(
            seasonNumber = season.coerceAtLeast(1),
            episodeNumber = epNum,
            title = name?.takeIf { it.isNotBlank() } ?: "Episode $epNum",
            overview = stripHtml(summary.orEmpty()),
            stillUrl = UrlSecurity.sanitizeHttpsUrlOrNull(image?.medium ?: image?.original),
            runtimeMinutes = runtime?.takeIf { it > 0 },
            airDate = airdate?.takeIf { it.isNotBlank() },
        )
    }

    private fun mapWatchProviders(
        results: Map<String, TmdbRegionProvidersDto>?,
        preferredRegion: String,
    ): WatchProvidersInfo? {
        if (results.isNullOrEmpty()) return null
        val normalizedPreferred = preferredRegion.trim().uppercase(Locale.US).ifBlank {
            SecureSettingsStore.DEFAULT_WATCH_REGION
        }
        val chosenRegion = when {
            results.containsKey(normalizedPreferred) -> normalizedPreferred
            results.containsKey(SecureSettingsStore.DEFAULT_WATCH_REGION) -> SecureSettingsStore.DEFAULT_WATCH_REGION
            results.containsKey("US") -> "US"
            else -> results.keys.first()
        }
        val regionDto = results[chosenRegion] ?: return null
        val providers = buildList {
            regionDto.flatrate.orEmpty().forEach {
                add(WatchProvider(it.providerId, it.providerName, tmdbImageUrl(it.logoPath, "w92"), WatchProviderCategory.STREAM))
            }
            (regionDto.free.orEmpty() + regionDto.ads.orEmpty()).forEach {
                add(WatchProvider(it.providerId, it.providerName, tmdbImageUrl(it.logoPath, "w92"), WatchProviderCategory.FREE))
            }
            regionDto.rent.orEmpty().forEach {
                add(WatchProvider(it.providerId, it.providerName, tmdbImageUrl(it.logoPath, "w92"), WatchProviderCategory.RENT))
            }
            regionDto.buy.orEmpty().forEach {
                add(WatchProvider(it.providerId, it.providerName, tmdbImageUrl(it.logoPath, "w92"), WatchProviderCategory.BUY))
            }
        }.distinctBy { it.id to it.category }

        return WatchProvidersInfo(
            regionCode = chosenRegion,
            justWatchLink = UrlSecurity.sanitizeOttDeepLinkOrNull(regionDto.link),
            providers = providers,
        )
    }

    private fun extractTmdbLogoUrl(
        logos: List<TmdbImageAssetDto>?,
        imdbId: String?,
    ): String? {
        val candidates = logos.orEmpty()
            .filter { !it.filePath.isNullOrBlank() }
            .filter { !it.filePath.orEmpty().endsWith(".svg", ignoreCase = true) }
        val preferred = candidates
            .filter { it.iso6391.equals("en", ignoreCase = true) || it.iso6391.isNullOrBlank() }
            .sortedWith(
                compareByDescending<TmdbImageAssetDto> { it.iso6391.equals("en", ignoreCase = true) }
                    .thenByDescending { it.voteAverage ?: 0.0 }
                    .thenByDescending { it.width ?: 0 },
            )
            .firstOrNull()
            ?: candidates.maxByOrNull { it.voteAverage ?: 0.0 }
        val tmdbUrl = tmdbImageUrl(preferred?.filePath, "w500")
        if (tmdbUrl != null) return tmdbUrl
        val cleanImdb = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
        return cleanImdb?.let { "https://images.metahub.space/logo/medium/$it/img" }
    }

    private fun extractMovieAgeRating(
        releaseDates: TmdbReleaseDatesResponseDto?,
        preferredRegion: String,
    ): String? {
        val results = releaseDates?.results.orEmpty()
        if (results.isEmpty()) return null
        val regionOrder = listOf(preferredRegion.uppercase(Locale.US), "IN", "US", "GB").distinct()
        for (region in regionOrder) {
            val cert = results.firstOrNull { it.iso31661.equals(region, ignoreCase = true) }
                ?.releaseDates
                ?.firstNotNullOfOrNull { it.certification?.trim()?.takeIf { c -> c.isNotEmpty() } }
            if (cert != null) return normalizeAgeRatingLabel(cert)
        }
        val anyCert = results.firstNotNullOfOrNull { country ->
            country.releaseDates.firstNotNullOfOrNull { it.certification?.trim()?.takeIf { c -> c.isNotEmpty() } }
        }
        return anyCert?.let(::normalizeAgeRatingLabel)
    }

    private fun extractTvAgeRating(
        contentRatings: TmdbContentRatingsResponseDto?,
        preferredRegion: String,
    ): String? {
        val results = contentRatings?.results.orEmpty()
        if (results.isEmpty()) return null
        val regionOrder = listOf(preferredRegion.uppercase(Locale.US), "IN", "US", "GB").distinct()
        for (region in regionOrder) {
            val rating = results.firstOrNull { it.iso31661.equals(region, ignoreCase = true) }
                ?.rating?.trim()?.takeIf { it.isNotEmpty() }
            if (rating != null) return normalizeAgeRatingLabel(rating)
        }
        return results.firstNotNullOfOrNull { it.rating?.trim()?.takeIf { r -> r.isNotEmpty() } }
            ?.let(::normalizeAgeRatingLabel)
    }

    private fun normalizeAgeRatingLabel(raw: String): String {
        val trimmed = raw.trim()
        return when (trimmed.uppercase(Locale.US)) {
            "UA", "U/A" -> "U/A 13+"
            "UA 13+", "U/A 13+" -> "U/A 13+"
            "UA 16+", "U/A 16+" -> "U/A 16+"
            "UA 7+", "U/A 7+" -> "U/A 7+"
            else -> trimmed
        }
    }

    private fun tmdbImageUrl(path: String?, size: String): String? {
        if (path.isNullOrBlank()) return null
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        return UrlSecurity.sanitizeHttpsUrlOrNull("https://image.tmdb.org/t/p/$size$cleanPath")
    }

    private fun archiveThumbUrl(identifier: String): String {
        val encoded = URLEncoder.encode(identifier, "UTF-8").replace("+", "%20")
        return "https://archive.org/services/img/$encoded"
    }

    private fun stripHtml(raw: String): String =
        raw.replace(Regex("<[^>]*>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
