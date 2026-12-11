package com.example.data.repository

import com.example.anime.data.remote.anilist.AniListService
import com.example.anime.domain.model.AnimeSearchFilter
import com.example.anime.domain.model.AnimeServiceResult
import com.example.core.AppLogger
import com.example.core.DurationUtils
import com.example.core.UrlSecurity
import com.example.data.remote.api.ArchiveApi
import com.example.data.remote.api.TvMazeApi
import com.example.domain.model.GenreFilterOption
import com.example.domain.model.LanguageFilterOption
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import com.example.domain.resolver.PlaybackResolver
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale

data class ProgressiveSearchSource(
    val id: String,
    val fetcher: suspend (query: String, category: SearchCategory) -> List<MediaItem>,
)

/**
 * Progressive 6-engine global search powered by `channelFlow`.
 * Runs IMDb Public Suggest, Cinemeta v3 (Movies + Series), TVmaze, AniList GraphQL,
 * Kitsu + Jikan v4, and unrestricted Archive.org video search in parallel without blocking
 * on `awaitAll()`.
 *
 * - Each individual source has a 4.5-second timeout (`perSourceTimeoutMs`).
 * - The full search flow enforces a 6-second hard ceiling (`hardCeilingMs`).
 * - Results are deduplicated incrementally (normalized `imdbId` or normalized `title + year`)
 *   and emitted immediately as each engine responds.
 */
class ProgressiveSearchEngine(
    private val sources: List<ProgressiveSearchSource>,
    private val perSourceTimeoutMs: Long = PER_SOURCE_TIMEOUT_MS,
    private val hardCeilingMs: Long = HARD_CEILING_MS,
) {
    fun searchProgressively(
        rawQuery: String,
        category: SearchCategory,
        language: LanguageFilterOption = LanguageFilterOption.ALL,
        genre: GenreFilterOption = GenreFilterOption.ALL,
    ): Flow<List<MediaItem>> = channelFlow {
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            send(emptyList())
            return@channelFlow
        }

        val mutex = Mutex()
        val dedupedByKey = LinkedHashMap<String, MediaItem>()
        val imdbKeyToPrimaryKey = HashMap<String, String>()
        val titleYearKeyToPrimaryKey = HashMap<String, String>()

        withTimeoutOrNull(hardCeilingMs) {
            coroutineScope {
                sources.forEach { source ->
                    launch {
                        val batch = withTimeoutOrNull(perSourceTimeoutMs) {
                            runCatching { source.fetcher(query, category) }
                                .onFailure { err ->
                                    AppLogger.w("ProgressiveSearchEngine", "Engine ${source.id} failed", err)
                                }
                                .getOrDefault(emptyList())
                        }.orEmpty()

                        if (batch.isEmpty()) return@launch
                        val filtered = filterBatch(batch, category, language, genre)
                        if (filtered.isEmpty()) return@launch

                        val snapshot = mutex.withLock {
                            var changed = false
                            for (item in filtered) {
                                val imdbKey = normalizeImdbKey(item)
                                val titleYearKey = normalizeTitleYearKey(item)
                                val existingPrimaryKey =
                                    (imdbKey?.let { imdbKeyToPrimaryKey[it] })
                                        ?: titleYearKeyToPrimaryKey[titleYearKey]

                                if (existingPrimaryKey == null) {
                                    val primaryKey = imdbKey ?: titleYearKey
                                    dedupedByKey[primaryKey] = item
                                    if (imdbKey != null) imdbKeyToPrimaryKey[imdbKey] = primaryKey
                                    titleYearKeyToPrimaryKey[titleYearKey] = primaryKey
                                    changed = true
                                } else {
                                    val existing = dedupedByKey[existingPrimaryKey]
                                    if (existing != null) {
                                        val merged = preferRicherItem(existing, item)
                                        if (merged != existing) {
                                            dedupedByKey[existingPrimaryKey] = merged
                                            changed = true
                                        }
                                        if (imdbKey != null) {
                                            imdbKeyToPrimaryKey.putIfAbsent(imdbKey, existingPrimaryKey)
                                        }
                                    }
                                }
                            }
                            if (changed) dedupedByKey.values.toList() else null
                        }
                        if (snapshot != null) {
                            send(snapshot)
                        }
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun filterBatch(
        items: List<MediaItem>,
        category: SearchCategory,
        language: LanguageFilterOption,
        genre: GenreFilterOption,
    ): List<MediaItem> {
        val allowedLangs = language.tmdbLanguageParam?.split('|')?.toSet()
        val requiredGenreId = if (category == SearchCategory.TV) genre.tmdbTvGenreId else genre.tmdbMovieGenreId
        return items.filter { item ->
            val categoryOk = when (category) {
                SearchCategory.MOVIES -> item.source.isMovie || item.source == MediaSource.ANIME
                SearchCategory.TV -> item.source.isSeries || item.source == MediaSource.ANIME
                SearchCategory.FREE -> item.source == MediaSource.ARCHIVE_MOVIE
            }
            if (!categoryOk) return@filter false
            if (category == SearchCategory.FREE) return@filter true

            val langOk = allowedLangs == null ||
                item.originalLanguage == null ||
                item.originalLanguage.lowercase(Locale.US) in allowedLangs
            val genreOk = requiredGenreId == null ||
                item.genreIds.isEmpty() ||
                requiredGenreId in item.genreIds
            langOk && genreOk
        }
    }

    companion object {
        const val PER_SOURCE_TIMEOUT_MS: Long = 4_500L
        const val HARD_CEILING_MS: Long = 6_000L

        private const val USER_AGENT = "OmniStream/1.0 (Android)"
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val WHITESPACE_REGEX = Regex("\\s+")

        fun createDefault(
            imdbSuggestionRepository: ImdbSuggestionRepository,
            cinemetaRepository: CinemetaRepository,
            tvMazeApi: TvMazeApi,
            aniListService: AniListService,
            archiveApi: ArchiveApi,
            httpClient: OkHttpClient,
            moshi: Moshi,
            kitsuBaseUrl: String = DeepMetadataHydrator.KITSU_BASE_URL,
            jikanBaseUrl: String = DeepMetadataHydrator.JIKAN_BASE_URL,
        ): ProgressiveSearchEngine {
            val kitsuAdapter = moshi.adapter(KitsuAnimeSearchResponseDto::class.java)
            val jikanSearchAdapter = moshi.adapter(JikanAnimeSearchResponseDto::class.java)

            val sources = listOf(
                // 1. IMDb Public Suggest (strictly movies/series/shorts)
                ProgressiveSearchSource("imdb_suggest") { query, category ->
                    if (category == SearchCategory.FREE) return@ProgressiveSearchSource emptyList()
                    val moviesOnly = when (category) {
                        SearchCategory.MOVIES -> true
                        SearchCategory.TV -> false
                        SearchCategory.FREE -> null
                    }
                    imdbSuggestionRepository.search(query = query, moviesOnly = moviesOnly, limit = 20)
                },
                // 2. Cinemeta v3 Movies & Series
                ProgressiveSearchSource("cinemeta_v3") { query, category ->
                    when (category) {
                        SearchCategory.MOVIES -> cinemetaRepository.search(query, isSeries = false, limit = 25)
                        SearchCategory.TV -> cinemetaRepository.search(query, isSeries = true, limit = 25)
                        SearchCategory.FREE -> emptyList()
                    }
                },
                // 3. TVmaze
                ProgressiveSearchSource("tvmaze") { query, category ->
                    if (category != SearchCategory.TV) return@ProgressiveSearchSource emptyList()
                    tvMazeApi.searchShows(query)
                        .mapNotNull { it.show }
                        .take(20)
                        .map { show ->
                            val poster = UrlSecurity.sanitizeHttpsUrlOrNull(show.image?.medium ?: show.image?.original)
                            val backdrop = UrlSecurity.sanitizeHttpsUrlOrNull(show.image?.original ?: show.image?.medium)
                            val year = show.premiered?.take(4)
                            MediaItem(
                                exactId = show.id.toString(),
                                source = MediaSource.TVMAZE_TV,
                                title = show.name?.takeIf { it.isNotBlank() } ?: "Untitled",
                                subtitle = listOfNotNull(
                                    show.genres.take(2).joinToString(" • ").takeIf { it.isNotBlank() },
                                    year,
                                ).joinToString(" • "),
                                overview = stripHtml(show.summary.orEmpty()),
                                posterUrl = poster,
                                backdropUrl = backdrop,
                                year = year,
                                rating = show.rating?.average?.takeIf { it > 0.0 },
                            )
                        }
                },
                // 4. AniList GraphQL
                ProgressiveSearchSource("anilist") { query, category ->
                    if (category == SearchCategory.FREE) return@ProgressiveSearchSource emptyList()
                    when (val res = aniListService.searchAnime(AnimeSearchFilter(query = query, perPage = 12))) {
                        is AnimeServiceResult.Success -> res.data.map { anime ->
                            MediaItem(
                                exactId = anime.anilistId.toString(),
                                source = MediaSource.ANIME,
                                title = anime.title,
                                subtitle = listOfNotNull(
                                    "Anime",
                                    anime.seasonYear?.toString(),
                                    anime.format,
                                ).joinToString(" • "),
                                overview = anime.synopsis,
                                posterUrl = anime.coverImageUrl,
                                backdropUrl = anime.bannerImageUrl ?: anime.coverImageUrl,
                                year = anime.seasonYear?.toString(),
                                rating = anime.averageScore?.let { it / 10.0 },
                                originalLanguage = "ja",
                            )
                        }
                        is AnimeServiceResult.Failure -> emptyList()
                    }
                },
                // 5. Kitsu + Jikan v4 (Anime catalog enrichment)
                ProgressiveSearchSource("kitsu_jikan") { query, category ->
                    if (category == SearchCategory.FREE) return@ProgressiveSearchSource emptyList()
                    val encoded = URLEncoder.encode(query, "UTF-8")
                    val out = mutableListOf<MediaItem>()

                    // Jikan v4 SFW search
                    runCatching {
                        val req = Request.Builder()
                            .url("${jikanBaseUrl.trimEnd('/')}/anime?q=$encoded&sfw=true&limit=10")
                            .get()
                            .header("Accept", "application/json")
                            .header("User-Agent", USER_AGENT)
                            .build()
                        httpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) return@use
                            val body = resp.body?.string().orEmpty()
                            val parsed = if (body.isBlank()) null else jikanSearchAdapter.fromJson(body)
                            parsed?.data.orEmpty().forEach { dto ->
                                val title = dto.titleEnglish?.takeIf { it.isNotBlank() }
                                    ?: dto.title?.takeIf { it.isNotBlank() }
                                    ?: return@forEach
                                val malId = dto.malId ?: return@forEach
                                val poster = UrlSecurity.sanitizeHttpsUrlOrNull(
                                    dto.images?.jpg?.largeImageUrl ?: dto.images?.jpg?.imageUrl,
                                )
                                out += MediaItem(
                                    exactId = "jikan-$malId",
                                    source = MediaSource.CINEMETA_SERIES,
                                    title = title,
                                    subtitle = listOfNotNull(
                                        "Anime",
                                        dto.year?.toString(),
                                        dto.type,
                                    ).joinToString(" • "),
                                    overview = dto.synopsis.orEmpty().trim(),
                                    posterUrl = poster,
                                    backdropUrl = poster,
                                    year = dto.year?.toString(),
                                    rating = dto.score?.takeIf { it > 0.0 },
                                    originalLanguage = "ja",
                                )
                            }
                        }
                    }

                    // Kitsu fallback if Jikan returned empty
                    if (out.isEmpty()) {
                        runCatching {
                            val req = Request.Builder()
                                .url("${kitsuBaseUrl.trimEnd('/')}/anime?filter[text]=$encoded&page[limit]=8")
                                .get()
                                .header("Accept", "application/vnd.api+json")
                                .header("User-Agent", USER_AGENT)
                                .build()
                            httpClient.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) return@use
                                val body = resp.body?.string().orEmpty()
                                val parsed = if (body.isBlank()) null else kitsuAdapter.fromJson(body)
                                parsed?.data.orEmpty().forEach { dto ->
                                    val attrs = dto.attributes ?: return@forEach
                                    val title = attrs.canonicalTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return@forEach
                                    val kitsuId = dto.id?.takeIf { it.isNotBlank() } ?: return@forEach
                                    val poster = UrlSecurity.sanitizeHttpsUrlOrNull(
                                        attrs.posterImage?.medium ?: attrs.posterImage?.large ?: attrs.posterImage?.original,
                                    )
                                    val year = attrs.startDate?.take(4)
                                    out += MediaItem(
                                        exactId = "kitsu-$kitsuId",
                                        source = MediaSource.CINEMETA_SERIES,
                                        title = title,
                                        subtitle = listOfNotNull("Anime", year).joinToString(" • "),
                                        overview = attrs.synopsis.orEmpty().trim(),
                                        posterUrl = poster,
                                        backdropUrl = UrlSecurity.sanitizeHttpsUrlOrNull(attrs.coverImage?.original) ?: poster,
                                        year = year,
                                        rating = attrs.averageRating?.toDoubleOrNull()?.div(10.0),
                                        originalLanguage = "ja",
                                    )
                                }
                            }
                        }
                    }
                    out
                },
                // 6. Unrestricted Archive.org video search (with anti-clip & borrow firewall)
                ProgressiveSearchSource("archive_org") { query, category ->
                    if (category != SearchCategory.FREE && category != SearchCategory.MOVIES) {
                        return@ProgressiveSearchSource emptyList()
                    }
                    val lucene = ArchiveApi.buildCleanMovieSearchQuery(query)
                    if (lucene.isBlank()) return@ProgressiveSearchSource emptyList()
                    val response = archiveApi.searchMovies(query = lucene, rows = 20)
                    response.response?.docs.orEmpty()
                        .filterNot { doc ->
                            PlaybackResolver.isBlockedArchiveMetadata(
                                collections = doc.collection,
                                subjects = doc.subject,
                                title = doc.title,
                            )
                        }
                        .map { doc ->
                            val thumb = "https://archive.org/services/img/${URLEncoder.encode(doc.identifier, "UTF-8")}"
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
                },
            )
            return ProgressiveSearchEngine(sources = sources)
        }

        internal fun normalizeImdbKey(item: MediaItem): String? {
            val id = item.exactId.trim().lowercase(Locale.US)
            return if (id.startsWith("tt") && id.length >= 7) "imdb:$id" else null
        }

        internal fun normalizeTitleYearKey(item: MediaItem): String {
            val cleanTitle = item.title
                .lowercase(Locale.US)
                .replace(NON_ALNUM_REGEX, "")
            val cleanYear = item.year?.trim()?.take(4).orEmpty()
            val bucket = when {
                item.source == MediaSource.ARCHIVE_MOVIE -> "archive"
                item.source == MediaSource.ANIME -> "anime"
                item.source.isSeries -> "series"
                else -> "movie"
            }
            return "$bucket:$cleanTitle:$cleanYear"
        }

        private fun preferRicherItem(existing: MediaItem, incoming: MediaItem): MediaItem {
            val existingScore = metadataRichnessScore(existing)
            val incomingScore = metadataRichnessScore(incoming)
            return if (incomingScore > existingScore) {
                incoming.copy(
                    posterUrl = incoming.posterUrl ?: existing.posterUrl,
                    backdropUrl = incoming.backdropUrl ?: existing.backdropUrl,
                    rating = incoming.rating ?: existing.rating,
                    year = incoming.year ?: existing.year,
                    overview = incoming.overview.ifBlank { existing.overview },
                )
            } else {
                existing.copy(
                    posterUrl = existing.posterUrl ?: incoming.posterUrl,
                    backdropUrl = existing.backdropUrl ?: incoming.backdropUrl,
                    rating = existing.rating ?: incoming.rating,
                    year = existing.year ?: incoming.year,
                    overview = existing.overview.ifBlank { incoming.overview },
                )
            }
        }

        private fun metadataRichnessScore(item: MediaItem): Int {
            var score = 0
            if (item.exactId.startsWith("tt", ignoreCase = true)) score += 4
            if (item.source == MediaSource.ANIME) score += 3
            if (item.source == MediaSource.CINEMETA_MOVIE || item.source == MediaSource.CINEMETA_SERIES) score += 2
            if (!item.posterUrl.isNullOrBlank()) score += 2
            if (item.rating != null && item.rating > 0.0) score += 1
            if (item.overview.isNotBlank()) score += 1
            return score
        }

        private fun stripHtml(raw: String): String =
            raw.replace(HTML_TAG_REGEX, " ").replace(WHITESPACE_REGEX, " ").trim()
    }
}

@JsonClass(generateAdapter = true)
internal data class JikanAnimeSearchResponseDto(
    @Json(name = "data") val data: List<JikanAnimeItemDto>? = null,
)

@JsonClass(generateAdapter = true)
internal data class JikanAnimeItemDto(
    @Json(name = "mal_id") val malId: Int? = null,
    @Json(name = "title") val title: String? = null,
    @Json(name = "title_english") val titleEnglish: String? = null,
    @Json(name = "type") val type: String? = null,
    @Json(name = "year") val year: Int? = null,
    @Json(name = "score") val score: Double? = null,
    @Json(name = "synopsis") val synopsis: String? = null,
    @Json(name = "images") val images: JikanImagesDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class JikanImagesDto(
    @Json(name = "jpg") val jpg: JikanImageSetDto? = null,
)

@JsonClass(generateAdapter = true)
internal data class JikanImageSetDto(
    @Json(name = "image_url") val imageUrl: String? = null,
    @Json(name = "large_image_url") val largeImageUrl: String? = null,
)
