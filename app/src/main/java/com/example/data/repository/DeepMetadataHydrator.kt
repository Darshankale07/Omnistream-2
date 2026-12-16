package com.example.data.repository

import com.example.anime.data.remote.anilist.AnimeIdMappingRepository
import com.example.anime.domain.model.AnimeEpisode
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.api.TmdbApi
import com.example.data.remote.api.TvMazeApi
import com.example.data.remote.dto.TmdbEpisodeDto
import com.example.data.remote.dto.TvMazeEpisodeDto
import com.example.data.remote.provider.awaitCancellable
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvSeasonSummary
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.Locale

data class HydratedSeriesSeasons(
    val seasons: List<TvSeasonSummary>,
    val episodesBySeason: Map<Int, List<TvEpisode>>,
    val source: String,
    val tmdbId: Long? = null,
)

data class HydratedAnimeSeasons(
    val seasons: List<TvSeasonSummary>,
    val episodesBySeason: Map<Int, List<AnimeEpisode>>,
    val source: String,
    val imdbId: String? = null,
    val tmdbId: Long? = null,
)

data class AnimeThemePreview(
    val slug: String,
    val type: String,
    val songTitle: String,
    val videoUrl: String,
)

/**
 * Deep metadata hydration engine for TV Series and Anime details.
 * Never generates synthetic/dummy `1..12` episode lists — hydrates only real episode records from:
 * - Series & Multi-Season Anime: TMDB (`/tv/{id}` + `/tv/{id}/season/{n}` when configured) ->
 *   Cinemeta `/meta/series/{imdbId}.json` -> TVmaze `/lookup/shows?imdb=...` -> IMDb GraphQL
 * - Single-Cour Anime fallback: Paginated Jikan v4 (`/v4/anime/{malId}/episodes`) -> Kitsu (`/api/edge/anime/{id}/episodes`)
 */
class DeepMetadataHydrator(
    private val httpClient: OkHttpClient,
    private val moshi: Moshi,
    private val cinemetaRepository: CinemetaRepository? = null,
    private val tvMazeApi: TvMazeApi? = null,
    private val tmdbApi: TmdbApi? = null,
    private val isTmdbConfigured: suspend () -> Boolean = { false },
    private val imdbGraphQlUrl: String = IMDB_GRAPHQL_URL,
    private val jikanBaseUrl: String = JIKAN_BASE_URL,
    private val kitsuBaseUrl: String = KITSU_BASE_URL,
    private val animeThemesBaseUrl: String = ANIME_THEMES_BASE_URL,
) {
    private val imdbResponseAdapter by lazy { moshi.adapter(ImdbGraphQlResponseDto::class.java) }
    private val jikanEpisodesAdapter by lazy { moshi.adapter(JikanEpisodesResponseDto::class.java) }
    private val kitsuAnimeSearchAdapter by lazy { moshi.adapter(KitsuAnimeSearchResponseDto::class.java) }
    private val kitsuEpisodesAdapter by lazy { moshi.adapter(KitsuEpisodesResponseDto::class.java) }
    private val animeThemesAdapter by lazy { moshi.adapter(AnimeThemesResponseDto::class.java) }
    private val imdbRequestAdapter by lazy { moshi.adapter(ImdbGraphQlRequestDto::class.java) }

    /**
     * Hydrates real seasons and episodes for a TV series or multi-season anime.
     * Cascade: TMDB (when configured) -> Cinemeta -> TVmaze IMDb/title lookup -> IMDb GraphQL.
     */
    suspend fun hydrateSeriesSeasons(
        imdbId: String?,
        title: String?,
        tmdbId: Long? = null,
    ): HydratedSeriesSeasons? = withContext(Dispatchers.IO) {
        val cleanImdb = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }

        // 1. TMDB /tv/{tmdbId} + /tv/{tmdbId}/season/{n} (when API key or proxy is configured)
        if (tmdbApi != null && tmdbId != null && tmdbId > 0L) {
            val configured = runCatching { isTmdbConfigured() }.getOrDefault(false)
            if (configured) {
                val tmdbResult = hydrateFromTmdb(tmdbId)
                if (tmdbResult != null) return@withContext tmdbResult
            }
        }

        // 2. Cinemeta /meta/series/{imdbId}.json (keyless, returns full real season/episode list)
        if (cleanImdb != null && cinemetaRepository != null) {
            val cinemetaDetails = runCatching {
                withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                    cinemetaRepository.getDetails(cleanImdb, isSeries = true)
                }
            }.getOrNull()
            if (cinemetaDetails != null && cinemetaDetails.seasons.isNotEmpty()) {
                val map = linkedMapOf<Int, List<TvEpisode>>()
                for (season in cinemetaDetails.seasons) {
                    val eps = runCatching {
                        cinemetaRepository.getSeasonEpisodes(cleanImdb, season.seasonNumber)
                    }.getOrDefault(emptyList())
                    if (eps.isNotEmpty()) {
                        map[season.seasonNumber] = eps
                    }
                }
                if (map.isNotEmpty()) {
                    return@withContext HydratedSeriesSeasons(
                        seasons = cinemetaDetails.seasons.filter { it.seasonNumber in map.keys },
                        episodesBySeason = map,
                        source = "cinemeta",
                        tmdbId = tmdbId,
                    )
                }
            }
        }

        // 3. TVmaze /lookup/shows?imdb=... -> /shows/{id}/episodes
        if (tvMazeApi != null) {
            val tvMazeResult = hydrateFromTvMaze(cleanImdb, title)
            if (tvMazeResult != null) return@withContext tvMazeResult
        }

        // 4. IMDb GraphQL fallback (POST https://graphql.imdb.com/)
        if (cleanImdb != null) {
            val imdbResult = hydrateFromImdbGraphQl(cleanImdb)
            if (imdbResult != null) return@withContext imdbResult
        }

        null
    }

    /**
     * Hydrates real seasons and per-season episodes for an anime using cross-ID mapping
     * (e.g. One Piece AniList 21 -> IMDb tt0388629 / TMDB 37854 -> real Seasons 1–22 with real titles,
     * overviews, air dates, runtimes, and 16:9 stills).
     */
    suspend fun hydrateAnimeSeasons(
        anilistId: Int,
        malId: Int?,
        title: String?,
        imdbId: String? = null,
        tmdbId: Long? = null,
    ): HydratedAnimeSeasons? = withContext(Dispatchers.IO) {
        val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
            ?: malId?.let { AnimeIdMappingRepository.findByMalId(it) }
        val resolvedImdb = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?: mapping?.imdbId
        val resolvedTmdb = tmdbId?.takeIf { it > 0L } ?: mapping?.tmdbId?.toLong()
        val resolvedTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: mapping?.canonicalTitle

        val seriesSeasons = hydrateSeriesSeasons(
            imdbId = resolvedImdb,
            title = resolvedTitle,
            tmdbId = resolvedTmdb,
        ) ?: return@withContext null

        if (seriesSeasons.seasons.isEmpty()) return@withContext null

        val animeEpisodesBySeason = linkedMapOf<Int, List<AnimeEpisode>>()
        seriesSeasons.episodesBySeason.forEach { (seasonNum, tvEpisodes) ->
            animeEpisodesBySeason[seasonNum] = tvEpisodes.map { ep ->
                ep.toAnimeEpisode(
                    anilistId = anilistId,
                    imdbId = resolvedImdb,
                )
            }
        }
        HydratedAnimeSeasons(
            seasons = seriesSeasons.seasons,
            episodesBySeason = animeEpisodesBySeason,
            source = seriesSeasons.source,
            imdbId = resolvedImdb,
            tmdbId = seriesSeasons.tmdbId ?: resolvedTmdb,
        )
    }

    /**
     * On-demand fetch for a specific season's real episodes (used when tapping Season N on TMDB/Cinemeta).
     */
    suspend fun hydrateAnimeSeasonEpisodes(
        tmdbId: Long?,
        imdbId: String?,
        anilistId: Int,
        seasonNumber: Int,
    ): List<AnimeEpisode> = withContext(Dispatchers.IO) {
        if (seasonNumber <= 0) return@withContext emptyList()
        val tvEpisodes = hydrateTmdbSeasonEpisodes(tmdbId, seasonNumber)
            .ifEmpty {
                val cleanImdb = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
                if (cleanImdb != null && cinemetaRepository != null) {
                    runCatching {
                        withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                            cinemetaRepository.getSeasonEpisodes(cleanImdb, seasonNumber)
                        }
                    }.getOrNull().orEmpty()
                } else {
                    emptyList()
                }
            }
        tvEpisodes.map { ep ->
            ep.toAnimeEpisode(anilistId = anilistId, imdbId = imdbId)
        }
    }

    suspend fun hydrateTmdbSeasonEpisodes(
        tmdbId: Long?,
        seasonNumber: Int,
    ): List<TvEpisode> = withContext(Dispatchers.IO) {
        val api = tmdbApi ?: return@withContext emptyList()
        if (tmdbId == null || tmdbId <= 0L || seasonNumber <= 0) return@withContext emptyList()
        if (!runCatching { isTmdbConfigured() }.getOrDefault(false)) return@withContext emptyList()
        runCatching {
            withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                api.getTvSeasonDetails(tmdbId, seasonNumber).episodes
                    .mapNotNull { it.toTvEpisodeOrNull(fallbackSeason = seasonNumber) }
                    .sortedBy { it.episodeNumber }
            }
        }.getOrNull().orEmpty()
    }

    private suspend fun hydrateFromTmdb(tmdbId: Long): HydratedSeriesSeasons? {
        val api = tmdbApi ?: return null
        val details = runCatching {
            withTimeoutOrNull(HYDRATION_TIMEOUT_MS) { api.getTvDetails(tmdbId) }
        }.getOrNull() ?: return null

        val realSeasons = details.seasons
            .filter { it.seasonNumber > 0 && it.episodeCount > 0 }
            .sortedBy { it.seasonNumber }
            .map { s ->
                TvSeasonSummary(
                    seasonNumber = s.seasonNumber,
                    name = s.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Season ${s.seasonNumber}",
                    episodeCount = s.episodeCount,
                    airDate = s.airDate?.takeIf { it.isNotBlank() },
                    posterUrl = s.posterPath?.takeIf { it.isNotBlank() }?.let { "$TMDB_IMAGE_BASE$it" },
                    overview = s.overview.orEmpty().trim(),
                )
            }
        if (realSeasons.isEmpty()) return null

        val firstSeason = realSeasons.first().seasonNumber
        val firstSeasonEpisodes = runCatching {
            withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                api.getTvSeasonDetails(tmdbId, firstSeason).episodes
                    .mapNotNull { it.toTvEpisodeOrNull(fallbackSeason = firstSeason) }
                    .sortedBy { it.episodeNumber }
            }
        }.getOrNull().orEmpty()
        if (firstSeasonEpisodes.isEmpty()) return null

        return HydratedSeriesSeasons(
            seasons = realSeasons,
            episodesBySeason = mapOf(firstSeason to firstSeasonEpisodes),
            source = "tmdb",
            tmdbId = tmdbId,
        )
    }

    private fun TvEpisode.toAnimeEpisode(
        anilistId: Int,
        imdbId: String?,
    ): AnimeEpisode {
        val idPrefix = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?: anilistId.toString()
        return AnimeEpisode(
            episodeId = "$idPrefix:$seasonNumber:$episodeNumber",
            number = episodeNumber,
            title = title,
            thumbnailUrl = stillUrl,
            overview = overview,
            airDate = airDate,
            runtimeMinutes = runtimeMinutes,
            seasonNumber = seasonNumber,
            seasonEpisodeNumber = episodeNumber,
            isFiller = false,
            hasSub = true,
            hasDub = false,
            hasHindiDub = false,
        )
    }

    private fun TmdbEpisodeDto.toTvEpisodeOrNull(fallbackSeason: Int): TvEpisode? {
        val s = seasonNumber.takeIf { it > 0 } ?: fallbackSeason
        val e = episodeNumber
        if (s <= 0 || e <= 0) return null
        return TvEpisode(
            seasonNumber = s,
            episodeNumber = e,
            title = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode $e",
            overview = overview.orEmpty().trim(),
            stillUrl = stillPath?.takeIf { it.isNotBlank() }?.let { "$TMDB_STILL_BASE$it" },
            airDate = airDate?.takeIf { it.isNotBlank() },
            runtimeMinutes = runtime?.takeIf { it > 0 },
            rating = voteAverage?.takeIf { it > 0.0 },
        )
    }

    private suspend fun hydrateFromTvMaze(
        imdbId: String?,
        title: String?,
    ): HydratedSeriesSeasons? {
        val api = tvMazeApi ?: return null
        val showId = runCatching {
            if (imdbId != null) {
                api.lookupShowByImdb(imdbId).id
            } else {
                null
            }
        }.getOrNull() ?: runCatching {
            val query = title?.trim()?.takeIf { it.isNotEmpty() } ?: return@runCatching null
            api.searchShows(query)
                .mapNotNull { it.show }
                .firstOrNull { it.name.equals(query, ignoreCase = true) }
                ?.id
        }.getOrNull() ?: return null

        val allEpisodes = runCatching {
            api.getEpisodes(showId).mapNotNull { it.toTvEpisodeOrNull() }
        }.getOrDefault(emptyList())

        if (allEpisodes.isEmpty()) return null
        return groupIntoHydratedSeasons(allEpisodes, source = "tvmaze")
    }

    internal suspend fun hydrateFromImdbGraphQl(imdbId: String): HydratedSeriesSeasons? =
        withContext(Dispatchers.IO) {
            if (!IMDB_ID_REGEX.matches(imdbId)) return@withContext null
            runCatching {
                val payload = imdbRequestAdapter.toJson(
                    ImdbGraphQlRequestDto(
                        query = IMDB_EPISODES_GRAPHQL_QUERY,
                        variables = mapOf("id" to imdbId),
                    ),
                )
                val request = Request.Builder()
                    .url(imdbGraphQlUrl)
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .build()

                withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                    httpClient.newCall(request).awaitCancellable().use { response ->
                        if (!response.isSuccessful) return@use null
                        val body = response.body?.string().orEmpty()
                        if (body.isBlank()) return@use null
                        parseImdbGraphQlResponse(body)
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                AppLogger.w("DeepMetadataHydrator", "IMDb GraphQL hydration failed for $imdbId", err)
            }.getOrNull()
        }

    internal fun parseImdbGraphQlResponse(jsonBody: String): HydratedSeriesSeasons? {
        val parsed = runCatching { imdbResponseAdapter.fromJson(jsonBody) }.getOrNull() ?: return null
        val edges = parsed.data?.title?.episodes?.episodes?.edges.orEmpty()
        val episodes = edges.mapNotNull { edge ->
            val node = edge.node ?: return@mapNotNull null
            val epNum = node.series?.episodeNumber ?: return@mapNotNull null
            val s = epNum.seasonNumber ?: return@mapNotNull null
            val e = epNum.episodeNumber ?: return@mapNotNull null
            if (s <= 0 || e <= 0) return@mapNotNull null
            TvEpisode(
                seasonNumber = s,
                episodeNumber = e,
                title = node.titleText?.text?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode $e",
                overview = node.plot?.plotText?.plainText.orEmpty().trim(),
                stillUrl = UrlSecurity.sanitizeHttpsUrlOrNull(node.primaryImage?.url),
                airDate = null,
                runtimeMinutes = null,
                rating = node.ratingsSummary?.aggregateRating?.takeIf { it > 0.0 },
                imdbRating = node.ratingsSummary?.aggregateRating?.takeIf { it > 0.0 },
            )
        }
        if (episodes.isEmpty()) return null
        return groupIntoHydratedSeasons(episodes, source = "imdb_graphql")
    }

    /**
     * Paginates real anime episodes from Jikan v4 (when `malId` is available) and falls back to Kitsu,
     * with a deterministic numbered episode list fallback when a valid [knownEpisodeCount] (or mapped count) exists.
     */
    suspend fun hydrateAnimeEpisodes(
        anilistId: Int,
        malId: Int?,
        title: String?,
        maxPages: Int = MAX_EPISODE_PAGES,
        knownEpisodeCount: Int? = null,
    ): List<AnimeEpisode> = withContext(Dispatchers.IO) {
        if (anilistId <= 0) return@withContext emptyList()
        val mapping = AnimeIdMappingRepository.findByAnilistId(anilistId)
            ?: malId?.let { AnimeIdMappingRepository.findByMalId(it) }
        val effectiveMalId = malId?.takeIf { it > 0 } ?: mapping?.malId?.takeIf { it > 0 }
        val effectiveTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: mapping?.canonicalTitle
        val effectiveCount = knownEpisodeCount?.takeIf { it > 0 } ?: mapping?.knownEpisodeCount?.takeIf { it > 0 }

        if (effectiveMalId != null) {
            val fromJikan = fetchPaginatedJikanEpisodes(malId = effectiveMalId, maxPages = maxPages)
            if (fromJikan.isNotEmpty()) return@withContext fromJikan
        }

        if (!effectiveTitle.isNullOrBlank()) {
            val fromKitsu = fetchPaginatedKitsuEpisodes(title = effectiveTitle, anilistId = anilistId, maxPages = maxPages)
            if (fromKitsu.isNotEmpty()) return@withContext fromKitsu
        }

        if (effectiveCount != null && effectiveCount > 0) {
            return@withContext (1..effectiveCount).map { epNum ->
                AnimeEpisode(
                    episodeId = "$anilistId:1:$epNum",
                    number = epNum,
                    title = "Episode $epNum",
                )
            }
        }

        emptyList()
    }

    internal suspend fun fetchPaginatedJikanEpisodes(
        malId: Int,
        maxPages: Int = MAX_EPISODE_PAGES,
    ): List<AnimeEpisode> = withContext(Dispatchers.IO) {
        val collected = mutableListOf<AnimeEpisode>()
        var page = 1
        while (page <= maxPages) {
            val url = "${jikanBaseUrl.trimEnd('/')}/anime/$malId/episodes?page=$page"
            val pageDto = runCatching {
                val request = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .build()
                withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                    httpClient.newCall(request).awaitCancellable().use { response ->
                        if (!response.isSuccessful) return@use null
                        val body = response.body?.string().orEmpty()
                        if (body.isBlank()) null else jikanEpisodesAdapter.fromJson(body)
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: break

            val items = pageDto.data.orEmpty()
            if (items.isEmpty()) break
            items.forEach { ep ->
                val num = ep.malId ?: return@forEach
                if (num <= 0) return@forEach
                collected += AnimeEpisode(
                    episodeId = "jikan-$malId-ep-$num",
                    number = num,
                    title = ep.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode $num",
                    airDate = ep.aired?.trim()?.take(10)?.takeIf { it.isNotBlank() },
                    isFiller = ep.filler == true,
                )
            }
            if (pageDto.pagination?.hasNextPage != true) break
            page++
        }
        collected.distinctBy { it.number }.sortedBy { it.number }
    }

    internal suspend fun fetchPaginatedKitsuEpisodes(
        title: String,
        anilistId: Int,
        maxPages: Int = MAX_EPISODE_PAGES,
    ): List<AnimeEpisode> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(title, "UTF-8")
        val searchUrl = "${kitsuBaseUrl.trimEnd('/')}/anime?filter[text]=$encoded&page[limit]=5"
        val kitsuId = runCatching {
            val req = Request.Builder()
                .url(searchUrl)
                .get()
                .header("Accept", "application/vnd.api+json")
                .header("User-Agent", USER_AGENT)
                .build()
            withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                httpClient.newCall(req).awaitCancellable().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    val parsed = if (body.isBlank()) null else kitsuAnimeSearchAdapter.fromJson(body)
                    val candidates = parsed?.data.orEmpty()
                    candidates.firstOrNull {
                        it.attributes?.canonicalTitle.equals(title, ignoreCase = true)
                    }?.id ?: candidates.firstOrNull()?.id
                }
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return@withContext emptyList()

        val collected = mutableListOf<AnimeEpisode>()
        val pageLimit = 20
        for (pageIndex in 0 until maxPages) {
            val offset = pageIndex * pageLimit
            val epUrl = "${kitsuBaseUrl.trimEnd('/')}/anime/$kitsuId/episodes?page[limit]=$pageLimit&page[offset]=$offset"
            val pageDto = runCatching {
                val req = Request.Builder()
                    .url(epUrl)
                    .get()
                    .header("Accept", "application/vnd.api+json")
                    .header("User-Agent", USER_AGENT)
                    .build()
                withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                    httpClient.newCall(req).awaitCancellable().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body?.string().orEmpty()
                        if (body.isBlank()) null else kitsuEpisodesAdapter.fromJson(body)
                    }
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: break

            val items = pageDto.data.orEmpty()
            if (items.isEmpty()) break
            items.forEach { ep ->
                val attrs = ep.attributes ?: return@forEach
                val num = attrs.number ?: return@forEach
                if (num <= 0) return@forEach
                collected += AnimeEpisode(
                    episodeId = "kitsu-$anilistId-ep-$num",
                    number = num,
                    title = attrs.canonicalTitle?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode $num",
                    thumbnailUrl = UrlSecurity.sanitizeHttpsUrlOrNull(attrs.thumbnail?.original),
                    overview = attrs.synopsis.orEmpty().trim(),
                    airDate = attrs.airdate?.trim()?.takeIf { it.isNotBlank() },
                    runtimeMinutes = attrs.length?.takeIf { it > 0 },
                )
            }
            if (items.size < pageLimit || pageDto.links?.next.isNullOrBlank()) break
        }
        collected.distinctBy { it.number }.sortedBy { it.number }
    }

    /**
     * Fetches official OP/ED theme previews for an AniList anime from `api.animethemes.moe`.
     */
    suspend fun fetchAnimeThemePreviews(anilistId: Int): List<AnimeThemePreview> =
        withContext(Dispatchers.IO) {
            if (anilistId <= 0) return@withContext emptyList()
            val url = "${animeThemesBaseUrl.trimEnd('/')}/anime" +
                "?filter[has]=resources&filter[site]=AniList&filter[external_id]=$anilistId" +
                "&include=animethemes.animethemeentries.videos,animethemes.song"
            runCatching {
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .build()
                withTimeoutOrNull(HYDRATION_TIMEOUT_MS) {
                    httpClient.newCall(req).awaitCancellable().use { resp ->
                        if (!resp.isSuccessful) return@use emptyList()
                        val body = resp.body?.string().orEmpty()
                        if (body.isBlank()) return@use emptyList()
                        parseAnimeThemesResponse(body)
                    }
                }.orEmpty()
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
        }

    internal fun parseAnimeThemesResponse(jsonBody: String): List<AnimeThemePreview> {
        val parsed = runCatching { animeThemesAdapter.fromJson(jsonBody) }.getOrNull() ?: return emptyList()
        val anime = parsed.anime.orEmpty().firstOrNull() ?: return emptyList()
        return anime.animethemes.orEmpty().mapNotNull { theme ->
            val videoUrl = theme.animethemeentries.orEmpty()
                .flatMap { it.videos.orEmpty() }
                .mapNotNull { UrlSecurity.sanitizeHttpsUrlOrNull(it.link) }
                .firstOrNull()
                ?: return@mapNotNull null
            val slug = theme.slug?.trim().orEmpty().ifBlank { theme.type?.trim().orEmpty().ifBlank { "Theme" } }
            val type = theme.type?.trim()?.uppercase(Locale.US).orEmpty().ifBlank { "OP" }
            val songTitle = theme.song?.title?.trim().orEmpty().ifBlank { slug }
            AnimeThemePreview(
                slug = slug,
                type = type,
                songTitle = songTitle,
                videoUrl = videoUrl,
            )
        }.distinctBy { it.videoUrl }.take(8)
    }

    private fun groupIntoHydratedSeasons(
        episodes: List<TvEpisode>,
        source: String,
    ): HydratedSeriesSeasons {
        val grouped = episodes
            .sortedWith(compareBy<TvEpisode> { it.seasonNumber }.thenBy { it.episodeNumber })
            .groupBy { it.seasonNumber }
        val seasons = grouped.keys.sorted().map { seasonNum ->
            val eps = grouped[seasonNum].orEmpty()
            TvSeasonSummary(
                seasonNumber = seasonNum,
                name = "Season $seasonNum",
                episodeCount = eps.size,
                airDate = eps.firstOrNull()?.airDate,
            )
        }
        return HydratedSeriesSeasons(
            seasons = seasons,
            episodesBySeason = grouped,
            source = source,
        )
    }

    private fun TvMazeEpisodeDto.toTvEpisodeOrNull(): TvEpisode? {
        val s = season
        val e = number ?: return null
        if (s <= 0 || e <= 0) return null
        return TvEpisode(
            seasonNumber = s,
            episodeNumber = e,
            title = name?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode $e",
            overview = summary.orEmpty().replace(HTML_TAG_REGEX, " ").replace(WHITESPACE_REGEX, " ").trim(),
            stillUrl = UrlSecurity.sanitizeHttpsUrlOrNull(image?.medium ?: image?.original),
            airDate = airdate,
            runtimeMinutes = runtime,
        )
    }

    companion object {
        const val IMDB_GRAPHQL_URL = "https://graphql.imdb.com/"
        const val JIKAN_BASE_URL = "https://api.jikan.moe/v4"
        const val KITSU_BASE_URL = "https://kitsu.io/api/edge"
        const val ANIME_THEMES_BASE_URL = "https://api.animethemes.moe"
        const val MAX_EPISODE_PAGES = 5
        private const val HYDRATION_TIMEOUT_MS = 6_000L
        private const val TMDB_IMAGE_BASE = "https://image.tmdb.org/t/p/w500"
        private const val TMDB_STILL_BASE = "https://image.tmdb.org/t/p/w780"

        private const val USER_AGENT = "OmniStream/1.0 (Android)"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val IMDB_ID_REGEX = Regex("^tt\\d{5,12}$", RegexOption.IGNORE_CASE)
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val WHITESPACE_REGEX = Regex("\\s+")

        private const val IMDB_EPISODES_GRAPHQL_QUERY = """
            query TitleEpisodes(${"$"}id: ID!) {
              title(id: ${"$"}id) {
                episodes {
                  seasons { number }
                  episodes(first: 250) {
                    edges {
                      node {
                        id
                        titleText { text }
                        series { episodeNumber { seasonNumber episodeNumber } }
                        plot { plotText { plainText } }
                        primaryImage { url }
                        ratingsSummary { aggregateRating }
                      }
                    }
                  }
                }
              }
            }
        """
    }
}

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlRequestDto(
    @Json(name = "query") val query: String,
    @Json(name = "variables") val variables: Map<String, String>,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlResponseDto(
    @Json(name = "data") val data: ImdbGraphQlDataDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlDataDto(
    @Json(name = "title") val title: ImdbGraphQlTitleDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlTitleDto(
    @Json(name = "episodes") val episodes: ImdbGraphQlEpisodesContainerDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlEpisodesContainerDto(
    @Json(name = "episodes") val episodes: ImdbGraphQlEpisodeConnectionDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlEpisodeConnectionDto(
    @Json(name = "edges") val edges: List<ImdbGraphQlEpisodeEdgeDto>? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlEpisodeEdgeDto(
    @Json(name = "node") val node: ImdbGraphQlEpisodeNodeDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlEpisodeNodeDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "titleText") val titleText: ImdbGraphQlTextDto? = null,
    @Json(name = "series") val series: ImdbGraphQlSeriesRefDto? = null,
    @Json(name = "plot") val plot: ImdbGraphQlPlotDto? = null,
    @Json(name = "primaryImage") val primaryImage: ImdbGraphQlImageDto? = null,
    @Json(name = "ratingsSummary") val ratingsSummary: ImdbGraphQlRatingDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlTextDto(
    @Json(name = "text") val text: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlSeriesRefDto(
    @Json(name = "episodeNumber") val episodeNumber: ImdbGraphQlEpisodeNumberDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlEpisodeNumberDto(
    @Json(name = "seasonNumber") val seasonNumber: Int? = null,
    @Json(name = "episodeNumber") val episodeNumber: Int? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlPlotDto(
    @Json(name = "plotText") val plotText: ImdbGraphQlPlainTextDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlPlainTextDto(
    @Json(name = "plainText") val plainText: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlImageDto(
    @Json(name = "url") val url: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class ImdbGraphQlRatingDto(
    @Json(name = "aggregateRating") val aggregateRating: Double? = null,
)

@JsonClass(generateAdapter = true)
internal data class JikanEpisodesResponseDto(
    @Json(name = "data") val data: List<JikanEpisodeDto>? = null,
    @Json(name = "pagination") val pagination: JikanPaginationDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class JikanEpisodeDto(
    @Json(name = "mal_id") val malId: Int? = null,
    @Json(name = "title") val title: String? = null,
    @Json(name = "aired") val aired: String? = null,
    @Json(name = "filler") val filler: Boolean? = null,
)

@JsonClass(generateAdapter = true)
internal data class JikanPaginationDto(
    @Json(name = "has_next_page") val hasNextPage: Boolean? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuAnimeSearchResponseDto(
    @Json(name = "data") val data: List<KitsuAnimeItemDto>? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuAnimeItemDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "attributes") val attributes: KitsuAnimeAttributesDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuAnimeAttributesDto(
    @Json(name = "canonicalTitle") val canonicalTitle: String? = null,
    @Json(name = "synopsis") val synopsis: String? = null,
    @Json(name = "startDate") val startDate: String? = null,
    @Json(name = "averageRating") val averageRating: String? = null,
    @Json(name = "posterImage") val posterImage: KitsuImageDto? = null,
    @Json(name = "coverImage") val coverImage: KitsuImageDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuImageDto(
    @Json(name = "medium") val medium: String? = null,
    @Json(name = "large") val large: String? = null,
    @Json(name = "original") val original: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuEpisodesResponseDto(
    @Json(name = "data") val data: List<KitsuEpisodeItemDto>? = null,
    @Json(name = "links") val links: KitsuLinksDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuEpisodeItemDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "attributes") val attributes: KitsuEpisodeAttributesDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuEpisodeAttributesDto(
    @Json(name = "number") val number: Int? = null,
    @Json(name = "canonicalTitle") val canonicalTitle: String? = null,
    @Json(name = "synopsis") val synopsis: String? = null,
    @Json(name = "airdate") val airdate: String? = null,
    @Json(name = "length") val length: Int? = null,
    @Json(name = "thumbnail") val thumbnail: KitsuImageDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class KitsuLinksDto(
    @Json(name = "next") val next: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class AnimeThemesResponseDto(
    @Json(name = "anime") val anime: List<AnimeThemesAnimeDto>? = null,
)

@JsonClass(generateAdapter = true)
internal data class AnimeThemesAnimeDto(
    @Json(name = "animethemes") val animethemes: List<AnimeThemesThemeDto>? = null,
)

@JsonClass(generateAdapter = true)
internal data class AnimeThemesThemeDto(
    @Json(name = "type") val type: String? = null,
    @Json(name = "slug") val slug: String? = null,
    @Json(name = "song") val song: AnimeThemesSongDto? = null,
    @Json(name = "animethemeentries") val animethemeentries: List<AnimeThemesEntryDto>? = null,
)

@JsonClass(generateAdapter = true)
internal data class AnimeThemesSongDto(
    @Json(name = "title") val title: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class AnimeThemesEntryDto(
    @Json(name = "videos") val videos: List<AnimeThemesVideoDto>? = null,
)

@JsonClass(generateAdapter = true)
internal data class AnimeThemesVideoDto(
    @Json(name = "link") val link: String? = null,
)
