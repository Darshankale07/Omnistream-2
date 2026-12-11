package com.example.data.repository

import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeServiceResult
import com.example.core.AppLogger
import com.example.core.ScheduleTimeFormatter
import com.example.core.UrlSecurity
import com.example.data.local.dao.AiringScheduleCacheDao
import com.example.data.local.entity.AiringScheduleCacheEntity
import com.example.data.remote.api.TvMazeApi
import com.example.data.remote.enrichment.EnrichmentProxyClient
import com.example.data.remote.enrichment.EnrichmentProxyResult
import com.example.domain.model.AnimeAiringScheduleEntry
import com.example.domain.model.TvUpcomingEpisode
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 7-day rolling Airing Schedule repository with 6-hour Room caching:
 * - Anime: AniList free `AiringSchedule` GraphQL query (`isAdult = false`) as primary,
 *   with `EnrichmentProxyClient` Anime Schedule adapter as automatic silent fallback.
 * - TV Series: Keyless TVmaze `/schedule` as free upcoming-episode countdown source.
 */
class AiringScheduleRepository(
    private val aniListService: AniListService,
    private val enrichmentProxyClient: EnrichmentProxyClient,
    private val tvMazeApi: TvMazeApi?,
    private val airingScheduleCacheDao: AiringScheduleCacheDao,
    private val moshi: Moshi,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val animeListType = Types.newParameterizedType(
        List::class.java,
        CachedAnimeScheduleDto::class.java,
    )
    private val animeListAdapter by lazy {
        moshi.adapter<List<CachedAnimeScheduleDto>>(animeListType)
    }

    private val tvListType = Types.newParameterizedType(
        List::class.java,
        CachedTvScheduleDto::class.java,
    )
    private val tvListAdapter by lazy {
        moshi.adapter<List<CachedTvScheduleDto>>(tvListType)
    }

    suspend fun getAnime7DaySchedule(
        forceRefresh: Boolean = false,
    ): List<AnimeAiringScheduleEntry> = withContext(Dispatchers.IO) {
        val nowMs = clock()
        if (!forceRefresh) {
            val cached = airingScheduleCacheDao.getByKey(ANIME_7DAY_KEY)?.takeIf { it.expiresAt > nowMs }
            if (cached != null) {
                val decoded = decodeAnimeSchedule(cached.payloadJson)
                if (decoded.isNotEmpty()) return@withContext decoded
            }
        }

        // Start from beginning of today in IST (Asia/Kolkata) so earlier episodes today still appear.
        val istCalendar = Calendar.getInstance(TimeZone.getTimeZone(IST_ZONE_ID)).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startOfTodaySec = istCalendar.timeInMillis / 1000L
        val endOf7DaysSec = startOfTodaySec + (7L * 24L * 60L * 60L) - 1L

        val primaryEntries = when (val result = aniListService.fetchAiringSchedule(startOfTodaySec, endOf7DaysSec)) {
            is AnimeServiceResult.Success -> result.data
            is AnimeServiceResult.Failure -> emptyList()
        }

        val resolved = if (primaryEntries.isNotEmpty()) {
            primaryEntries
        } else {
            when (val fallback = enrichmentProxyClient.fetchAnimeScheduleFallback()) {
                is EnrichmentProxyResult.Success -> fallback.data
                is EnrichmentProxyResult.RateLimited,
                EnrichmentProxyResult.Unavailable,
                -> emptyList()
            }
        }

        if (resolved.isNotEmpty()) {
            val sourceTag = resolved.firstOrNull()?.source ?: "AniList"
            val encoded = animeListAdapter.toJson(
                resolved.map { entry ->
                    CachedAnimeScheduleDto(
                        anilistId = entry.anilistId,
                        title = entry.title,
                        coverImageUrl = entry.coverImageUrl,
                        episodeNumber = entry.episodeNumber,
                        airingAtEpochSeconds = entry.airingAtEpochSeconds,
                        sourceLabel = entry.source,
                    )
                },
            )
            airingScheduleCacheDao.upsert(
                AiringScheduleCacheEntity(
                    scheduleKey = ANIME_7DAY_KEY,
                    source = sourceTag,
                    payloadJson = encoded,
                    cachedAt = nowMs,
                    expiresAt = nowMs + SCHEDULE_TTL_MS,
                ),
            )
        }
        resolved
    }

    /**
     * AniList-only 7-day rolling airing schedule (device local time, 6h Room cache).
     * Never calls any third-party proxy or scraper. On HTTP 429 or transient network error,
     * returns cached entries with [AnimeServiceResult.Success.rateLimitedRetryAfterSeconds] when available.
     */
    suspend fun getAnime7DayScheduleResult(
        forceRefresh: Boolean = false,
        timeZone: TimeZone = TimeZone.getDefault(),
    ): AnimeServiceResult<List<AnimeAiringScheduleEntry>> = withContext(Dispatchers.IO) {
        val nowMs = clock()
        val cachedEntity = airingScheduleCacheDao.getByKey(ANIME_7DAY_KEY)
        val cachedEntries = cachedEntity?.let { decodeAnimeSchedule(it.payloadJson) }.orEmpty()

        if (!forceRefresh && cachedEntity != null && cachedEntity.expiresAt > nowMs && cachedEntries.isNotEmpty()) {
            return@withContext AnimeServiceResult.Success(
                data = cachedEntries,
                fromCache = true,
            )
        }

        val startOfTodaySec = ScheduleTimeFormatter.localStartOfTodayEpochSeconds(nowMs, timeZone)
        val endOf7DaysSec = startOfTodaySec + (7L * 24L * 60L * 60L) - 1L

        when (val remote = aniListService.fetchAiringSchedule(startOfTodaySec, endOf7DaysSec)) {
            is AnimeServiceResult.Success -> {
                if (remote.data.isNotEmpty()) {
                    val encoded = animeListAdapter.toJson(
                        remote.data.map { entry ->
                            CachedAnimeScheduleDto(
                                anilistId = entry.anilistId,
                                title = entry.title,
                                coverImageUrl = entry.coverImageUrl,
                                episodeNumber = entry.episodeNumber,
                                airingAtEpochSeconds = entry.airingAtEpochSeconds,
                                sourceLabel = "AniList",
                            )
                        },
                    )
                    airingScheduleCacheDao.upsert(
                        AiringScheduleCacheEntity(
                            scheduleKey = ANIME_7DAY_KEY,
                            source = "AniList",
                            payloadJson = encoded,
                            cachedAt = nowMs,
                            expiresAt = nowMs + SCHEDULE_TTL_MS,
                        ),
                    )
                }
                AnimeServiceResult.Success(remote.data, fromCache = false)
            }

            is AnimeServiceResult.Failure -> {
                if (cachedEntries.isNotEmpty()) {
                    val retryAfter = if (remote.reason == AnimeErrorReason.RATE_LIMITED) {
                        remote.retryAfterSeconds ?: 60
                    } else {
                        null
                    }
                    AnimeServiceResult.Success(
                        data = cachedEntries,
                        fromCache = true,
                        rateLimitedRetryAfterSeconds = retryAfter,
                    )
                } else {
                    remote
                }
            }
        }
    }

    suspend fun getUpcomingTvSchedule(
        countryCode: String = "US",
        forceRefresh: Boolean = false,
    ): List<TvUpcomingEpisode> = withContext(Dispatchers.IO) {
        val api = tvMazeApi ?: return@withContext emptyList()
        val normalizedCountry = countryCode.trim().uppercase(Locale.US).ifBlank { "US" }
        val cacheKey = "tv_schedule_$normalizedCountry"
        val nowMs = clock()

        if (!forceRefresh) {
            val cached = airingScheduleCacheDao.getByKey(cacheKey)?.takeIf { it.expiresAt > nowMs }
            if (cached != null) {
                return@withContext decodeTvSchedule(cached.payloadJson)
            }
        }

        val fetched = try {
            api.getSchedule(country = normalizedCountry)
                .mapNotNull { entry ->
                    val show = entry.show ?: return@mapNotNull null
                    val showName = show.name?.trim()?.takeIf { it.isNotEmpty() }
                        ?: return@mapNotNull null
                    val season = entry.season?.takeIf { it > 0 } ?: 1
                    val epNum = entry.number?.takeIf { it > 0 } ?: return@mapNotNull null
                    val airEpochSec = parseTvMazeAiringEpochSeconds(entry.airstamp, entry.airdate)
                    TvUpcomingEpisode(
                        showKey = "TVMAZE_TV:${show.id}",
                        showTitle = showName,
                        seasonNumber = season,
                        episodeNumber = epNum,
                        episodeTitle = entry.name?.trim()?.takeIf { it.isNotEmpty() } ?: "Episode $epNum",
                        airDate = entry.airdate?.trim()?.takeIf { it.isNotEmpty() },
                        airEpochSeconds = airEpochSec,
                    )
                }
        } catch (e: Exception) {
            AppLogger.d("AiringScheduleRepo", "TVmaze schedule fetch skipped: ${e.message}")
            emptyList()
        }

        if (fetched.isNotEmpty()) {
            val encoded = tvListAdapter.toJson(
                fetched.map { ep ->
                    CachedTvScheduleDto(
                        showKey = ep.showKey,
                        showTitle = ep.showTitle,
                        seasonNumber = ep.seasonNumber,
                        episodeNumber = ep.episodeNumber,
                        episodeTitle = ep.episodeTitle,
                        airDate = ep.airDate,
                        airingAtEpochSeconds = ep.airEpochSeconds,
                    )
                },
            )
            airingScheduleCacheDao.upsert(
                AiringScheduleCacheEntity(
                    scheduleKey = cacheKey,
                    source = "tvmaze",
                    payloadJson = encoded,
                    cachedAt = nowMs,
                    expiresAt = nowMs + SCHEDULE_TTL_MS,
                ),
            )
        }
        fetched
    }

    suspend fun findUpcomingEpisodeForShow(showTitle: String): TvUpcomingEpisode? {
        val normalizedTarget = normalizeShowTitle(showTitle)
        if (normalizedTarget.isEmpty()) return null
        val schedule = getUpcomingTvSchedule()
        return schedule.firstOrNull { ep ->
            normalizeShowTitle(ep.showTitle) == normalizedTarget
        }
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        airingScheduleCacheDao.clearAll()
    }

    private fun parseTvMazeAiringEpochSeconds(airstamp: String?, airdate: String?): Long? {
        airstamp?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            val patterns = listOf(
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ssZ",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
            )
            for (pattern in patterns) {
                val parsed = runCatching {
                    SimpleDateFormat(pattern, Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }.parse(raw)?.time
                }.getOrNull()
                if (parsed != null) return parsed / 1000L
            }
        }
        airdate?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            val parsed = runCatching {
                SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone(IST_ZONE_ID)
                }.parse(raw)?.time
            }.getOrNull()
            if (parsed != null) return parsed / 1000L
        }
        return null
    }

    private fun normalizeShowTitle(raw: String): String =
        raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9]"), "")

    private fun decodeAnimeSchedule(json: String): List<AnimeAiringScheduleEntry> {
        return try {
            animeListAdapter.fromJson(json).orEmpty().map { dto ->
                AnimeAiringScheduleEntry(
                    anilistId = dto.anilistId,
                    title = dto.title,
                    coverImageUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.coverImageUrl),
                    episodeNumber = dto.episodeNumber,
                    airingAtEpochSeconds = dto.airingAtEpochSeconds,
                    source = dto.sourceLabel,
                )
            }
        } catch (e: Exception) {
            AppLogger.d("AiringScheduleRepo", "Failed decoding anime schedule cache: ${e.message}")
            emptyList()
        }
    }

    private fun decodeTvSchedule(json: String): List<TvUpcomingEpisode> {
        return try {
            tvListAdapter.fromJson(json).orEmpty().map { dto ->
                TvUpcomingEpisode(
                    showKey = dto.showKey.ifBlank { dto.showTitle },
                    showTitle = dto.showTitle,
                    seasonNumber = dto.seasonNumber,
                    episodeNumber = dto.episodeNumber,
                    episodeTitle = dto.episodeTitle,
                    airDate = dto.airDate,
                    airEpochSeconds = dto.airingAtEpochSeconds,
                )
            }
        } catch (e: Exception) {
            AppLogger.d("AiringScheduleRepo", "Failed decoding TV schedule cache: ${e.message}")
            emptyList()
        }
    }

    companion object {
        const val SCHEDULE_TTL_MS: Long = 6L * 60L * 60L * 1000L
        const val ANIME_7DAY_KEY: String = "anime_7day_rolling"
        const val IST_ZONE_ID: String = "Asia/Kolkata"
    }
}

internal data class CachedAnimeScheduleDto(
    val anilistId: Int,
    val title: String,
    val coverImageUrl: String? = null,
    val episodeNumber: Int,
    val airingAtEpochSeconds: Long,
    val sourceLabel: String = "AniList",
)

internal data class CachedTvScheduleDto(
    val showKey: String = "",
    val showTitle: String,
    val seasonNumber: Int,
    val episodeNumber: Int,
    val episodeTitle: String = "",
    val airDate: String? = null,
    val airingAtEpochSeconds: Long? = null,
)
