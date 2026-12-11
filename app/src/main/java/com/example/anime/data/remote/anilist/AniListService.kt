package com.example.anime.data.remote.anilist

import com.example.anime.domain.model.AnimeErrorReason
import com.example.anime.domain.model.AnimeFeedSection
import com.example.anime.domain.model.AnimeItem
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeServiceResult
import com.example.anime.domain.model.AnimeStatus
import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.domain.model.AnimeAiringScheduleEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import retrofit2.HttpException

/**
 * Primary metadata & discovery service backed by the public AniList GraphQL API.
 * Strictly enforces isAdult = false and HTTPS-only image URLs.
 */
class AniListService(
    private val api: AniListGraphQlApi,
) {
    suspend fun fetchFeed(
        section: AnimeFeedSection,
        page: Int = 1,
        perPage: Int = 24,
    ): AnimeServiceResult<List<AnimeItem>> = withContext(Dispatchers.IO) {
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
        }
        executePageQuery(variables)
    }

    suspend fun searchAnime(
        filter: AnimeSearchFilter,
    ): AnimeServiceResult<List<AnimeItem>> = withContext(Dispatchers.IO) {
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
                val reason = when (status) {
                    404 -> AnimeErrorReason.NOT_FOUND
                    429 -> AnimeErrorReason.RATE_LIMITED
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
                    val reason = if (status == 429) {
                        AnimeErrorReason.RATE_LIMITED
                    } else {
                        AnimeErrorReason.INVALID_RESPONSE
                    }
                    return@withContext AnimeServiceResult.Failure(reason)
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
                val reason = if (status == 429) {
                    AnimeErrorReason.RATE_LIMITED
                } else {
                    AnimeErrorReason.INVALID_RESPONSE
                }
                return AnimeServiceResult.Failure(reason)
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
                val retryAfter = e.response()?.headers()?.get("Retry-After")?.toIntOrNull()
                AnimeServiceResult.Failure(
                    reason = AnimeErrorReason.RATE_LIMITED,
                    retryAfterSeconds = retryAfter,
                )
            }

            404 -> AnimeServiceResult.Failure(AnimeErrorReason.NOT_FOUND)
            else -> AnimeServiceResult.Failure(AnimeErrorReason.NETWORK_ERROR)
        }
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

        val trailerYtId = trailer
            ?.takeIf { it.site.equals("youtube", ignoreCase = true) }
            ?.id
            ?.let(UrlSecurity::sanitizeYoutubeVideoIdOrNull)

        return AnimeItem(
            anilistId = id,
            title = displayTitle,
            nativeTitle = title?.native?.takeIf { it.isNotBlank() },
            coverImageUrl = coverUrl,
            bannerImageUrl = bannerUrl,
            synopsis = stripHtml(description.orEmpty()),
            genres = genres,
            tags = cleanTags,
            averageScore = averageScore,
            episodeCount = episodes,
            status = AnimeStatus.fromApiOrNull(status),
            seasonYear = seasonYear,
            format = format,
            trailerYoutubeId = trailerYtId,
            malId = idMal,
        )
    }

    private fun stripHtml(raw: String): String =
        raw.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]*>"), "")
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#039;", "'")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

    companion object {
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
            status
            seasonYear
            format
            isAdult
            trailer { id site }
        """

        private const val PAGE_QUERY = """
            query (
              ${'$'}page: Int,
              ${'$'}perPage: Int,
              ${'$'}search: String,
              ${'$'}genre: String,
              ${'$'}status: MediaStatus,
              ${'$'}sort: [MediaSort],
              ${'$'}isAdult: Boolean
            ) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                media(
                  type: ANIME,
                  search: ${'$'}search,
                  genre: ${'$'}genre,
                  status: ${'$'}status,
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
