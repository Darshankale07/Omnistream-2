package com.example.data.repository

import com.example.core.AppLogger
import com.example.core.UrlSecurity
import com.example.data.remote.api.ImdbSuggestionApi
import com.example.domain.model.MediaItem
import com.example.domain.model.MediaSource
import java.util.Locale

/**
 * Keyless IMDb Suggestion search fallback (`https://v3.sg.media-imdb.com/suggestion/{firstChar}/{slug}.json`).
 * Activates automatically whenever Cinemeta search fails or returns empty (e.g. regional/new hits like "marco").
 */
class ImdbSuggestionRepository(
    private val api: ImdbSuggestionApi,
) {
    suspend fun search(
        query: String,
        moviesOnly: Boolean? = null,
        limit: Int = 20,
    ): List<MediaItem> {
        val slug = normalizeSlug(query)
        if (slug.isBlank()) return emptyList()
        val firstChar = slug.firstOrNull { it.isLetterOrDigit() }?.lowercaseChar()?.toString() ?: "_"

        return runCatching {
            val response = api.suggest(firstChar = firstChar, slug = slug)
            response.items.orEmpty()
                .mapNotNull { dto ->
                    val imdbId = dto.id?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }
                        ?: return@mapNotNull null
                    val title = dto.title?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val qid = dto.qid?.trim()?.lowercase(Locale.US).orEmpty()
                    val isSeries = qid in SERIES_QIDS
                    val isMovie = qid in MOVIE_AND_SHORT_QIDS

                    if (!isSeries && !isMovie) return@mapNotNull null
                    if (moviesOnly == true && isSeries) return@mapNotNull null
                    if (moviesOnly == false && !isSeries) return@mapNotNull null

                    val source = if (isSeries) MediaSource.CINEMETA_SERIES else MediaSource.CINEMETA_MOVIE
                    val yearStr = dto.year?.toString() ?: dto.yearRange?.take(4)
                    val posterUrl = UrlSecurity.sanitizeHttpsUrlOrNull(dto.image?.imageUrl)
                    val subtitle = buildList {
                        add(if (isSeries) "TV Series" else "Movie")
                        yearStr?.let { add(it) }
                        dto.stars?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                    }.joinToString(" • ")

                    MediaItem(
                        exactId = imdbId,
                        source = source,
                        title = title,
                        subtitle = subtitle,
                        overview = dto.stars?.trim()?.let { "Starring $it" }.orEmpty(),
                        posterUrl = posterUrl,
                        backdropUrl = posterUrl,
                        year = yearStr,
                    )
                }
                .distinctBy { it.mediaKey }
                .take(limit)
        }.getOrElse { err ->
            AppLogger.w("ImdbSuggestionRepository", "IMDb suggestion search failed for $query", err)
            emptyList()
        }
    }

    companion object {
        val SERIES_QIDS: Set<String> = setOf("tvseries", "tvminiseries")
        val MOVIE_AND_SHORT_QIDS: Set<String> = setOf("movie", "tvmovie", "short", "tvshort", "tvspecial")

        fun normalizeSlug(rawQuery: String): String =
            rawQuery.trim()
                .lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
    }
}
