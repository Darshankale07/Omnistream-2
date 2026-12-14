package com.example.anime.data.remote.anilist

import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeSeasonLink
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStatus
import com.example.anime.domain.model.AnimeStreamingLink
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.AnimeAiringScheduleEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import retrofit2.HttpException
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil

/**
 * Primary metadata & discovery service backed solely by the public AniList GraphQL API.
 * Strictly enforces isAdult = false, HTTPS-only image/streaming URLs, spoiler stripping,
 * and HTTP 429 Retry-After cooldown handling.
 */
class AniListService(
    private val api: AniListGraphQlApi,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val rateLimitUntilMs = AtomicLong(0L)

    fun remainingRateLimitSeconds(): Int? {
        val remainingMs = rateLimitUntilMs.get() - clock()
        return if (remainingMs > 0L) {
            ceil(remainingMs / 1000.0).toInt().coerceAtLeast(1)
        } else {
            null
        }
    }

    suspend fun fetchFeed(
        section: AnimeFeedSection,
        page: Int = 1,
        perPage: Int = 24,
    ): AnimeServiceResult<List<AnimeItem>> = withContext(Dispatchers.IO) {
        remainingRateLimitSeconds()?.let { waitSec ->
            return@withContext AnimeServiceResult.Failure(
                reason = AnimeErrorReason.RATE_LIMITED,
                retryAfterSeconds = waitSec,
            )
        }
        val variables = mutableMapOf<String, Any?>(
            "page" to page.coerceAtLeast(1),
            "perPage" to perPage.coerceIn(1, 50),
            "isAdult" to false,
        )
        when (section) {
            AnimeFeedSection.TRENDING -> {
                variables["sort"] = listOf("TRENDING_DESC", "POPULARITY_DESC")
            }

            AnimeFeedSection.TOP_RATED -> {
                variables["sort"] = listOf("SCORE_DESC", "POPULARITY_DESC")
            }

            AnimeFeedSection.CURRENTLY_AIRING -> {
                variables["status"] = AnimeStatus.RELEASING.apiValue
                variables["sort"] = listOf("POPULARITY_DESC", "TRENDING_DESC")
            }

            AnimeFeedSection.POPULAR_THIS_SEASON -> {
                val (season, year) = currentSeasonAndYear(clock())
                variables["season"] = season
                variables["seasonYear"] = year
                variables["sort"] = listOf("POPULARITY_DESC", "TRENDING_DESC")
            }
        }
        executePageQuery(variables)
    }

    suspend fun searchAnime(
        filter: AnimeSearchFilter,
    ): AnimeServiceResult<List<AnimeItem>> = withContext(Dispatchers.IO) {
        remainingRateLimitSeconds()?.let { waitSec ->
            return@withContext AnimeServiceResult.Failure(
                reason = AnimeErrorReason.RATE_LIMITED,
                retryAfterSeconds = waitSec,
            )
        }
        val variables = mutableMapOf<String, Any?>(
            "page" to filter.page.coerceAtLeast(1),
            "perPage" to filter.perPage.coerceIn(1, 50),
            "isAdult" to false,
            "sort" to if (filter.query.isNotBlank()) {
                listOf("SEARCH_MATCH", "POPULARITY_DESC")
            } else {
                listOf("POPULARITY_DESC")
            },
        )
        filter.query.trim().takeIf { it.isNotEmpty() }?.let { variables["search"] = it }
        filter.genre?.trim()?.takeIf { it.isNotEmpty() }?.let { variables["genre"] = it }
        filter.status?.let { variables["status"] = it.apiValue }

        executePageQuery(variables)
    }

    suspend fun fetchAnimeDetails(
        anilistId: Int,
    ): AnimeServiceResult<AnimeItem> = withContext(Dispatchers.IO) {
        if (anilistId <= 0) {
            return@withContext AnimeServiceResult.Failure(AnimeErrorReason.NOT_FOUND)
        }
        remainingRateLimitSeconds()?.let { waitSec ->
            return@withContext AnimeServiceResult.Failure(
                reason = AnimeErrorReason.RATE_LIMITED,
                retryAfterSeconds = waitSec,
            )
        }
        try {
            val response = api.queryDetail(
                AniListGraphQlRequest(
                    query = DETAIL_QUERY,
                    variables = mapOf(
                        "id" to anilistId,
                        "isAdult" to false,
                    ),
                ),
            )
            if (!response.errors.isNullOrEmpty() && response.data?.media == null) {
                val status = response.errors.firstOrNull()?.status
                if (status == 429) {
                    return@withContext recordRateLimit(retryAfterSeconds = null)
                }
                val reason = when (status) {
                    404 -> AnimeErrorReason.NOT_FOUND
                    else -> AnimeErrorReason.INVALID_RESPONSE
                }
                return@withContext AnimeServiceResult.Failure(reason)
            }
            val media = response.data?.media
                ?: return@withContext AnimeServiceResult.Failure(AnimeErrorReason.NOT_FOUND)
            if (media.isAdult == true) {
                return@withContext AnimeServiceResult.Failure(AnimeErrorReason.NOT_FOUND)
            }
            AnimeServiceResult.Success(media.toDomain())
        } catch (e: HttpException) {
            mapHttpException(e)
        } catch (e: Exception) {
            AppLogger.w("AniListService", "Detail query failed for id=$anilistId", e)
            AnimeServiceResult.Failure(AnimeErrorReason.NETWORK_ERROR)
        }
    }

    suspend fun fetchAiringSchedule(
        startEpochSeconds: Long,
        endEpochSeconds: Long,
        perPage: Int = 50,
    ): AnimeServiceResult<List<AnimeAiringScheduleEntry>> = withContext(Dispatchers.IO) {
        remainingRateLimitSeconds()?.let { waitSec ->
            return@withContext AnimeServiceResult.Failure(
                reason = AnimeErrorReason.RATE_LIMITED,
                retryAfterSeconds = waitSec,
            )
        }
        try {
            val allEntries = mutableListOf<AnimeAiringScheduleEntry>()
            val safePerPage = perPage.coerceIn(1, 50)
            // Fetch up to 2 pages so a busy 7-day rolling window stays well populated.
            for (page in 1..2) {
                val response = api.queryAiringSchedule(
                    AniListGraphQlRequest(
                        query = AIRING_SCHEDULE_QUERY,
                        variables = mapOf(
                            "page" to page,
                            "perPage" to safePerPage,
                            "start" to startEpochSeconds,
                            "end" to endEpochSeconds,
                        ),
                    ),
                )
                if (!response.errors.isNullOrEmpty() && response.data?.page == null) {
                    if (allEntries.isNotEmpty()) break
                    val status = response.errors.firstOrNull()?.status
                    if (status == 429) {
                        return@withContext recordRateLimit(retryAfterSeconds = null)
                    }
                    return@withContext AnimeServiceResult.Failure(AnimeErrorReason.INVALID_RESPONSE)
                }
                val batch = response.data?.page?.airingSchedules.orEmpty()
                batch.forEach { item ->
                    val media = item.media ?: return@forEach
                    if (media.isAdult == true) return@forEach
                    val ep = item.episode?.takeIf { it > 0 } ?: return@forEach
                    val airingAt = item.airingAt?.takeIf { it > 0L } ?: return@forEach
                    val title = media.title?.english?.takeIf { it.isNotBlank() }
                        ?: media.title?.romaji?.takeIf { it.isNotBlank() }
                        ?: media.title?.native?.takeIf { it.isNotBlank() }
                        ?: "Anime #${media.id}"
                    allEntries.add(
                        AnimeAiringScheduleEntry(
                            anilistId = media.id,
                            title = title,
                            coverImageUrl = UrlSecurity.sanitizeHttpsUrlOrNull(
                                media.coverImage?.large ?: media.coverImage?.extraLarge ?: media.coverImage?.medium,
                            ),
                            episodeNumber = ep,
                            airingAtEpochSeconds = airingAt,
                            source = "AniList",
                        ),
                    )
                }
                if (batch.size < safePerPage) break
            }
            val deduped = allEntries
                .distinctBy { "${it.anilistId}:${it.episodeNumber}:${it.airingAtEpochSeconds}" }
                .sortedBy { it.airingAtEpochSeconds }
            AnimeServiceResult.Success(deduped)
        } catch (e: HttpException) {
            mapHttpException(e)
        } catch (e: Exception) {
            AppLogger.w("AniListService", "AiringSchedule query failed", e)
            AnimeServiceResult.Failure(AnimeErrorReason.NETWORK_ERROR)
        }
    }

    private suspend fun executePageQuery(
        variables: Map<String, Any?>,
    ): AnimeServiceResult<List<AnimeItem>> {
        return try {
            val response = api.queryPage(
                AniListGraphQlRequest(
                    query = PAGE_QUERY,
                    variables = variables,
                ),
            )
            if (!response.errors.isNullOrEmpty() && response.data?.page == null) {
                val status = response.errors.firstOrNull()?.status
                if (status == 429) {
                    return recordRateLimit(retryAfterSeconds = null)
                }
                return AnimeServiceResult.Failure(AnimeErrorReason.INVALID_RESPONSE)
            }
            val items = response.data?.page?.media.orEmpty()
                .filter { it.isAdult != true }
                .map { it.toDomain() }
            AnimeServiceResult.Success(items)
        } catch (e: HttpException) {
            mapHttpException(e)
        } catch (e: Exception) {
            AppLogger.w("AniListService", "Page query failed", e)
            AnimeServiceResult.Failure(AnimeErrorReason.NETWORK_ERROR)
        }
    }

    private fun mapHttpException(e: HttpException): AnimeServiceResult.Failure {
        AppLogger.w("AniListService", "AniList HTTP ${e.code()}")
        return when (e.code()) {
            429 -> {
                val retryAfter = e.response()?.headers()?.get("Retry-After")?.trim()?.toIntOrNull()
                recordRateLimit(retryAfterSeconds = retryAfter)
            }

            404 -> AnimeServiceResult.Failure(AnimeErrorReason.NOT_FOUND)
            else -> AnimeServiceResult.Failure(AnimeErrorReason.NETWORK_ERROR)
        }
    }

    private fun recordRateLimit(retryAfterSeconds: Int?): AnimeServiceResult.Failure {
        val clampedSeconds = (retryAfterSeconds ?: DEFAULT_RETRY_AFTER_SECONDS)
            .coerceIn(1, MAX_RETRY_AFTER_SECONDS)
        rateLimitUntilMs.set(clock() + clampedSeconds * 1000L)
        return AnimeServiceResult.Failure(
            reason = AnimeErrorReason.RATE_LIMITED,
            retryAfterSeconds = retryAfterSeconds ?: clampedSeconds,
        )
    }

    private fun AniListMediaDto.toDomain(): AnimeItem {
        val displayTitle = title?.english?.takeIf { it.isNotBlank() }
            ?: title?.romaji?.takeIf { it.isNotBlank() }
            ?: title?.native?.takeIf { it.isNotBlank() }
            ?: "Anime #$id"

        val coverUrl = UrlSecurity.sanitizeHttpsUrlOrNull(
            coverImage?.extraLarge ?: coverImage?.large ?: coverImage?.medium,
        )
        val bannerUrl = UrlSecurity.sanitizeHttpsUrlOrNull(bannerImage)

        val cleanTags = tags
            .filter { it.isMediaSpoiler != true }
            .map { it.name.trim() }
            .filter { it.isNotEmpty() }
            .take(10)

        val mainStudio = studios?.nodes
            ?.firstOrNull { !it.name.isNullOrBlank() }
            ?.name
            ?.trim()

        val rawTrailerSite = trailer?.site?.trim()?.lowercase()
        val trailerId = when (rawTrailerSite) {
            "youtube" -> trailer?.id?.let(UrlSecurity::sanitizeYoutubeVideoIdOrNull)
            "dailymotion" -> trailer?.id?.trim()?.takeIf {
                UrlSecurity.buildAnimeTrailerUrlOrNull(it, "dailymotion") != null
            }
            else -> null
        }

        val safeStreamingLinks = externalLinks
            .asSequence()
            .filter { it.type.equals("STREAMING", ignoreCase = true) }
            .mapNotNull { link ->
                val safeUrl = UrlSecurity.sanitizeAnimeStreamingUrlOrNull(link.url) ?: return@mapNotNull null
                val siteName = link.site?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                AnimeStreamingLink(site = siteName, url = safeUrl)
            }
            .distinctBy { it.url }
            .toList()

        val airedCount = nextAiringEpisode?.episode?.let { (it - 1).coerceAtLeast(1) }
            ?: episodes
        val relatedSeasons = buildRelatedSeasons(
            currentId = id,
            currentTitle = displayTitle,
            currentEpisodes = episodes ?: airedCount,
            currentYear = seasonYear,
            currentCoverUrl = coverUrl,
            edges = relations?.edges.orEmpty(),
        )

        val mappedRecommendations = recommendations?.nodes.orEmpty()
            .mapNotNull { it.mediaRecommendation }
            .filter { it.isAdult != true && it.id != id }
            .distinctBy { it.id }
            .take(12)
            .map { rec ->
                val recTitle = rec.title?.english?.takeIf { it.isNotBlank() }
                    ?: rec.title?.romaji?.takeIf { it.isNotBlank() }
                    ?: rec.title?.native?.takeIf { it.isNotBlank() }
                    ?: "Anime #${rec.id}"
                AnimeItem(
                    anilistId = rec.id,
                    title = recTitle,
                    coverImageUrl = UrlSecurity.sanitizeHttpsUrlOrNull(
                        rec.coverImage?.extraLarge ?: rec.coverImage?.large ?: rec.coverImage?.medium,
                    ),
                    bannerImageUrl = UrlSecurity.sanitizeHttpsUrlOrNull(rec.bannerImage),
                    averageScore = rec.averageScore,
                    seasonYear = rec.seasonYear,
                    episodeCount = rec.episodes,
                    format = rec.format,
                    genres = rec.genres,
                )
            }

        val crossMapping = AnimeIdMappingRepository.findByAnilistId(id)
        val effectiveAiredCount = airedCount ?: crossMapping?.knownEpisodeCount
        val derivedAgeRating = deriveAnimeAgeRating(genres = genres, tags = cleanTags, isAdult = isAdult == true)

        return AnimeItem(
            anilistId = id,
            title = displayTitle,
            nativeTitle = title?.native?.takeIf { it.isNotBlank() },
            coverImageUrl = coverUrl,
            bannerImageUrl = bannerUrl,
            synopsis = stripHtmlAndSpoilers(description.orEmpty()),
            genres = genres,
            tags = cleanTags,
            averageScore = averageScore,
            episodeCount = episodes ?: crossMapping?.knownEpisodeCount,
            airedEpisodeCount = effectiveAiredCount,
            status = AnimeStatus.fromApiOrNull(status),
            seasonYear = seasonYear,
            format = format,
            studio = mainStudio,
            trailerYoutubeId = trailerId,
            trailerSite = if (trailerId != null) rawTrailerSite else null,
            streamingLinks = safeStreamingLinks,
            malId = idMal ?: crossMapping?.malId,
            hasHindiDub = crossMapping?.hasHindiDub == true,
            relatedSeasons = relatedSeasons,
            ageRating = derivedAgeRating,
            durationMinutes = duration?.takeIf { it > 0 },
            recommendations = mappedRecommendations,
        )
    }

    private fun deriveAnimeAgeRating(
        genres: List<String>,
        tags: List<String>,
        isAdult: Boolean,
    ): String {
        if (isAdult) return "A 18+"
        val lowered = (genres + tags).map { it.lowercase() }.toSet()
        return when {
            lowered.any { it in setOf("horror", "gore", "psychological", "thriller", "seinen", "ecchi") } -> "U/A 16+"
            lowered.any { it in setOf("action", "mystery", "drama", "supernatural", "sci-fi", "fantasy", "shonen", "shounen") } -> "U/A 13+"
            else -> "U/A 7+"
        }
    }

    private fun buildRelatedSeasons(
        currentId: Int,
        currentTitle: String,
        currentEpisodes: Int?,
        currentYear: Int?,
        currentCoverUrl: String?,
        edges: List<AniListRelationEdgeDto>,
    ): List<AnimeSeasonLink> {
        val allowedFormats = setOf("TV", "TV_SHORT", "ONA")
        val prequels = mutableListOf<AniListRelatedMediaNodeDto>()
        val sequels = mutableListOf<AniListRelatedMediaNodeDto>()
        edges.forEach { edge ->
            val relType = edge.relationType?.trim()?.uppercase() ?: return@forEach
            val node = edge.node ?: return@forEach
            if (node.isAdult == true || node.id == currentId) return@forEach
            val fmt = node.format?.trim()?.uppercase()
            if (fmt != null && fmt !in allowedFormats) return@forEach
            when (relType) {
                "PREQUEL" -> prequels.add(node)
                "SEQUEL" -> sequels.add(node)
            }
        }
        if (prequels.isEmpty() && sequels.isEmpty()) return emptyList()

        val sortedPrequels = prequels.distinctBy { it.id }.sortedWith(compareBy<AniListRelatedMediaNodeDto> { it.seasonYear ?: Int.MAX_VALUE }.thenBy { it.id })
        val sortedSequels = sequels.distinctBy { it.id }.sortedWith(compareBy<AniListRelatedMediaNodeDto> { it.seasonYear ?: Int.MAX_VALUE }.thenBy { it.id })

        val ordered = mutableListOf<AnimeSeasonLink>()
        sortedPrequels.forEach { node ->
            val t = node.title?.english?.takeIf { it.isNotBlank() }
                ?: node.title?.romaji?.takeIf { it.isNotBlank() }
                ?: node.title?.native?.takeIf { it.isNotBlank() }
                ?: "Season ${ordered.size + 1}"
            ordered.add(
                AnimeSeasonLink(
                    anilistId = node.id,
                    title = t,
                    seasonLabel = extractSeasonLabel(t, ordered.size + 1),
                    episodeCount = node.episodes,
                    seasonYear = node.seasonYear,
                    coverImageUrl = UrlSecurity.sanitizeHttpsUrlOrNull(node.coverImage?.large ?: node.coverImage?.medium),
                    isCurrent = false,
                ),
            )
        }
        ordered.add(
            AnimeSeasonLink(
                anilistId = currentId,
                title = currentTitle,
                seasonLabel = extractSeasonLabel(currentTitle, ordered.size + 1),
                episodeCount = currentEpisodes,
                seasonYear = currentYear,
                coverImageUrl = currentCoverUrl,
                isCurrent = true,
            ),
        )
        sortedSequels.forEach { node ->
            val t = node.title?.english?.takeIf { it.isNotBlank() }
                ?: node.title?.romaji?.takeIf { it.isNotBlank() }
                ?: node.title?.native?.takeIf { it.isNotBlank() }
                ?: "Season ${ordered.size + 1}"
            ordered.add(
                AnimeSeasonLink(
                    anilistId = node.id,
                    title = t,
                    seasonLabel = extractSeasonLabel(t, ordered.size + 1),
                    episodeCount = node.episodes,
                    seasonYear = node.seasonYear,
                    coverImageUrl = UrlSecurity.sanitizeHttpsUrlOrNull(node.coverImage?.large ?: node.coverImage?.medium),
                    isCurrent = false,
                ),
            )
        }
        return ordered.distinctBy { it.anilistId }
    }

    private fun extractSeasonLabel(title: String, fallbackIndex: Int): String {
        val seasonMatch = Regex("""(?:season|part|cour)\s*(\d+)""", RegexOption.IGNORE_CASE).find(title)
        if (seasonMatch != null) {
            val num = seasonMatch.groupValues.getOrNull(1)?.toIntOrNull()
            if (num != null && num > 0) return "Season $num"
        }
        val ordinalMatch = Regex("""(\d+)(?:nd|rd|th)\s+season""", RegexOption.IGNORE_CASE).find(title)
        if (ordinalMatch != null) {
            val num = ordinalMatch.groupValues.getOrNull(1)?.toIntOrNull()
            if (num != null && num > 0) return "Season $num"
        }
        return "Season $fallbackIndex"
    }

    companion object {
        private const val DEFAULT_RETRY_AFTER_SECONDS = 60
        private const val MAX_RETRY_AFTER_SECONDS = 300

        internal fun currentSeasonAndYear(nowMillis: Long): Pair<String, Int> {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = nowMillis
            }
            val year = cal.get(Calendar.YEAR)
            val season = when (cal.get(Calendar.MONTH)) {
                Calendar.JANUARY, Calendar.FEBRUARY, Calendar.MARCH -> "WINTER"
                Calendar.APRIL, Calendar.MAY, Calendar.JUNE -> "SPRING"
                Calendar.JULY, Calendar.AUGUST, Calendar.SEPTEMBER -> "SUMMER"
                else -> "FALL"
            }
            return season to year
        }

        /**
         * Strips HTML tags, AniList spoiler wrappers (~! ... !~ and <span class="spoiler">...</span>),
         * and decodes common HTML entities for clean consumer presentation.
         */
        internal fun stripHtmlAndSpoilers(raw: String): String =
            raw.replace(Regex("""<span[^>]*class=["'][^"']*spoiler[^"']*["'][^>]*>.*?</span>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
                .replace(Regex("""~!.*?!~""", setOf(RegexOption.DOT_MATCHES_ALL)), "")
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]*>"), "")
                .replace("&quot;", "\"")
                .replace("&amp;", "&")
                .replace("&#039;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace(Regex("[ \\t]{2,}"), " ")
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()

        private const val MEDIA_FIELDS = """
            id
            idMal
            title { english romaji native }
            coverImage { extraLarge large medium }
            bannerImage
            description(asHtml: false)
            genres
            tags { name isMediaSpoiler }
            averageScore
            episodes
            duration
            nextAiringEpisode { episode airingAt }
            status
            seasonYear
            format
            isAdult
            trailer { id site }
            studios(isMain: true) { nodes { name } }
            externalLinks { id url site type }
        """

        private const val PAGE_QUERY = """
            query (
              ${'$'}page: Int,
              ${'$'}perPage: Int,
              ${'$'}search: String,
              ${'$'}genre: String,
              ${'$'}status: MediaStatus,
              ${'$'}season: MediaSeason,
              ${'$'}seasonYear: Int,
              ${'$'}sort: [MediaSort],
              ${'$'}isAdult: Boolean
            ) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                media(
                  type: ANIME,
                  search: ${'$'}search,
                  genre: ${'$'}genre,
                  status: ${'$'}status,
                  season: ${'$'}season,
                  seasonYear: ${'$'}seasonYear,
                  sort: ${'$'}sort,
                  isAdult: ${'$'}isAdult
                ) {
                  $MEDIA_FIELDS
                }
              }
            }
        """

        private const val DETAIL_QUERY = """
            query (${'$'}id: Int, ${'$'}isAdult: Boolean) {
              Media(id: ${'$'}id, type: ANIME, isAdult: ${'$'}isAdult) {
                $MEDIA_FIELDS
                relations {
                  edges {
                    relationType
                    node {
                      id
                      title { english romaji native }
                      format
                      episodes
                      seasonYear
                      coverImage { large medium }
                      isAdult
                    }
                  }
                }
                recommendations(page: 1, perPage: 12, sort: RATING_DESC) {
                  nodes {
                    mediaRecommendation {
                      id
                      title { english romaji native }
                      coverImage { extraLarge large medium }
                      bannerImage
                      averageScore
                      seasonYear
                      episodes
                      format
                      genres
                      isAdult
                    }
                  }
                }
              }
            }
        """

        private const val AIRING_SCHEDULE_QUERY = """
            query (
              ${'$'}page: Int,
              ${'$'}perPage: Int,
              ${'$'}start: Int,
              ${'$'}end: Int
            ) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                airingSchedules(
                  airingAt_greater: ${'$'}start,
                  airingAt_lesser: ${'$'}end,
                  sort: TIME
                ) {
                  id
                  episode
                  airingAt
                  media {
                    id
                    isAdult
                    title { english romaji native }
                    coverImage { extraLarge large medium }
                  }
                }
              }
            }
        """
    }
}
