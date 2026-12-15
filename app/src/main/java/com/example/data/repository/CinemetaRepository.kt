package com.example.data.repository

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.api.CinemetaApi
import com.example.data.remote.dto.CinemetaMetaDto
import com.example.domain.model.CastMember
import com.example.domain.model.MediaDetails
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.MultiSourceRatings
import com.example.domain.model.TvEpisode
import com.example.domain.model.TvSeasonSummary
import java.net.URLEncoder
import java.util.Locale

/**
 * Keyless default Movies & TV Series discovery repository powered by Stremio Cinemeta
 * (`https://v3-cinemeta.strem.io`), with automatic fallback to `https://cinemeta-live.strem.io`
 * when IMDb ratings or live metadata are missing.
 *
 * Strictly enforces HTTPS-only image URLs and filters out adult/NSFW entries.
 */
class CinemetaRepository(
    private val primaryApi: CinemetaApi,
    private val liveApi: CinemetaApi? = null,
) {
    private val imdbToTmdbCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    suspend fun getTopMovies(limit: Int = 24): List<MediaItem> = runCatching {
        primaryApi.getTopMovies().metas
            .filterNot(::isAdultMeta)
            .mapNotNull { it.toMediaItem(MediaSource.CINEMETA_MOVIE) }
            .distinctBy { it.mediaKey }
            .take(limit)
    }.getOrElse { err ->
        AppLogger.w("CinemetaRepository", "Top movies fetch failed", err)
        emptyList()
    }

    suspend fun getTopSeries(limit: Int = 24): List<MediaItem> = runCatching {
        primaryApi.getTopSeries().metas
            .filterNot(::isAdultMeta)
            .mapNotNull { it.toMediaItem(MediaSource.CINEMETA_SERIES) }
            .distinctBy { it.mediaKey }
            .take(limit)
    }.getOrElse { err ->
        AppLogger.w("CinemetaRepository", "Top series fetch failed", err)
        emptyList()
    }

    suspend fun search(
        query: String,
        isSeries: Boolean,
        limit: Int = 24,
    ): List<MediaItem> {
        val clean = query.trim()
        if (clean.isBlank()) return emptyList()
        val type = if (isSeries) "series" else "movie"
        val source = if (isSeries) MediaSource.CINEMETA_SERIES else MediaSource.CINEMETA_MOVIE
        val encoded = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")

        val primary = runCatching {
            primaryApi.searchCatalog(type, encoded).metas
                .filterNot(::isAdultMeta)
                .mapNotNull { it.toMediaItem(source) }
                .distinctBy { it.mediaKey }
                .take(limit)
        }.getOrElse { err ->
            AppLogger.w("CinemetaRepository", "Primary Cinemeta search failed for $clean", err)
            emptyList()
        }
        val live = liveApi ?: return primary
        if (primary.isNotEmpty()) return primary

        return runCatching {
            live.searchCatalog(type, encoded).metas
                .filterNot(::isAdultMeta)
                .mapNotNull { it.toMediaItem(source) }
                .distinctBy { it.mediaKey }
                .take(limit)
        }.getOrDefault(emptyList())
    }

    suspend fun getDetails(
        imdbId: String,
        isSeries: Boolean,
    ): MediaDetails? {
        val cleanId = imdbId.trim()
        if (!cleanId.startsWith("tt", ignoreCase = true)) return null
        val type = if (isSeries) "series" else "movie"
        val source = if (isSeries) MediaSource.CINEMETA_SERIES else MediaSource.CINEMETA_MOVIE

        var primaryMeta = runCatching {
            primaryApi.getMeta(type, cleanId).meta
        }.getOrNull()?.takeUnless(::isAdultMeta)

        val missingRating = primaryMeta?.imdbRating?.toDoubleOrNull() == null
        val missingVideos = isSeries && primaryMeta?.videos.isNullOrEmpty()
        val live = liveApi
        if ((primaryMeta == null || missingRating || missingVideos) && live != null) {
            val liveMeta = runCatching {
                live.getMeta(type, cleanId).meta
            }.getOrNull()?.takeUnless(::isAdultMeta)
            if (liveMeta != null) {
                primaryMeta = if (primaryMeta == null) {
                    liveMeta
                } else {
                    mergeMeta(primaryMeta, liveMeta)
                }
            }
        }

        val resolved = primaryMeta ?: return null
        resolved.moviedbId?.takeIf { it > 0L }?.let { tmdb ->
            imdbToTmdbCache[cleanId.lowercase()] = tmdb.toString()
        }
        return resolved.toMediaDetails(source)
    }

    /**
     * Resolves a numeric TMDB ID from an IMDb ID (`tt...`) using Cinemeta's keyless `moviedb_id` field,
     * caching results in memory so JS scraper plugins receive accurate TMDB IDs without a TMDB API key.
     */
    suspend fun resolveTmdbIdForImdb(
        imdbId: String,
        isSeries: Boolean,
    ): String? {
        val cleanId = imdbId.trim().lowercase()
        if (!cleanId.startsWith("tt")) return null
        imdbToTmdbCache[cleanId]?.let { return it }
        val type = if (isSeries) "series" else "movie"
        val primaryId = runCatching {
            primaryApi.getMeta(type, cleanId).meta?.moviedbId
        }.getOrNull()?.takeIf { it > 0L }
        val resolvedId = primaryId ?: runCatching {
            liveApi?.getMeta(type, cleanId)?.meta?.moviedbId
        }.getOrNull()?.takeIf { it > 0L }
        return resolvedId?.toString()?.also { imdbToTmdbCache[cleanId] = it }
    }

    suspend fun getSeasonEpisodes(
        imdbId: String,
        seasonNumber: Int,
    ): List<TvEpisode> {
        val details = getDetails(imdbId, isSeries = true) ?: return emptyList()
        if (details.initialSeasonEpisodes.any { it.seasonNumber == seasonNumber }) {
            return details.initialSeasonEpisodes.filter { it.seasonNumber == seasonNumber }
        }
        val cleanId = imdbId.trim()
        val meta = runCatching { primaryApi.getMeta("series", cleanId).meta }.getOrNull()
            ?: runCatching { liveApi?.getMeta("series", cleanId)?.meta }.getOrNull()
            ?: return emptyList()
        return extractEpisodesForSeason(meta, seasonNumber)
    }

    suspend fun getOfficialTrailerYoutubeId(
        imdbId: String,
        isSeries: Boolean,
    ): String? {
        val cleanId = imdbId.trim()
        if (!cleanId.startsWith("tt", ignoreCase = true)) return null
        val type = if (isSeries) "series" else "movie"
        val primaryMeta = runCatching { primaryApi.getMeta(type, cleanId).meta }
            .getOrNull()
            ?.takeUnless(::isAdultMeta)
        extractTrailerYoutubeId(primaryMeta)?.let { return it }

        val liveMeta = runCatching { liveApi?.getMeta(type, cleanId)?.meta }
            .getOrNull()
            ?.takeUnless(::isAdultMeta)
        return extractTrailerYoutubeId(liveMeta)
    }

    private fun extractTrailerYoutubeId(meta: CinemetaMetaDto?): String? {
        if (meta == null) return null
        val trailers = meta.trailers.orEmpty()
        val preferredTrailer = trailers.firstOrNull {
            it.type.equals("Trailer", ignoreCase = true) &&
                UrlSecurity.sanitizeYoutubeVideoIdOrNull(it.source) != null
        } ?: trailers.firstOrNull {
            UrlSecurity.sanitizeYoutubeVideoIdOrNull(it.source) != null
        }
        UrlSecurity.sanitizeYoutubeVideoIdOrNull(preferredTrailer?.source)?.let { return it }

        val streamMatch = meta.trailerStreams.orEmpty().firstNotNullOfOrNull {
            UrlSecurity.sanitizeYoutubeVideoIdOrNull(it.ytId)
        }
        return streamMatch
    }

    private fun mergeMeta(base: CinemetaMetaDto, live: CinemetaMetaDto): CinemetaMetaDto =
        base.copy(
            imdbRating = base.imdbRating?.takeIf { it.toDoubleOrNull() != null } ?: live.imdbRating,
            poster = base.poster?.takeIf { it.isNotBlank() } ?: live.poster,
            background = base.background?.takeIf { it.isNotBlank() } ?: live.background,
            logo = base.logo?.takeIf { it.isNotBlank() } ?: live.logo,
            description = base.description?.takeIf { it.isNotBlank() } ?: live.description,
            genres = base.genres?.takeIf { it.isNotEmpty() } ?: live.genres,
            cast = base.cast?.takeIf { it.isNotEmpty() } ?: live.cast,
            videos = base.videos?.takeIf { it.isNotEmpty() } ?: live.videos,
            runtime = base.runtime?.takeIf { it.isNotBlank() } ?: live.runtime,
            trailers = base.trailers?.takeIf { it.isNotEmpty() } ?: live.trailers,
            trailerStreams = base.trailerStreams?.takeIf { it.isNotEmpty() } ?: live.trailerStreams,
        )

    private fun isAdultMeta(meta: CinemetaMetaDto): Boolean {
        val blocked = setOf("adult", "erotica", "erotic", "xxx", "porn", "hentai")
        return meta.genres.orEmpty().any { it.trim().lowercase(Locale.US) in blocked }
    }

    private fun CinemetaMetaDto.toMediaItem(source: MediaSource): MediaItem? {
        val resolvedId = (imdbId ?: id)?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
            ?: return null
        val safeTitle = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parsedYear = extractYear(year ?: releaseInfo)
        val parsedRating = imdbRating?.trim()?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val durationSec = parseRuntimeSeconds(runtime)
        val posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(poster)
        val backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(background) ?: posterUrl
        val typeLabel = if (source.isSeries) "TV Series" else "Movie"
        val subtitle = buildList {
            add(typeLabel)
            parsedYear?.let { add(it) }
            parsedRating?.let { add("★ %.1f".format(Locale.US, it)) }
            language?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it.substringBefore(",")) }
        }.joinToString(" • ")

        return MediaItem(
            exactId = resolvedId,
            source = source,
            title = safeTitle,
            subtitle = subtitle,
            overview = description?.trim().orEmpty(),
            posterUrl = posterUrl,
            backdropUrl = backdropUrl,
            year = parsedYear,
            rating = parsedRating,
            durationSeconds = durationSec,
            originalLanguage = normalizeLanguageCode(language),
        )
    }

    private fun CinemetaMetaDto.toMediaDetails(source: MediaSource): MediaDetails? {
        val item = toMediaItem(source) ?: return null
        val castMembers = cast.orEmpty()
            .filter { it.isNotBlank() }
            .take(15)
            .mapIndexed { idx, actorName ->
                CastMember(
                    id = "cm_cast_${item.exactId}_$idx",
                    name = actorName.trim(),
                    character = "",
                    profileUrl = null,
                )
            }
        val groupedVideos = videos.orEmpty()
            .filter { (it.season ?: 0) > 0 && (it.episode ?: it.number ?: 0) > 0 }
            .groupBy { it.season ?: 1 }
            .toSortedMap()

        val seasons = groupedVideos.map { (seasonNum, eps) ->
            TvSeasonSummary(
                seasonNumber = seasonNum,
                name = "Season $seasonNum",
                episodeCount = eps.size,
                airDate = eps.firstOrNull()?.released?.take(10),
                posterUrl = item.posterUrl,
            )
        }
        val initialSeasonNum = seasons.firstOrNull()?.seasonNumber ?: 1
        val initialEpisodes = extractEpisodesForSeason(this, initialSeasonNum)

        val multiRatings = item.rating?.let { rating ->
            MultiSourceRatings(
                imdbId = item.exactId,
                imdbRating = rating,
            )
        }

        val resolvedLogoUrl = UrlSecurity.sanitizeHttpsUrlOrNull(logo)
            ?: item.exactId.takeIf { it.startsWith("tt", ignoreCase = true) }?.let { id ->
                "https://images.metahub.space/logo/medium/$id/img"
            }

        return MediaDetails(
            item = item,
            imdbId = item.exactId,
            genres = genres.orEmpty().filter { it.isNotBlank() },
            cast = castMembers,
            ratings = multiRatings,
            seasons = seasons,
            initialSeasonEpisodes = initialEpisodes,
            numberOfSeasons = seasons.size.takeIf { it > 0 },
            numberOfEpisodes = groupedVideos.values.sumOf { it.size }.takeIf { it > 0 },
            trailerYoutubeId = extractTrailerYoutubeId(this),
            logoUrl = resolvedLogoUrl,
        )
    }

    private fun extractEpisodesForSeason(meta: CinemetaMetaDto, seasonNumber: Int): List<TvEpisode> =
        meta.videos.orEmpty()
            .filter { (it.season ?: 0) == seasonNumber && (it.episode ?: it.number ?: 0) > 0 }
            .sortedBy { it.episode ?: it.number ?: 0 }
            .map { ep ->
                val epNum = ep.episode ?: ep.number ?: 1
                TvEpisode(
                    seasonNumber = seasonNumber,
                    episodeNumber = epNum,
                    title = (ep.title ?: ep.name)?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode $epNum",
                    overview = (ep.overview ?: ep.description)?.trim().orEmpty(),
                    stillUrl = UrlSecurity.sanitizeHttpsUrlOrNull(ep.thumbnail),
                    runtimeMinutes = parseRuntimeSeconds(meta.runtime)?.let { (it / 60L).toInt() },
                    airDate = ep.released?.take(10),
                )
            }

    private fun extractYear(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return Regex("(19|20)\\d{2}").find(raw)?.value
    }

    private fun parseRuntimeSeconds(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val minutes = Regex("(\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: return null
        return if (minutes in 1L..600L) minutes * 60L else null
    }

    private fun normalizeLanguageCode(raw: String?): String? {
        val first = raw?.substringBefore(",")?.trim()?.lowercase(Locale.US) ?: return null
        return when {
            first.contains("hindi") -> "hi"
            first.contains("english") -> "en"
            first.contains("tamil") -> "ta"
            first.contains("telugu") -> "te"
            first.contains("malayalam") -> "ml"
            first.contains("kannada") -> "kn"
            first.contains("korean") -> "ko"
            first.contains("japanese") -> "ja"
            first.length == 2 -> first
            else -> null
        }
    }
}
