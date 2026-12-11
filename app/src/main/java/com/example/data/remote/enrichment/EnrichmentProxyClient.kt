package com.example.data.remote.enrichment

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.AnimeAiringScheduleEntry
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.model.MultiSourceRatings
import com.example.domain.model.WatchProvider
import com.example.domain.model.WatchProviderCategory
import com.example.domain.model.WatchProvidersInfo
import com.squareup.moshi.Json
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

sealed interface EnrichmentProxyResult<out T> {
    data class Success<T>(val data: T) : EnrichmentProxyResult<T>
    data class RateLimited(val retryAfterSeconds: Int? = null) : EnrichmentProxyResult<Nothing>
    data object Unavailable : EnrichmentProxyResult<Nothing>
}

data class EnrichmentRatingsDto(
    val imdbRating: Double? = null,
    val imdbVotes: String? = null,
    val rottenTomatoesTomatometer: Int? = null,
    val rottenTomatoes: Int? = null,
    val rottenTomatoesAudience: Int? = null,
    val metacriticScore: Int? = null,
    val metacritic: Int? = null,
    val letterboxdRating: Double? = null,
    val episodeImdbRatings: Map<String, Double>? = null,
    val adult: Boolean? = false,
    val isAdult: Boolean? = false,
)

data class EnrichmentChartResponseDto(
    val results: List<EnrichmentChartItemDto> = emptyList(),
    val items: List<EnrichmentChartItemDto> = emptyList(),
)

data class EnrichmentChartItemDto(
    val tmdbId: Long? = null,
    val imdbId: String? = null,
    val mediaType: String? = null,
    val title: String? = null,
    val overview: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val year: String? = null,
    val imdbRating: Double? = null,
    val tmdbRating: Double? = null,
    val rank: Int? = null,
    val adult: Boolean? = false,
    val isAdult: Boolean? = false,
)

data class EnrichmentAvailabilityResponseDto(
    val region: String? = null,
    val justWatchLink: String? = null,
    val offers: List<EnrichmentOfferDto> = emptyList(),
    val adult: Boolean? = false,
    val isAdult: Boolean? = false,
)

data class EnrichmentOfferDto(
    val providerId: Int? = null,
    val serviceName: String? = null,
    val name: String? = null,
    val logoUrl: String? = null,
    val type: String? = null,
    val deepLinkUrl: String? = null,
    val link: String? = null,
    val price: String? = null,
    val quality: String? = null,
)

data class EnrichmentAnimeScheduleResponseDto(
    val items: List<EnrichmentAnimeScheduleItemDto> = emptyList(),
    val schedules: List<EnrichmentAnimeScheduleItemDto> = emptyList(),
)

data class EnrichmentAnimeScheduleItemDto(
    val anilistId: Int? = null,
    val title: String? = null,
    val coverImageUrl: String? = null,
    val episode: Int? = null,
    @Json(name = "airingAt") val airingAtEpochSeconds: Long? = null,
    val airingAtEpoch: Long? = null,
    val adult: Boolean? = false,
    val isAdult: Boolean? = false,
)

/**
 * Zero-config HTTPS client for OmniStream's optional server-side Enrichment Proxy.
 *
 * All third-party RapidAPI keys (Streaming Availability / JustWatch, Film & Show ratings,
 * IMDb, Anime Schedule & Data API) live exclusively on the backend proxy — this client
 * never stores, reads, or transmits any RapidAPI credential.
 *
 * When unconfigured, offline, or rate-limited (HTTP 429), methods return
 * [EnrichmentProxyResult.RateLimited] or [EnrichmentProxyResult.Unavailable] so callers
 * silently fall back to free TMDB, AniList, and TVmaze data without surfacing errors.
 */
class EnrichmentProxyClient(
    private val httpClient: OkHttpClient,
    private val moshi: Moshi,
    private val baseUrlProvider: suspend () -> String?,
) {
    private val ratingsAdapter by lazy { moshi.adapter(EnrichmentRatingsDto::class.java) }
    private val chartAdapter by lazy { moshi.adapter(EnrichmentChartResponseDto::class.java) }
    private val availabilityAdapter by lazy { moshi.adapter(EnrichmentAvailabilityResponseDto::class.java) }
    private val animeScheduleAdapter by lazy { moshi.adapter(EnrichmentAnimeScheduleResponseDto::class.java) }

    suspend fun fetchRatings(
        source: MediaSource,
        tmdbId: Long?,
        imdbId: String? = null,
    ): EnrichmentProxyResult<MultiSourceRatings> = withContext(Dispatchers.IO) {
        if (tmdbId == null && imdbId.isNullOrBlank()) {
            return@withContext EnrichmentProxyResult.Unavailable
        }
        val mediaType = when (source) {
            MediaSource.TMDB_MOVIE -> "movie"
            MediaSource.TMDB_TV -> "tv"
            else -> return@withContext EnrichmentProxyResult.Unavailable
        }
        val baseUrl = resolveSafeBaseUrl() ?: return@withContext EnrichmentProxyResult.Unavailable
        val urlBuilder = baseUrl.newBuilder()
            .addPathSegment("ratings")
            .addPathSegment(mediaType)
            .addPathSegment((tmdbId ?: 0L).toString())
            .addQueryParameter("include_adult", "false")
        imdbId?.trim()?.takeIf { it.isNotEmpty() }?.let {
            urlBuilder.addQueryParameter("imdbId", it)
        }

        executeJsonGet(urlBuilder.build().toString(), ratingsAdapter) { dto ->
            if (dto.adult == true || dto.isAdult == true) return@executeJsonGet null
            val normalizedEpisodes = dto.episodeImdbRatings
                .orEmpty()
                .mapNotNull { (rawKey, score) ->
                    val normalizedKey = normalizeEpisodeKey(rawKey) ?: return@mapNotNull null
                    val validScore = score.takeIf { it in 0.1..10.0 } ?: return@mapNotNull null
                    normalizedKey to validScore
                }
                .toMap()
            val ratings = MultiSourceRatings(
                imdbId = imdbId?.trim()?.takeIf { it.isNotEmpty() },
                imdbRating = dto.imdbRating?.takeIf { it in 0.1..10.0 },
                imdbVotes = dto.imdbVotes?.trim()?.takeIf { it.isNotEmpty() },
                rottenTomatoesTomatometer = (dto.rottenTomatoesTomatometer ?: dto.rottenTomatoes)
                    ?.takeIf { it in 0..100 },
                rottenTomatoesAudience = dto.rottenTomatoesAudience?.takeIf { it in 0..100 },
                metacriticScore = (dto.metacriticScore ?: dto.metacritic)?.takeIf { it in 0..100 },
                letterboxdRating = dto.letterboxdRating?.takeIf { it in 0.1..5.0 },
                episodeImdbRatings = normalizedEpisodes,
            )
            ratings.takeIf { it.hasAnyExternalScore() || it.episodeImdbRatings.isNotEmpty() }
        }
    }

    suspend fun fetchImdbTopCharts(
        limit: Int = 30,
    ): EnrichmentProxyResult<List<MediaItem>> = withContext(Dispatchers.IO) {
        val baseUrl = resolveSafeBaseUrl() ?: return@withContext EnrichmentProxyResult.Unavailable
        val url = baseUrl.newBuilder()
            .addPathSegment("charts")
            .addPathSegment("imdb")
            .addQueryParameter("include_adult", "false")
            .addQueryParameter("limit", limit.coerceIn(1, 50).toString())
            .build()
            .toString()

        executeJsonGet(url, chartAdapter) { dto ->
            val rawItems = dto.results.ifEmpty { dto.items }
            val mapped = rawItems
                .asSequence()
                .filter { it.adult != true && it.isAdult != true }
                .mapNotNull { item ->
                    val tmdbId = item.tmdbId?.takeIf { it > 0L } ?: return@mapNotNull null
                    val title = item.title?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val source = if (item.mediaType.equals("tv", ignoreCase = true)) {
                        MediaSource.TMDB_TV
                    } else {
                        MediaSource.TMDB_MOVIE
                    }
                    val rankPrefix = item.rank?.takeIf { it > 0 }?.let { "#$it" }
                    val scoreLabel = item.imdbRating?.takeIf { it in 0.1..10.0 }?.let {
                        String.format(Locale.US, "IMDb %.1f", it)
                    }
                    val subtitle = listOfNotNull(rankPrefix, scoreLabel, item.year?.take(4))
                        .joinToString(" • ")
                        .ifBlank { if (source == MediaSource.TMDB_TV) "IMDb Top TV" else "IMDb Top 250" }
                    MediaItem(
                        exactId = tmdbId.toString(),
                        source = source,
                        title = title,
                        subtitle = subtitle,
                        overview = item.overview.orEmpty(),
                        posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(item.posterUrl),
                        backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(item.backdropUrl),
                        year = item.year?.take(4),
                        rating = item.imdbRating?.takeIf { it in 0.1..10.0 }
                            ?: item.tmdbRating?.takeIf { it in 0.1..10.0 },
                    )
                }
                .take(limit.coerceIn(1, 50))
                .toList()
            mapped.takeIf { it.isNotEmpty() }
        }
    }

    suspend fun fetchWatchAvailability(
        source: MediaSource,
        tmdbId: Long,
        regionCode: String,
    ): EnrichmentProxyResult<WatchProvidersInfo> = withContext(Dispatchers.IO) {
        val mediaType = when (source) {
            MediaSource.TMDB_MOVIE -> "movie"
            MediaSource.TMDB_TV -> "tv"
            else -> return@withContext EnrichmentProxyResult.Unavailable
        }
        val baseUrl = resolveSafeBaseUrl() ?: return@withContext EnrichmentProxyResult.Unavailable
        val normalizedRegion = regionCode.trim().uppercase(Locale.US).ifBlank { "IN" }
        val url = baseUrl.newBuilder()
            .addPathSegment("availability")
            .addPathSegment(mediaType)
            .addPathSegment(tmdbId.toString())
            .addQueryParameter("region", normalizedRegion)
            .addQueryParameter("include_adult", "false")
            .build()
            .toString()

        executeJsonGet(url, availabilityAdapter) { dto ->
            if (dto.adult == true || dto.isAdult == true) return@executeJsonGet null
            val providers = dto.offers.mapIndexedNotNull { index, offer ->
                val displayName = (offer.serviceName ?: offer.name)?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: return@mapIndexedNotNull null
                val category = mapOfferCategory(offer.type)
                val sanitizedDeepLink = UrlSecurity.sanitizeOttDeepLinkOrNull(
                    offer.deepLinkUrl ?: offer.link,
                )
                WatchProvider(
                    id = offer.providerId ?: (10_000 + index),
                    name = displayName,
                    logoUrl = UrlSecurity.sanitizeHttpsUrlOrNull(offer.logoUrl),
                    category = category,
                    deepLinkUrl = sanitizedDeepLink,
                    priceLabel = offer.price?.trim()?.takeIf { it.isNotEmpty() },
                    qualityLabel = offer.quality?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() },
                )
            }.distinctBy { "${it.name.lowercase(Locale.US)}:${it.category.name}" }

            if (providers.isEmpty()) return@executeJsonGet null

            WatchProvidersInfo(
                regionCode = dto.region?.trim()?.uppercase(Locale.US)?.ifBlank { normalizedRegion }
                    ?: normalizedRegion,
                justWatchLink = UrlSecurity.sanitizeOttDeepLinkOrNull(dto.justWatchLink),
                providers = providers,
                isEnrichedDeepLinks = providers.any { it.deepLinkUrl != null },
            )
        }
    }

    suspend fun fetchAnimeScheduleFallback(): EnrichmentProxyResult<List<AnimeAiringScheduleEntry>> =
        withContext(Dispatchers.IO) {
            val baseUrl = resolveSafeBaseUrl() ?: return@withContext EnrichmentProxyResult.Unavailable
            val url = baseUrl.newBuilder()
                .addPathSegment("anime")
                .addPathSegment("schedule")
                .addQueryParameter("isAdult", "false")
                .build()
                .toString()

            executeJsonGet(url, animeScheduleAdapter) { dto ->
                val rawItems = dto.items.ifEmpty { dto.schedules }
                val mapped = rawItems
                    .asSequence()
                    .filter { it.adult != true && it.isAdult != true }
                    .mapNotNull { item ->
                        val anilistId = item.anilistId?.takeIf { it > 0 } ?: return@mapNotNull null
                        val episode = item.episode?.takeIf { it > 0 } ?: return@mapNotNull null
                        val airingAt = (item.airingAtEpochSeconds ?: item.airingAtEpoch)
                            ?.takeIf { it > 0L }
                            ?: return@mapNotNull null
                        val title = item.title?.trim()?.takeIf { it.isNotEmpty() } ?: "Anime #$anilistId"
                        AnimeAiringScheduleEntry(
                            anilistId = anilistId,
                            title = title,
                            coverImageUrl = UrlSecurity.sanitizeHttpsUrlOrNull(item.coverImageUrl),
                            episodeNumber = episode,
                            airingAtEpochSeconds = airingAt,
                            source = "Schedule Proxy",
                        )
                    }
                    .sortedBy { it.airingAtEpochSeconds }
                    .toList()
                mapped.takeIf { it.isNotEmpty() }
            }
        }

    private suspend fun resolveSafeBaseUrl(): okhttp3.HttpUrl? {
        val raw = baseUrlProvider()?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val sanitized = UrlSecurity.sanitizeHttpsUrlOrNull(raw) ?: return null
        val withSlash = if (sanitized.endsWith("/")) sanitized else "$sanitized/"
        return withSlash.toHttpUrlOrNull()
    }

    private fun <D, T> executeJsonGet(
        url: String,
        adapter: com.squareup.moshi.JsonAdapter<D>,
        mapper: (D) -> T?,
    ): EnrichmentProxyResult<T> {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        return try {
            httpClient.newCall(request).execute().use { response ->
                when (response.code) {
                    429 -> {
                        val retryAfter = response.header("Retry-After")?.toIntOrNull()
                        AppLogger.d("EnrichmentProxy", "HTTP 429 from enrichment proxy; degrading gracefully")
                        EnrichmentProxyResult.RateLimited(retryAfter)
                    }

                    in 200..299 -> {
                        val body = response.body?.string().orEmpty()
                        if (body.isBlank()) return EnrichmentProxyResult.Unavailable
                        val parsed = adapter.fromJson(body) ?: return EnrichmentProxyResult.Unavailable
                        val mapped = mapper(parsed) ?: return EnrichmentProxyResult.Unavailable
                        EnrichmentProxyResult.Success(mapped)
                    }

                    else -> {
                        AppLogger.d("EnrichmentProxy", "HTTP ${response.code} from enrichment proxy")
                        EnrichmentProxyResult.Unavailable
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.d("EnrichmentProxy", "Enrichment proxy unavailable: ${e.message}")
            EnrichmentProxyResult.Unavailable
        }
    }

    private fun mapOfferCategory(rawType: String?): WatchProviderCategory {
        return when (rawType?.trim()?.lowercase(Locale.US)) {
            "free", "ads", "ad_supported" -> WatchProviderCategory.FREE
            "rent", "rental" -> WatchProviderCategory.RENT
            "buy", "purchase" -> WatchProviderCategory.BUY
            else -> WatchProviderCategory.STREAM
        }
    }

    private fun normalizeEpisodeKey(rawKey: String): String? {
        val trimmed = rawKey.trim().uppercase(Locale.US)
        val regex = Regex("""^S?(\d+)[EX](\d+)$""")
        val match = regex.matchEntire(trimmed) ?: return null
        val season = match.groupValues[1].toIntOrNull() ?: return null
        val ep = match.groupValues[2].toIntOrNull() ?: return null
        if (season <= 0 || ep <= 0) return null
        return "S${season}E${ep}"
    }
}
