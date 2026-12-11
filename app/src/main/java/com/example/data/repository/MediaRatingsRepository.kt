package com.example.data.repository

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.local.dao.ImdbChartCacheDao
import com.example.data.local.dao.MediaRatingsCacheDao
import com.example.data.local.dao.WatchAvailabilityCacheDao
import com.example.data.local.entity.ImdbChartCacheEntity
import com.example.data.local.entity.MediaRatingsCacheEntity
import com.example.data.local.entity.WatchAvailabilityCacheEntity
import com.example.data.remote.enrichment.EnrichmentProxyClient
import com.example.data.remote.enrichment.EnrichmentProxyResult
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.MultiSourceRatings
import com.example.domain.model.WatchProvider
import com.example.domain.model.WatchProviderCategory
import com.example.domain.model.WatchProvidersInfo
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Room-backed repository for multi-platform ratings (72h TTL), enriched OTT deep-link
 * availability (24h TTL), and curated IMDb Top 250 / Top Rated charts (24h TTL).
 *
 * All proxy calls degrade silently on unconfigured URLs, offline states, or HTTP 429
 * so the UI seamlessly falls back to TMDB data with zero error disruption.
 */
class MediaRatingsRepository(
    private val enrichmentProxyClient: EnrichmentProxyClient,
    private val ratingsCacheDao: MediaRatingsCacheDao,
    private val watchAvailabilityCacheDao: WatchAvailabilityCacheDao,
    private val imdbChartCacheDao: ImdbChartCacheDao,
    private val moshi: Moshi,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val episodeRatingsMapType = Types.newParameterizedType(
        Map::class.java,
        String::class.java,
        Double::class.javaObjectType,
    )
    private val episodeRatingsAdapter by lazy {
        moshi.adapter<Map<String, Double>>(episodeRatingsMapType)
    }
    private val cachedOffersListType = Types.newParameterizedType(
        List::class.java,
        CachedWatchProviderDto::class.java,
    )
    private val cachedOffersAdapter by lazy {
        moshi.adapter<List<CachedWatchProviderDto>>(cachedOffersListType)
    }
    private val cachedChartListType = Types.newParameterizedType(
        List::class.java,
        CachedChartItemDto::class.java,
    )
    private val cachedChartAdapter by lazy {
        moshi.adapter<List<CachedChartItemDto>>(cachedChartListType)
    }

    suspend fun getRatings(
        source: MediaSource,
        tmdbId: Long?,
        imdbId: String? = null,
    ): MultiSourceRatings? = withContext(Dispatchers.IO) {
        if (source != MediaSource.TMDB_MOVIE && source != MediaSource.TMDB_TV) return@withContext null
        val cacheKey = buildRatingsCacheKey(source, tmdbId, imdbId) ?: return@withContext null
        val now = clock()

        val cached = ratingsCacheDao.getByKey(cacheKey)?.takeIf { it.expiresAt > now }
        if (cached != null) {
            return@withContext cached.toDomain()
        }

        when (val result = enrichmentProxyClient.fetchRatings(source, tmdbId, imdbId)) {
            is EnrichmentProxyResult.Success -> {
                val ratings = result.data
                ratingsCacheDao.upsert(
                    MediaRatingsCacheEntity(
                        cacheKey = cacheKey,
                        tmdbId = tmdbId,
                        imdbId = imdbId?.trim()?.takeIf { it.isNotEmpty() },
                        mediaType = source.name,
                        imdbRating = ratings.imdbRating,
                        imdbVotes = ratings.imdbVotes,
                        rottenTomatoesTomatometer = ratings.rottenTomatoesTomatometer,
                        rottenTomatoesAudience = ratings.rottenTomatoesAudience,
                        metacriticScore = ratings.metacriticScore,
                        letterboxdRating = ratings.letterboxdRating,
                        episodeRatingsJson = ratings.episodeImdbRatings
                            .takeIf { it.isNotEmpty() }
                            ?.let { episodeRatingsAdapter.toJson(it) }
                            ?: "{}",
                        cachedAt = now,
                        expiresAt = now + RATINGS_TTL_MS,
                    ),
                )
                ratings
            }

            is EnrichmentProxyResult.RateLimited,
            EnrichmentProxyResult.Unavailable,
            -> null
        }
    }

    suspend fun getWatchAvailability(
        source: MediaSource,
        tmdbId: Long,
        regionCode: String,
        tmdbFallback: WatchProvidersInfo?,
    ): WatchProvidersInfo? = withContext(Dispatchers.IO) {
        val sanitizedFallback = tmdbFallback?.let { sanitizeWatchProvidersInfo(it) }
        if (source != MediaSource.TMDB_MOVIE && source != MediaSource.TMDB_TV) {
            return@withContext sanitizedFallback
        }
        val normalizedRegion = regionCode.trim().uppercase(Locale.US).ifBlank { "IN" }
        val cacheKey = "${source.name}:$tmdbId:$normalizedRegion"
        val now = clock()

        val cached = watchAvailabilityCacheDao.getByKey(cacheKey)?.takeIf { it.expiresAt > now }
        if (cached != null) {
            val fromCache = cached.toDomainOrNull()
            if (fromCache != null && fromCache.providers.isNotEmpty()) {
                return@withContext mergeFallbackLink(fromCache, sanitizedFallback)
            }
        }

        when (val result = enrichmentProxyClient.fetchWatchAvailability(source, tmdbId, normalizedRegion)) {
            is EnrichmentProxyResult.Success -> {
                val sanitized = sanitizeWatchProvidersInfo(result.data)
                if (sanitized.providers.isEmpty()) {
                    return@withContext sanitizedFallback
                }
                val merged = mergeFallbackLink(sanitized, sanitizedFallback)
                val offerDtos = merged.providers.map { p ->
                    CachedWatchProviderDto(
                        id = p.id,
                        name = p.name,
                        logoUrl = p.logoUrl,
                        category = p.category.name,
                        deepLinkUrl = p.deepLinkUrl,
                        priceLabel = p.priceLabel,
                        qualityLabel = p.qualityLabel,
                    )
                }
                watchAvailabilityCacheDao.upsert(
                    WatchAvailabilityCacheEntity(
                        cacheKey = cacheKey,
                        tmdbId = tmdbId,
                        mediaType = source.name,
                        regionCode = merged.regionCode,
                        justWatchLink = merged.justWatchLink,
                        offersJson = cachedOffersAdapter.toJson(offerDtos),
                        cachedAt = now,
                        expiresAt = now + AVAILABILITY_TTL_MS,
                    ),
                )
                merged
            }

            is EnrichmentProxyResult.RateLimited,
            EnrichmentProxyResult.Unavailable,
            -> sanitizedFallback
        }
    }

    suspend fun getImdbTopCharts(
        forceRefresh: Boolean = false,
        tmdbTopRatedFallback: suspend () -> List<MediaItem>,
    ): List<MediaItem> = withContext(Dispatchers.IO) {
        val now = clock()
        if (!forceRefresh) {
            val cached = imdbChartCacheDao.getByKey(IMDB_TOP_CHART_KEY)?.takeIf { it.expiresAt > now }
            if (cached != null) {
                val items = decodeChartItems(cached.payloadJson)
                if (items.isNotEmpty()) return@withContext items
            }
        }

        val resolvedItems = when (val proxyResult = enrichmentProxyClient.fetchImdbTopCharts(limit = 30)) {
            is EnrichmentProxyResult.Success -> proxyResult.data
            is EnrichmentProxyResult.RateLimited,
            EnrichmentProxyResult.Unavailable,
            -> tmdbTopRatedFallback()
        }

        if (resolvedItems.isNotEmpty()) {
            val encoded = cachedChartAdapter.toJson(
                resolvedItems.map { item ->
                    CachedChartItemDto(
                        exactId = item.exactId,
                        source = item.source.name,
                        title = item.title,
                        subtitle = item.subtitle,
                        overview = item.overview,
                        posterUrl = item.posterUrl,
                        backdropUrl = item.backdropUrl,
                        year = item.year,
                        rating = item.rating,
                    )
                },
            )
            imdbChartCacheDao.upsert(
                ImdbChartCacheEntity(
                    chartKey = IMDB_TOP_CHART_KEY,
                    payloadJson = encoded,
                    cachedAt = now,
                    expiresAt = now + IMDB_CHART_TTL_MS,
                ),
            )
        }
        resolvedItems
    }

    suspend fun clearCaches() = withContext(Dispatchers.IO) {
        ratingsCacheDao.clearAll()
        watchAvailabilityCacheDao.clearAll()
        imdbChartCacheDao.clearAll()
    }

    private fun buildRatingsCacheKey(
        source: MediaSource,
        tmdbId: Long?,
        imdbId: String?,
    ): String? {
        if (tmdbId != null && tmdbId > 0L) {
            return "${source.name}:$tmdbId"
        }
        val cleanImdb = imdbId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return "IMDB:$cleanImdb"
    }

    private fun sanitizeWatchProvidersInfo(info: WatchProvidersInfo): WatchProvidersInfo {
        val sanitizedProviders = info.providers.map { p ->
            p.copy(
                logoUrl = UrlSecurity.sanitizeHttpsUrlOrNull(p.logoUrl),
                deepLinkUrl = UrlSecurity.sanitizeOttDeepLinkOrNull(p.deepLinkUrl),
            )
        }
        return info.copy(
            justWatchLink = UrlSecurity.sanitizeOttDeepLinkOrNull(info.justWatchLink),
            providers = sanitizedProviders,
            isEnrichedDeepLinks = sanitizedProviders.any { it.deepLinkUrl != null },
        )
    }

    private fun mergeFallbackLink(
        primary: WatchProvidersInfo,
        fallback: WatchProvidersInfo?,
    ): WatchProvidersInfo {
        val safeLink = primary.justWatchLink ?: fallback?.justWatchLink
        return primary.copy(justWatchLink = safeLink)
    }

    private fun MediaRatingsCacheEntity.toDomain(): MultiSourceRatings {
        val epMap = episodeRatingsJson.takeIf { it.isNotBlank() && it != "{}" }?.let { json ->
            try {
                episodeRatingsAdapter.fromJson(json).orEmpty()
            } catch (e: Exception) {
                AppLogger.d("MediaRatingsRepo", "Failed decoding episode ratings JSON: ${e.message}")
                emptyMap()
            }
        }.orEmpty()
        return MultiSourceRatings(
            imdbId = imdbId,
            imdbRating = imdbRating,
            imdbVotes = imdbVotes,
            rottenTomatoesTomatometer = rottenTomatoesTomatometer,
            rottenTomatoesAudience = rottenTomatoesAudience,
            metacriticScore = metacriticScore,
            letterboxdRating = letterboxdRating,
            episodeImdbRatings = epMap,
        )
    }

    private fun WatchAvailabilityCacheEntity.toDomainOrNull(): WatchProvidersInfo? {
        return try {
            val dtos = cachedOffersAdapter.fromJson(offersJson).orEmpty()
            val providers = dtos.map { dto ->
                val category = runCatching { WatchProviderCategory.valueOf(dto.category) }
                    .getOrDefault(WatchProviderCategory.STREAM)
                WatchProvider(
                    id = dto.id,
                    name = dto.name,
                    logoUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.logoUrl),
                    category = category,
                    deepLinkUrl = UrlSecurity.sanitizeOttDeepLinkOrNull(dto.deepLinkUrl),
                    priceLabel = dto.priceLabel,
                    qualityLabel = dto.qualityLabel,
                )
            }
            WatchProvidersInfo(
                regionCode = regionCode,
                justWatchLink = UrlSecurity.sanitizeOttDeepLinkOrNull(justWatchLink),
                providers = providers,
                isEnrichedDeepLinks = providers.any { it.deepLinkUrl != null },
            )
        } catch (e: Exception) {
            AppLogger.d("MediaRatingsRepo", "Failed decoding watch availability cache: ${e.message}")
            null
        }
    }

    private fun decodeChartItems(json: String): List<MediaItem> {
        return try {
            cachedChartAdapter.fromJson(json).orEmpty().mapNotNull { dto ->
                val source = runCatching { MediaSource.valueOf(dto.source) }.getOrNull()
                    ?: return@mapNotNull null
                MediaItem(
                    exactId = dto.exactId,
                    source = source,
                    title = dto.title,
                    subtitle = dto.subtitle,
                    overview = dto.overview,
                    posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.posterUrl),
                    backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.backdropUrl),
                    year = dto.year,
                    rating = dto.rating,
                )
            }
        } catch (e: Exception) {
            AppLogger.d("MediaRatingsRepo", "Failed decoding IMDb chart cache: ${e.message}")
            emptyList()
        }
    }

    companion object {
        const val RATINGS_TTL_MS: Long = 72L * 60L * 60L * 1000L
        const val AVAILABILITY_TTL_MS: Long = 24L * 60L * 60L * 1000L
        const val IMDB_CHART_TTL_MS: Long = 24L * 60L * 60L * 1000L
        const val IMDB_TOP_CHART_KEY: String = "imdb_top_250"
    }
}

internal data class CachedWatchProviderDto(
    val id: Int,
    val name: String,
    val logoUrl: String? = null,
    val category: String,
    val deepLinkUrl: String? = null,
    val priceLabel: String? = null,
    val qualityLabel: String? = null,
)

internal data class CachedChartItemDto(
    val exactId: String,
    val source: String,
    val title: String,
    val subtitle: String = "",
    val overview: String = "",
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String? = null,
    val rating: Double? = null,
)
